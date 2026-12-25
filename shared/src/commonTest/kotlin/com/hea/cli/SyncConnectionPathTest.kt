package com.hea.cli

import com.hea.cli.mobile.client.TailcatPath
import com.hea.cli.mobile.miniapp.syncConnectionPath
import com.hea.cli.mobile.miniapp.syncUsesBridge
import kotlinx.serialization.json.*
import kotlin.test.*

class SyncConnectionPathTest {
    private val bridge="tcp://127.0.0.1:12345"
    private fun row(address:String,type:String="tcp-client")=buildJsonObject{put("address",address);put("type",type)}
    private fun connection(primary:JsonObject,secondary:List<JsonObject> = emptyList(),connected:Boolean=true)=buildJsonObject {
        put("connected",connected);put("primary",primary);put("secondary",JsonArray(secondary))
    }
    @Test fun onlyCurrentBridgeUsesUnderlyingPath() {
        val connected=connection(row("127.0.0.1:12345"))
        assertTrue(syncUsesBridge(connected,bridge))
        for((path,want) in mapOf(TailcatPath.DIRECT_IPV4 to "tailcatIpv4",TailcatPath.DIRECT_IPV6 to "tailcatIpv6",TailcatPath.RELAY to "tailcatRelay",TailcatPath.UNKNOWN to "tailcatUnknown")) {
            assertEquals(want,syncConnectionPath(connected,bridge,path))
        }
        assertEquals("unknown",syncConnectionPath(connected,"tcp://127.0.0.1:54321",TailcatPath.DIRECT_IPV4))
        assertFalse(syncUsesBridge(connected,null))
    }
    @Test fun primaryAndSecondaryMustAgree() {
        val same=connection(row("127.0.0.1:12345"),listOf(row("127.0.0.1:12345")))
        assertEquals("tailcatRelay",syncConnectionPath(same,bridge,TailcatPath.RELAY))
        val mixed=connection(row("192.168.1.2:22000"),listOf(row("127.0.0.1:12345")))
        assertTrue(syncUsesBridge(mixed,bridge))
        assertEquals("mixed",syncConnectionPath(mixed,bridge,TailcatPath.RELAY))
    }
    @Test fun disconnectedNeverReportsStalePath() {
        val disconnected=connection(row("127.0.0.1:12345"),connected=false)
        assertEquals("disconnected",syncConnectionPath(disconnected,bridge,TailcatPath.DIRECT_IPV6))
        assertFalse(syncUsesBridge(disconnected,bridge))
    }
    @Test fun nativeConnectionsUseActualTypeWithoutExposingAddress() {
        assertEquals("directIpv4",syncConnectionPath(connection(row("192.168.1.2:22000")),bridge,TailcatPath.RELAY))
        assertEquals("directIpv6",syncConnectionPath(connection(row("[2001:db8::1]:22000","quic-client")),bridge,TailcatPath.RELAY))
        assertEquals("relay",syncConnectionPath(connection(row("192.168.1.2:22000","relay-client")),bridge,TailcatPath.DIRECT_IPV4))
        assertEquals("unknown",syncConnectionPath(connection(row("[::1]:22000")),bridge,TailcatPath.DIRECT_IPV4))
        assertEquals("unknown",syncConnectionPath(connection(row("arbitrary.invalid:80")),bridge,TailcatPath.DIRECT_IPV4))
        assertEquals("unknown",syncConnectionPath(connection(row("192.168.1.2:22000","future-transport")),bridge,TailcatPath.DIRECT_IPV4))
    }
}
