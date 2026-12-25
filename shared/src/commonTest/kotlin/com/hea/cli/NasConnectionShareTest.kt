package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class NasConnectionShareTest {
    private fun link(id: String, native: Boolean): String {
        return NAS_LINK + when {
            id == "other" && native -> "JATSAAAVcHJpdmF0ZS10ZXN0LW1hdGVyaWFsAQVvdGhlcgNOQVMAKhRodHRwczovL3Rlc3QuaW52YWxpZNXq9Zs"
            id == "nas" && native -> "JATSAAAVcHJpdmF0ZS10ZXN0LW1hdGVyaWFsAQNuYXMDTkFTACoUaHR0cHM6Ly90ZXN0LmludmFsaWS3bNB0"
            id == "nas" -> "IAEDbmFzA05BUwAqFGh0dHBzOi8vdGVzdC5pbnZhbGlklnaVoQ"
            else -> error("unknown test card")
        }
    }

    @Test fun refreshPrecedesPreviewAndOnlyCompleteCopiesCanBeReused() = runTest {
        val cache = NasConnectionShare()
        val scope = "session-A"
        assertNull(cache.previous(scope))
        cache.refresh(scope, "nas", { link("nas", false) }, { a, _ -> a }, { 10L }, {})
        val preview = cache.refresh(scope, "nas", { link("nas", true) }, { a, _ -> a }, { 20L }, {})
        assertTrue(preview.hasTailcat)
        assertEquals(listOf("https://test.invalid"), preview.addresses)
        assertEquals(parseConnectionLink(link("nas", true)), parseConnectionLink(preview.linkForExport()))
        assertTrue(preview.linkForExport().startsWith("https://flashnas.tech/connect/#"))
        assertFalse(preview.toString().contains(preview.linkForExport()))
        assertEquals(20L, cache.previous(scope)?.observedAt)
        assertNull(cache.previous("other-session"))
        assertFails { cache.refresh(scope, "nas", { link("other", true) }, { a, _ -> a }, { 30L }, {}) }
        assertNull(cache.previous(scope))
    }

    @Test fun revokedOrLateResponseCannotReplaceLocalSnapshot() = runTest {
        val cache = NasConnectionShare()
        var current = true
        assertFails { cache.refresh("a", "nas", { current = false; link("nas", true) },
            { a, _ -> a }, { 1 }, { if (!current) error("session_closed") }) }
        assertNull(cache.previous("a"))
        cache.refresh("a", "nas", { link("nas", true) }, { a, _ -> a }, { 1 }, {})
        assertFails { cache.refresh("a", "nas", { throw ClientException("permission_denied") }, { a, _ -> a }, { 1 }, {}) }
        assertNull(cache.previous("a"))
    }

    @Test fun flashNasAcceptsOnlyOneCompleteConnectionCard() {
        val native = link("nas", true)
        val web = native.replaceFirst(NAS_LINK, NAS_WEB_LINK)
        for (value in listOf(native, web, "  $web\n")) {
            val fields = NasConnectionLinks.parse(value)
            assertEquals("nas", fields.imported?.deviceId)
            assertEquals("NAS", fields.accessName)
            assertEquals("", fields.userName)
            assertEquals("", fields.password)
            assertFalse(fields.toString().contains(value.trim()))
        }
        for (value in listOf("", "NAS", "nas", "https://example.com", "https://example.com/?d=nas&c=code",
            "$web\n$web", web + "#other", web.dropLast(1), web.replace("flashnas.tech", "flashnas.tech.invalid"),
            NAS_LINK + "A".repeat(32768))) {
            assertEquals("invalid_qr", assertFailsWith<ClientException> { NasConnectionLinks.parse(value) }.code)
        }
    }

    @Test fun importedCodeRetainsNativeTransportAndDoesNotFillCredentials() {
        val raw = link("nas", true)
        val fields = readImportedFields(raw)
        assertEquals("NAS", fields.accessName)
        assertEquals("", fields.password)
        assertEquals("", fields.userName)
        assertFalse(fields.toString().contains(raw))
        val target = importedServer(fields.imported!!.raw, { address, _ -> address }, "attempt")
        assertEquals("nas", target.deviceId)
        assertEquals(2, target.candidates.size)
        assertEquals(1234, target.native?.port)
    }

    @Test fun incompleteOrEmptyManifestDoesNotReplaceVerifiedPreview() = runTest {
        val cache = NasConnectionShare()
        val previous = cache.refresh("a", "nas", { link("nas", true) }, { a, _ -> a }, { 2 }, {})
        for (raw in listOf(NAS_LINK + "IAEDbmFzA05BUwCAf1sMRJw", NAS_LINK + "IAEDbmFzA05BUwCC51_J")) {
            assertFails { cache.refresh("a", "nas", { raw }, { a, _ -> a }, { 3 }, {}) }
        }
        assertSame(previous, cache.previous("a"))
    }
}
