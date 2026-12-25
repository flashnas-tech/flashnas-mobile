package com.hea.cli

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class AccessHostTest {
    private class Wire(var binding:String="unbound"):AccessWire {
        val calls=mutableListOf<Triple<String,JsonObject,Boolean>>()
        var fail=false
        override suspend fun call(method:String,params:JsonObject,mutation:Boolean):JsonObject {
            calls+=Triple(method,params,mutation)
            if(mutation && fail){binding="uncertain";error("transport_secret_must_not_leak")}
            if(method=="remoteAccessor.start")binding="bound"
            return buildJsonObject { put("installed",true);put("bindingState",binding);put("hasToken",binding!="unbound");put("connected",false);put("autoStart",true);put("token","must-not-return");put("errorCode",if(binding=="uncertain") JsonPrimitive("bindingUncertain") else JsonNull) }
        }
    }
    private fun request(method:String,token:String="")=buildJsonObject { put("method",method);put("token",token);put("auto",true) }
    @Test fun firstBindingSendsTokenOnceAndReturnedStateContainsNoSecrets()=runTest {
        val wire=Wire();val host=AccessHost(wire)
        val response=host.invoke("rpc",request("relay.save","secret"))
        assertEquals("secret",wire.calls.single{it.third}.second["token"]!!.jsonPrimitive.content)
        assertFalse(response.toString().contains("secret"));assertFalse(response.toString().contains("must-not-return"))
        assertTrue(response.jsonObject["relay"]!!.jsonObject["configured"]!!.jsonPrimitive.boolean)
    }
    @Test fun alreadyBoundStartOmitsTokenEvenIfStaleFormSendsIt()=runTest {
        val wire=Wire("bound");val host=AccessHost(wire)
        repeat(3){host.invoke("rpc",request("relay.save","stale-token"))}
        assertTrue(wire.calls.filter{it.third}.all{"token" !in it.second && "retryBinding" !in it.second})
    }
    @Test fun failedReplyReadsStatusWithoutReplayingMutation()=runTest {
        val wire=Wire().also{it.fail=true};val result=AccessHost(wire).invoke("rpc",request("relay.save","secret")).jsonObject
        assertEquals(1,wire.calls.count{it.third});assertEquals("remoteAccessor.status",wire.calls.last().first)
        assertTrue(result["operationFailed"]!!.jsonPrimitive.boolean)
        assertEquals("uncertain",result["relay"]!!.jsonObject["bindingState"]!!.jsonPrimitive.content)
        assertFalse(result.toString().contains("transport_secret"))
    }
    @Test fun refreshNeverBindsAndUnsupportedPreviewOperationsAreRejected()=runTest {
        val wire=Wire();val host=AccessHost(wire)
        repeat(3){host.invoke("rpc",request("access.status"))}
        assertTrue(wire.calls.none{it.third})
        assertFailsWith<IllegalArgumentException>{host.invoke("rpc",request("access.unknown"))}
    }
    @Test fun explicitRetryIsForwardedOnlyForUnboundIdentity()=runTest {
        val wire=Wire("failed");AccessHost(wire).invoke("rpc",buildJsonObject { put("method","relay.save");put("retryBinding",true) })
        val request=wire.calls.single{it.third}.second
        assertTrue(request["retryBinding"]!!.jsonPrimitive.boolean);assertFalse("token" in request)
    }

    private class DiscoveryWire : AccessWire {
        var config = buildJsonObject { put("name", "home-nas"); put("enabled", true); put("revision", 1) }
        var receipt = buildJsonObject {}
        var writes = 0
        var loseReply = false
        var noReceipt = false
        var reject = false
        override suspend fun call(method: String, params: JsonObject, mutation: Boolean): JsonObject = when(method) {
            "cloudDiscovery.get" -> config
            "cloudDiscovery.operation" -> receipt
            "cloudDiscovery.configure" -> {
                writes++
                if (reject) throw AccessWriteRejected("1005")
                config = buildJsonObject { put("name", params.getValue("name"));put("enabled",params.getValue("enabled"));put("revision",2) }
                if (!noReceipt) receipt = buildJsonObject {put("operationId",params.getValue("operationId"));put("config",config)}
                if (loseReply) error("response_lost")
                config
            }
            else -> error("unexpected_method")
        }
    }
    private fun save(revision: Int = 1, name: String = "new-home") = buildJsonObject {
        put("method","access.save");put("revision",revision);put("name",name);put("enabled",true)
    }
    @Test fun threeCharacterServerNameUsesNativeLocalSettingOnly() = runTest {
        val wire = DiscoveryWire()
        fun bridge(local: Boolean) = MiniBridge("access", "scope", { "scope" }, AccessHost(wire),
            localServerName = local)
        suspend fun submit(host: MiniBridge, name: String): JsonObject {
            val request = buildJsonObject {
                put("id", "name"); put("operation", "rpc")
                put("params", JsonObject(save(name = name) + ("localServerName" to JsonPrimitive(true))))
            }
            return Json.parseToJsonElement(host.handle(request.toString())).jsonObject
        }
        assertTrue("error" in submit(bridge(false), "r3s"))
        for (name in listOf("rs", "R3S", "a/b", "a".repeat(65)))
            assertTrue("error" in submit(bridge(true), name))
        assertEquals(0, wire.writes)
        assertEquals(JsonPrimitive("r3s"), submit(bridge(true), "r3s").getValue("result").jsonObject["name"])
        assertEquals(JsonPrimitive("r3s"), AccessHost(wire).invoke("rpc", request("access.get")).jsonObject["name"])
        assertEquals(1, wire.writes)
    }
    @Test fun quickAccessUsesCurrentNasAndRevisionAndHasNoAccessCode() = runTest {
        val wire=DiscoveryWire();val host=AccessHost(wire)
        val result=host.invoke("rpc",save()).jsonObject
        assertEquals("new-home", result["name"]!!.jsonPrimitive.content)
        assertEquals(1,wire.writes);assertFalse(result.toString().contains("deviceId"));assertFalse(result.toString().contains("accessCode"))
        assertFailsWith<IllegalStateException>{host.invoke("rpc",save())}
        assertEquals(1,wire.writes)
    }
    @Test fun quickAccessLostResponseUsesReceiptWithoutRepeatingWrite() = runTest {
        val wire=DiscoveryWire().also{it.loseReply=true};val host=AccessHost(wire)
        assertFalse(host.invoke("rpc",save()).jsonObject["uncertain"]!!.jsonPrimitive.boolean)
        assertEquals(1,wire.writes)
    }
    @Test fun unconfirmedOperationBlocksAnotherWriteAndValidationDoesNotWrite() = runTest {
        val wire=DiscoveryWire().also{it.loseReply=true;it.noReceipt=true};val host=AccessHost(wire)
        assertFailsWith<IllegalArgumentException>{host.invoke("rpc",save(name="a"))}
        assertTrue(host.invoke("rpc",save()).jsonObject["uncertain"]!!.jsonPrimitive.boolean)
        assertFailsWith<IllegalStateException>{host.invoke("rpc",save(2))}
        assertEquals(1,wire.writes)
    }
    @Test fun definiteConflictAllowsRefreshAndExplicitRetry() = runTest {
        val wire=DiscoveryWire().also{it.reject=true};val host=AccessHost(wire)
        assertFailsWith<AccessWriteRejected>{host.invoke("rpc",save())}
        wire.reject=false
        assertFalse(host.invoke("rpc",save()).jsonObject["uncertain"]!!.jsonPrimitive.boolean)
        assertEquals(2,wire.writes)
    }

    @Test fun unsetQuickAccessCanBeCreatedAndThenDisabled() = runTest {
        val wire=DiscoveryWire().also{it.config=buildJsonObject{}};val host=AccessHost(wire)
        val empty=host.invoke("rpc",request("access.get")).jsonObject
        assertEquals(0,empty["revision"]!!.jsonPrimitive.int)
        assertFalse(empty["enabled"]!!.jsonPrimitive.boolean)
        host.invoke("rpc",save(0))
        val disabled=host.invoke("rpc",buildJsonObject{put("method","access.disable");put("revision",2)}).jsonObject
        assertFalse(disabled["enabled"]!!.jsonPrimitive.boolean)
        assertEquals(2,wire.writes)
    }
}
