package com.hea.cli.mobile.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

@RunWith(AndroidJUnit4::class)
class LocalLinkTest {
    @Test fun downstreamMatchesOnlyItsActualSubnet() {
        val link = AndroidLocalLink("wlan2", InetAddress.getByName("10.166.164.240"), 24)
        assertTrue(link.wifi)
        assertTrue(link.contains("10.166.164.118"))
        assertFalse(link.contains("10.166.165.118"))
        assertFalse(link.contains("192.168.10.107"))
        assertFalse(link.contains("example.com"))
        assertFalse(link.contains("::1"))
        val narrow=link.copy(prefix=30)
        assertTrue(narrow.contains("10.166.164.241"))
        assertFalse(narrow.contains("10.166.164.244"))
        assertFalse(link.copy(prefix=0).contains("8.8.8.8"))
    }
    @Test fun socketBindsToSelectedSource() {
        val link=AndroidLocalLink("test",InetAddress.getByName("127.0.0.1"),8)
        link.socketFactory().createSocket().use { assertEquals(link.address,it.localAddress);assertFalse(it.isConnected) }
    }
}
