package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.MiniModuleRequirement
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ServerUpdatesApiTest {
    private fun check(device: String = "nas", request: JsonObject = fields("scope" to "server"), restart: String = "hub") = fields(
        "deviceId" to device,"request" to request,"assignment" to "stable",
        "items" to JsonArray(listOf(fields("componentId" to "nvr","installedVersion" to "1.0.0","targetVersion" to "1.0.1","sizeBytes" to 50))),
        "restart" to restart,"reason" to "ready")
    private fun accepted(device: String = "nas", state: String = "accepted", restart: String = "hub") =
        fields("deviceId" to device,"state" to state,"restart" to restart,"operationId" to if(state=="upToDate") null else "operation")
    @Test fun commandsOnlySelectServerOrMiniAppAndNeverChooseRestartOrTest() = runTest {
        val calls = mutableListOf<Triple<String,JsonObject,ReplaySafety>>()
        val api = ServerUpdatesApi("nas") { method, params, replay ->
            calls += Triple(method,params,replay)
            if(method == "mgmt.updates.check") check(request=params) else accepted()
        }
        api.checkServer();api.checkMiniApp("release");api.applyServer();api.applyMiniApp("release")
        assertEquals(listOf(
            Triple("mgmt.updates.check",fields("scope" to "server"),ReplaySafety.READ_ONLY),
            Triple("mgmt.updates.check",fields("scope" to "miniApp","releaseId" to "release"),ReplaySafety.READ_ONLY),
            Triple("mgmt.updates.apply",fields("scope" to "server"),ReplaySafety.NON_REPLAYABLE),
            Triple("mgmt.updates.apply",fields("scope" to "miniApp","releaseId" to "release"),ReplaySafety.NON_REPLAYABLE)),calls)
    }
    @Test fun oldNasAndWrongReleaseResponsesAreRejected() = runTest {
        for(row in listOf(check("other"),check(request=fields("scope" to "miniApp","releaseId" to "wrong")))) {
            assertEquals("identity_mismatch",assertFailsWith<ClientException> {
                ServerUpdatesApi("nas") { _,_,_->row }.checkServer()
            }.code)
        }
        assertEquals("identity_mismatch",assertFailsWith<ClientException> {
            ServerUpdatesApi("nas") { _,_,_->accepted("other") }.applyServer()
        }.code)
    }
    @Test fun nasControlsRestartScopeAndAcceptanceDoesNotClaimCompletion() = runTest {
        for(scope in NasRestartScope.entries) {
            val result=ServerUpdatesApi("nas") { _,_,_->check(restart=scope.wire) }.checkServer()
            assertEquals(scope,result.restart)
            val started=ServerUpdatesApi("nas") { _,_,_->accepted(restart=scope.wire) }.applyServer()
            assertEquals(NasUpdateAcceptance.ACCEPTED,started.state)
            assertEquals(scope,started.restart)
        }
        for(state in NasUpdateAcceptance.entries) {
            val result=ServerUpdatesApi("nas") { _,_,_->accepted(state=state.wire,restart="none") }.applyServer()
            assertEquals(state,result.state)
        }
        for(row in listOf(accepted(state="succeeded"),accepted(restart="all"),accepted(state="upToDate",restart="server"))) {
            assertFailsWith<ClientException> {ServerUpdatesApi("nas") { _,_,_->row }.applyServer()}
        }
    }
    @Test fun lostTriggerResponseDoesNotStartAnotherUpdate() = runTest {
        var count=0
        val api=ServerUpdatesApi("nas") { _,_,_->count++;throw ClientException("unavailable")}
        assertFailsWith<ClientException> {api.applyServer()};assertEquals(1,count)
    }
    @Test fun loadedVersionAndBusinessApiAreSeparateFromBusinessEntitlement() = runTest {
        fun row(version: String = "1.0.1", active: String = version, api: Int = 1, state: String = "available") = fields(
            "id" to "nvr","installedVersion" to version,"activeVersion" to active,"businessApiVersions" to JsonArray(listOf(JsonPrimitive(api))),
            "state" to state,"businessAllowed" to false)
        val requirement=MiniModuleRequirement("nvr","1.0.1",1)
        for((value,expected) in listOf(row() to true,row(active="1.0.0") to false,row(api=2) to false,
            row(state="disabled") to false,row(version="10.0.0") to true,row(version="0.9.9") to false)) {
            val module=ServerUpdatesApi("nas") { _,_,_->fields("items" to JsonArray(listOf(value))) }.modules().single()
            assertEquals(expected,module.satisfies(requirement));assertFalse(module.businessAllowed)
        }
    }
}
