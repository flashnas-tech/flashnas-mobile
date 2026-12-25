package com.hea.cli

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class NetworkHostTest {
    @Test fun sharingIsReadOnlyAndUsesAccountBoundWire() = runTest {
        val result = buildJsonObject { put("userName", "alice") }
        var calls = 0
        val host = NetworkHost { method, params, mutation ->
            calls++
            assertEquals("facade.networkSharing", method)
            assertTrue(params.isEmpty()); assertFalse(mutation)
            result
        }
        assertEquals(result, host.invoke("rpc", buildJsonObject { put("method", "network.sharing"); put("userName", "forged") }))
        assertFailsWith<IllegalArgumentException> { host.invoke("rpc", buildJsonObject { put("method", "users.list") }) }
        assertEquals(1, calls)
    }
    @Test fun staleReplyIsRejectedByBridge() = runTest {
        var scope = "device-alice"
        val bridge = MiniBridge("network", scope, {scope}, MiniHost { _, _ ->
            scope = "device-bob"; buildJsonObject { put("userName", "alice") }
        })
        val reply = Json.parseToJsonElement(bridge.handle("""{"id":"one","operation":"rpc","params":{"method":"network.sharing"}}""")).jsonObject
        assertEquals("session_closed", reply["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
        assertNull(reply["result"])
    }
}
