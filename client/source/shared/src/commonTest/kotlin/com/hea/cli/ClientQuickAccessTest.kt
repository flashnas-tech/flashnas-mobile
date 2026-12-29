package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.ConnectionPath
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ClientQuickAccessTest {
    @Test fun explicitDisableClearsLocatorButUnknownAndFailureDoNot() {
        val unknown = decodeClientServerInfo(fields("deviceId" to "nas-a"))
        assertEquals("home", unknown.resolvedAccessName("home"))
        val disabled = decodeClientServerInfo(fields("deviceId" to "nas-a", "accessEnabled" to false, "accessName" to "old"))
        assertNull(disabled.resolvedAccessName("home"))
        val enabled = decodeClientServerInfo(fields("deviceId" to "nas-a", "accessEnabled" to true, "accessName" to "office"))
        assertEquals("office", enabled.resolvedAccessName("home"))
    }

    @Test fun facadeNameIsOptionalAndSeparateFromDeviceIdentity() {
        val server=fields("deviceId" to "nas-a", "accessName" to "macm3", "cloudRpcUrl" to "https://example.invalid/flash/api/rpc")
        assertEquals("macm3",decodeClientServerInfo(server).accessName)
        assertEquals("nas-a",decodeClientServerInfo(server).deviceId)
        assertNull(decodeClientServerInfo(fields("deviceId" to "nas-a")).accessName)
    }
    private class Platform : FeedbackPlatform {
        var counter = 0
        var afterExchange: () -> Unit = {}
        val requests = mutableListOf<JsonObject>()
        val proofs = mutableListOf<JsonObject>()
        override fun material() = fields("version" to "1.0.0", "keyId" to "key", "product" to "recalquera-flash", "platform" to "android", "architecture" to "arm64", "buildMaterial" to "01".repeat(32)).toString()
        override fun manufacturer() = "HONOR"
        override fun model() = "PNM-AN10"
        override fun osVersion() = "Android 15 (API 35)"
        override fun installationId() = "app-install"
        override fun uuid() = "request-${++counter}"
        override fun now() = 1000L
        override fun sha256(bytes:ByteArray) = "00".repeat(32)
        override fun hmac(key:ByteArray,bytes:ByteArray):String { assertEquals(32,key.size); return "11".repeat(32) }
        override suspend fun exchange(url:String,method:String,proof:String,body:ByteArray):String {
            assertEquals("http://localhost:61880/local/api/rpc",url)
            assertEquals("POST",method)
            val request=Json.parseToJsonElement(body.decodeToString()).jsonObject
            requests+=request; proofs+=Json.parseToJsonElement(proof).jsonObject
            val result=when(request.text("method")) {
                "device.register" -> fields("id" to "app-install", "clientKind" to "mobileHost", "product" to "recalquera-flash")
                "device.reportClient" -> fields()
                "discovery.resolve" -> response()
                else -> error("unexpected method")
            }
            afterExchange()
            return fields("id" to request.text("id"), "result" to result).toString()
        }
        override suspend fun diagnosticLines() = emptyList<String>()
        override suspend fun load(key:String):String? = null
        override suspend fun save(key:String,value:String) = error("cloud address must not persist")
    }
    @Test fun appSignsNameOnlyQueryAndPreservesNasIdentity()=runTest {
        val p=Platform()
        val endpoints=ClientCloud(p,"http://localhost:61880/local/api/rpc",p.material()).resolve(" my-home "){url,_->url}
        assertEquals(listOf("device.register","device.reportClient","discovery.resolve"),p.requests.map{it.text("method")})
        assertEquals(fields("name" to "my-home", "expectedDeviceId" to null),p.requests.last().obj("params"))
        assertTrue(p.proofs.all {it.text("deviceId")=="app-install" && it.text("keyId")=="key" && it.text("version")=="1.0.0"})
        assertEquals("1.0.0",p.requests[1].obj("params").text("version"))
        assertEquals("HONOR",p.requests[1].obj("params").text("manufacturer"))
        assertEquals("PNM-AN10",p.requests[1].obj("params").text("model"))
        assertEquals(setOf("version","osVersion","manufacturer","model","reportedAt"),p.requests[1].obj("params").keys)
        assertTrue(p.requests.all { !it.obj("params").containsKey("buildMaterial") })
        assertEquals(2,endpoints.size)
        assertTrue(endpoints.all{it.expectedDeviceId=="nas-a"})
        assertTrue(endpoints.first().lan)
        assertEquals(ConnectionPath.RELAY,endpoints.last().connectionPath)
    }
    @Test fun switchingCloudDuringRegistrationStopsSubsequentRequests() = runTest {
        val p = Platform()
        val state = RuntimeCloudEndpoint()
        val server = ClientServerInfo("nas-a", "NAS", "recalquera", "1", null, "http://localhost:61880/local/api/rpc")
        state.accept(server)
        val target = state.capture("")
        p.afterExchange = { state.accept(server.copy(cloudRpcUrl = "http://localhost:61881/local/api/rpc")) }
        val client = ClientCloud(p, target.address, p.material(), { target.checkCurrent() })
        assertFailsWith<ClientException> { client.resolve("home") { url, _ -> url } }
        assertEquals(listOf("device.register"), p.requests.map { it.text("method") })
        state.accept(server)
        assertFailsWith<ClientException> { client.register() }
        assertEquals(1, p.requests.size)
    }
    @Test fun lateResolutionCannotPublishCandidatesAfterCloudSwitch() = runTest {
        val p = Platform()
        val state = RuntimeCloudEndpoint()
        val server = ClientServerInfo("nas-a", "NAS", "recalquera", "1", null, "http://localhost:61880/local/api/rpc")
        state.accept(server)
        val target = state.capture("")
        p.afterExchange = {
            if (p.requests.last().text("method") == "discovery.resolve")
                state.accept(server.copy(cloudRpcUrl = "http://localhost:61881/local/api/rpc"))
        }
        val client = ClientCloud(p, target.address, p.material(), { target.checkCurrent() })
        assertFailsWith<ClientException> { client.resolve("home") { url, _ -> url } }
        assertEquals(listOf("device.register", "device.reportClient", "discovery.resolve"), p.requests.map { it.text("method") })
    }
    @Test fun expiredAndMalformedCandidatesCannotBeUsed() {
        assertFailsWith<ClientException>{decodeQuickAccess(response(),5000){url,_->url}}
        assertFailsWith<ClientException>{decodeQuickAccess(fields("deviceId" to "", "resolvedAt" to 900, "endpoints" to JsonArray(emptyList())),1000){url,_->url}}
        val malformed=Json.parseToJsonElement(response().toString().replace("relay","unknown")).jsonObject
        assertFailsWith<ClientException>{decodeQuickAccess(malformed,1000){url,_->url}}
    }
    @Test fun addressWithoutDeadlineRemainsCandidateButIdentityStillRequired() {
        val old = fields("deviceId" to "nas-a", "resolvedAt" to 900,
            "endpoints" to JsonArray(listOf(fields("endpoint" to fields("url" to "https://nas.example",
                "networkScope" to "public", "routeKind" to "direct"), "validUntil" to null, "stale" to true))))
        val candidates = decodeQuickAccess(old, 30L * 86_400_000) { url, _ -> url }
        assertEquals(1, candidates.size)
        assertEquals("https://nas.example", candidates.single().address)
    }
    @Test fun savedDeviceRefreshPinsIdentityAndRefusesReassignedName() = runTest {
        val p=Platform();val cloud=ClientCloud(p,"http://localhost:61880/local/api/rpc",p.material())
        assertEquals(2,cloud.resolve("home","nas-a"){url,_->url}.size)
        assertEquals("nas-a",p.requests.last().obj("params").text("expectedDeviceId"))
        assertEquals("identity_mismatch",assertFailsWith<ClientException>{cloud.resolve("home","other"){url,_->url}}.code)
    }
    @Test fun refreshReplacesOnlyCloudSourceAndRejectsOtherDevice() {
        val server=com.hea.cli.common.scope.ServerIdentity("nas-a")
        fun entry(id:String,host:String)=com.hea.cli.common.routing.Endpoint(id,server,com.hea.cli.protocol.common.ServiceEntry("http://$host:39090",com.hea.cli.protocol.common.AccessKind.LOCAL_NETWORK))
        val manual=entry("entry-0","192.168.1.1");val mdns=entry("mdns:a","192.168.1.2")
        val old=entry("cloud-0","192.168.1.3");val fresh=entry("cloud-0","192.168.2.3")
        assertEquals(listOf(manual,mdns,fresh),com.hea.cli.common.routing.mergeCloudEndpoints(server,listOf(manual,mdns,old),listOf(fresh)))
        assertFailsWith<IllegalArgumentException>{com.hea.cli.common.routing.mergeCloudEndpoints(server,listOf(old),listOf(fresh.copy(server=com.hea.cli.common.scope.ServerIdentity("nas-b"))))}
    }
    @Test fun nameQrUsesSharedParsingWithoutTakingQrOriginAsNas() {
        val parsed=accessFields(listOf("d" to "macm3"),"https://cloud.example"){it}
        assertEquals("macm3",parsed.accessName);assertEquals("",parsed.directURL)
    }
    companion object {
        private fun response()=Json.parseToJsonElement("""{"deviceId":"nas-a","resolvedAt":900,"endpoints":[
          {"endpoint":{"url":"http://192.168.1.2:39090","networkScope":"lan","routeKind":"direct"},"validUntil":2000,"stale":false},
          {"endpoint":{"url":"https://relay.example","networkScope":"public","routeKind":"relay"},"validUntil":2000,"stale":false},
          {"endpoint":{"url":"https://expired.example","networkScope":"public","routeKind":"direct"},"validUntil":950,"stale":false}
        ]}""").jsonObject
    }
}
