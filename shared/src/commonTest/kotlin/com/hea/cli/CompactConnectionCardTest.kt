package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.*
import kotlin.test.*

class CompactConnectionCardTest {
    @Test fun savedAddressListsUseDeclaredScopeRegardlessOfSourceOrOrder() {
        val lan = "http://192.168.50.1:39090/"
        val outside = "https://example.invalid/"
        fun row(url:String, scope:String) = buildJsonObject {
            put("url",url); put("networkScope",scope); put("source","manual")
        }
        val card = buildJsonObject {
            put("revision",5); put("manualAddresses",JsonArray(listOf(JsonPrimitive(lan))))
            put("endpoints",JsonArray(listOf(row(outside,"public"),row(lan,"lan"),row(lan,"lan"))))
        }
        val saved = addressDetails(card)
        assertEquals(listOf(outside,lan),saved.urls)
        assertEquals(listOf(lan),saved.lanUrls)
        assertEquals(listOf(outside),saved.publicUrls)
        assertEquals(listOf(lan),saved.manual)
        assertTrue(addressDetails(JsonObject(card+("endpoints" to JsonArray(emptyList())))).urls.isEmpty())
        assertFails { addressDetails(JsonObject(card+("endpoints" to JsonArray(listOf(row(lan,"unknown"))))) ) }
    }

    // Independent byte vectors. Each malformed structure below has a valid outer CRC.
    @Test fun readsCompressedOriginsWithoutChangingPrivateMaterial() {
        val payload = "K5i_VfEFAAEC-_94nFvDxCCoZOwSmlbeMXPV7jN33_1n9vU15n26femTvXOerlui4JuY3HBghRHjjE0HhKONDAwMrVKSLKysDGOtjC0NLA2yJKpSi_LzUsuL9VIrEnMLclL1MvPKEnMyU7JF89KL8rPRhXOkknPyS1PSchKLUtHlUuWTS4tL8nPRxa0MjYxN9PMSiwvFchPzShNz0BWUs-aXZKQWiYJJdEkAPS5YCMBzRJQ"
        val card = parseConnectionLink(NAS_WEB_LINK + payload)
        assertTrue(card == parseConnectionLink(NAS_LINK + payload))
        assertEquals("MM3", card.text("name"))
        assertEquals("工作室 Mac", card.text("deviceName"))
        assertEquals("00112233445566778899aabbccddeeff", card.text("deviceId"))
        assertEquals(300L, card.number("revision"))
        assertEquals(listOf(
            "http://192.168.50.1:39090/", "http://[2001:db8::1]:39090/",
            "https://zeronews.example.invalid/", "https://ngrok.example.invalid/",
            "https://cloudflare.example.invalid/", "https://custom.example.invalid:1234/nas/",
            "https://manual.example.invalid/", "https://other.example.invalid/"
        ), addressDetails(card).urls)
        val rows = card.rows("endpoints")
        assertEquals(listOf("lan", "lan", "zeronews", "ngrok", "cloudflare", "custom", "manual", "other"),
            rows.map { it.text("source") })
        assertEquals(listOf("direct", "direct", "relay", "relay", "relay", "direct", "unknown", "unknown"),
            rows.map { it.text("routeKind") })
        assertEquals(2, rows.count { it.text("networkScope") == "lan" })
        val transport = decodeTailcatMaterial(card.obj("tailcat"))
        assertEquals(39103, transport.port)
        assertEquals(22001, transport.syncPort)
        assertTrue(transport.capabilityForTransport() == "tcAAEC-_8")
    }

    @Test fun shortLanCardMatchesGatewayVectorAndPreservesRevisionRange() {
        val card = parseConnectionLink(NAS_WEB_LINK + "IgEAESIzRFVmd4iZqrvM3e7_A01NMwCAwKgyAZiyQuYkOw")
        assertEquals("MM3", card.text("name"))
        assertEquals("http://192.168.50.1:39090/", addressDetails(card).urls.single())
        assertFalse("tailcat" in card)
        assertEquals(Long.MAX_VALUE, parseConnectionLink(NAS_LINK + "IP__________fwNuYXMDTkFTAHEFeC5vcmdtYwTZ").number("revision"))
    }

    @Test fun invalidFramesCannotReachLoginOrAddressStorage() {
        val oldJson = """{"schemaVersion":1,"deviceId":"original","name":"Home","revision":1,"endpoints":[]}"""
        val malformed = listOf(
            Base64.UrlSafe.encode(oldJson.encodeToByteArray()).trimEnd('='),
            "IgEAESIzRFVmd4iZqrvM3e7_A01NMwCAwKgyAZiyQu", // truncated
            "IgEAESIzRFVmd4iZqrvM3e7_A01NMwCAwKgyAZiyQuYAAA", // checksum mismatch
            "IgEAESIzRFVmd4iZqrvM3e7_A01NMwCAwKgyAZiyQuYkOw=", // padded
            "A".repeat(32_701),
            "EAEDbmFzA05BUwCqjRTV", // incorrectHeader
            "LAEDbmFzA05BUwCI_c0O", // badTC
            "JJi_mL8EdGVzdAEDbmFzA05BUwCAtYkQ", // invalidSync
            "KATSAAAAAQNuYXMDTkFTACgBSyQ", // emptyTC
            "IAEDbmFzAf8A5Hok7g", // invalidUTF8
            "IIEAA25hcwRuYW1lAJ-zeZM", // overlong
            "IP___________wEDbmFzBG5hbWUAGu7JRQ", // overflow
            "IAEDbmFzA05BUwAYFGh0dHBzOi8vdGVzdC5pbnZhbGlkmU6Eow", // invalidRoute
            "IAEDbmFzA05BUwAGFGh0dHBzOi8vdGVzdC5pbnZhbGlk-wuyYg", // invalidSource
            "IXicY2TOSyxm9nMMZgAAC6gCIFW_0g", // brokenZlib
            "IXicY2TOSyxm9nMMZgAAC6gCLACQOFCE", // trailingZlib
            "IXicY2TOSyxm9nMMZgAAC6gCLHicY2TOSyxm9nMMZgAAC6gCLI2UMSw", // concatZlib
            "IXic7cGxDQAQEABAH5NZQGMCC0hEo7WZ0QyhvbvIo69cS0vz3NgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAMC_B-6SBvromyTL", // bomb
            "IAEDbmFzfwGQOB7J", // short
            "IAEDbmFzA05BUwCAfwAAAQAAlzXlqg", // invalidPort
        )
        malformed.forEachIndexed { index, payload ->
            for (prefix in listOf(NAS_WEB_LINK, NAS_LINK)) {
                val error = assertFailsWith<ClientException>("case $index") { readImportedFields(prefix + payload) }
                assertEquals("invalid_qr", error.code)
            }
        }
    }
}
