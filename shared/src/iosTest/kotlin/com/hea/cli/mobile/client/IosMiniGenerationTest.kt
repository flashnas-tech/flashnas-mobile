package com.hea.cli.mobile.client

import kotlinx.serialization.json.*
import kotlin.test.*

class IosMiniGenerationTest {
    private fun descriptor(id: String, preview: Boolean = false): ByteArray {
        fun bundle(name: String) = fields("id" to name, "version" to "1.0.0", "files" to JsonArray(listOf(
            fields("path" to "index.html", "size" to 1, "sha256" to "a".repeat(64)))))
        val release = fields("app" to bundle(id), "ui" to bundle("shared-ui"), "bridge" to 1, "preview" to preview)
        return fields("payload" to release.toString()).toString().encodeToByteArray()
    }

    @Test fun onlyEmbeddedEntriesAreAccepted() {
        for (id in listOf("access", "download", "management", "network", "nvr", "sync")) {
            val app = readIosMini(id, "open", { descriptor(it) })
            assertEquals(id, app.release.app.id)
            assertEquals("shared-ui", app.release.ui.id)
            assertNull(app.cloud)
            assertNull(app.storageRevision)
        }
    }

    @Test fun oldActionsAndUnknownIdsAreRejectedBeforeReading() {
        for (action in listOf("update", "redownload", "install", "")) {
            assertFailsWith<ClientException> { readIosMini("sync", action) { error("unexpected read") } }
        }
        assertFailsWith<ClientException> { readIosMini("outside", "open") { error("unexpected read") } }
    }

    @Test fun brokenOrMismatchedPackageHasNoFallback() {
        for (bytes in listOf(byteArrayOf(), ByteArray(131_073), descriptor("access"), descriptor("sync", true))) {
            var attempts = 0
            assertFails { readIosMini("sync", "open") { attempts++; bytes } }
            assertEquals(1, attempts)
        }
    }
}
