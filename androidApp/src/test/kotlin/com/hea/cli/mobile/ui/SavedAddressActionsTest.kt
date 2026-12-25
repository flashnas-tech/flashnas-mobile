package com.hea.cli.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedAddressActionsTest {
    @Test fun constructingAndRefreshingRowsDoesNotOpenOrCopy() {
        val events = mutableListOf<String>()
        fun row(address: String) = SavedAddressActions(address, { events += "open $it" }, { events += "copy $it" })
        val lan = row("http://192.0.2.1:39090/")
        row("https://old.example.invalid")
        val refreshed = row("https://new.example.invalid:8443")
        assertTrue(events.isEmpty())
        assertTrue(refreshed.copy())
        assertTrue(lan.open())
        assertEquals(listOf("copy https://new.example.invalid:8443", "open http://192.0.2.1:39090/"), events)
    }

    @Test fun bothActionsKeepEveryCharacterOfTheSelectedAddress() {
        for (address in listOf(
            "http://[2001:db8::1]:39090/",
            "https://nas.example.invalid:443/a%2Fb/?a=1%2B2&b=%E5%90%8D#part",
            "https://nas.example.invalid/" + "abc123".repeat(600) + "?key=a+b&key=b%20c",
        )) {
            val opened = mutableListOf<String>()
            val copied = mutableListOf<String>()
            val row = SavedAddressActions(address, { opened += it }, { copied += it })
            assertTrue(row.open())
            assertEquals(listOf(address), opened)
            assertTrue(copied.isEmpty())
            assertTrue(row.copy())
            assertEquals(listOf(address), copied)
            assertEquals(1, opened.size)
        }
    }

    @Test fun onlyValidWebAddressesCanLaunch() {
        for (address in listOf("", "intent://test", "file:///tmp/a", "javascript:void(0)", "flashnas://connect/test",
            "https:example.invalid", "http:///", "https://user@example.invalid/", "https://example.invalid:",
            "https://example.invalid:65536", "http://example.invalid:0", "https://example.invalid/\nabc")) {
            val row = SavedAddressActions(address,
                { throw AssertionError("Unexpected launch") }, { throw AssertionError("Unexpected copy") })
            assertFalse(row.open())
        }
    }

    @Test fun browserAndClipboardFailuresAreIndependentAndRecoverable() {
        var browserReady = false
        var clipboardReady = true
        val row = SavedAddressActions("https://nas.example.invalid",
            { if (!browserReady) throw IllegalStateException() },
            { if (!clipboardReady) throw SecurityException() })
        assertFalse(row.open())
        assertTrue(row.copy())
        browserReady = true
        clipboardReady = false
        assertTrue(row.open())
        assertFalse(row.copy())
    }
}
