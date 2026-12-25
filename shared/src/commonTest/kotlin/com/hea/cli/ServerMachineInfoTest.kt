package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ServerMachineInfoTest {
    private fun obj(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private val hardware = """{"hardware":{"platform":{"os":"macos","architecture":"aarch64"},"cpuModel":"Apple M4","cpuCores":10,"memoryTotalBytes":17179869184,"gpus":[{"model":"Apple M4","memoryKind":"unified","dedicatedMemoryBytes":null}]},"serverVersion":"1.0.4","components":null}"""
    @Test fun nullUnknownAndUnifiedMemoryRemainDistinctFromZero() {
        val info = ServerMachineInfo.decodeInfo(obj(hardware))
        assertEquals(17179869184L, info.hardware.memoryTotalBytes)
        assertNull(info.hardware.gpus!!.single().dedicatedMemoryBytes)
        assertNull(info.components)
        assertNull(info.hardware.manufacturer)
        assertFails { ServerMachineInfo.decodeInfo(obj(hardware.replace("\"dedicatedMemoryBytes\":null", "\"dedicatedMemoryBytes\":17179869184"))) }
        assertFails { ServerMachineInfo.decodeInfo(obj(hardware.replace("\"cpuCores\":10", "\"cpuCores\":0"))) }
        val unknown = ServerMachineInfo.decodeInfo(obj("""{"hardware":{"platform":{"os":"linux","architecture":"x86_64"}},"serverVersion":"1.0.4"}"""))
        assertNull(unknown.hardware.cpuCores); assertNull(unknown.hardware.gpus)
        val gpus = ServerMachineInfo.decodeInfo(obj(hardware.replace("\"unified\"", "\"dedicated\"").replace("\"dedicatedMemoryBytes\":null", "\"dedicatedMemoryBytes\":25769803776")))
        assertEquals(25769803776L, gpus.hardware.gpus!!.single().dedicatedMemoryBytes)
    }
    @Test fun dynamicSamplesValidatePercentageAndMemoryArithmetic() {
        val raw = """{"sampledAt":100,"uptimeSeconds":1,"cpuUsagePercent":0,"memoryTotalBytes":100,"memoryUsedBytes":40,"memoryAvailableBytes":60}"""
        assertEquals(0.0, ServerMachineInfo.decodeRuntime(obj(raw)).cpuUsagePercent)
        assertFails { ServerMachineInfo.decodeRuntime(obj(raw.replace("\"cpuUsagePercent\":0", "\"cpuUsagePercent\":101"))) }
        assertFails { ServerMachineInfo.decodeRuntime(obj(raw.replace("\"memoryUsedBytes\":40", "\"memoryUsedBytes\":41"))) }
        assertNull(ServerMachineInfo.decodeRuntime(obj("""{"sampledAt":100}""")).cpuUsagePercent)
    }
    @Test fun nativeAndMiniAppUseTheSameReadOnlyContract() = runTest {
        val calls = mutableListOf<String>()
        val api = ServerMachineInfo(ServerAccountTransport { method, params, replay ->
            calls += method; assertEquals(ReplaySafety.READ_ONLY, replay); assertTrue(params.isEmpty()); obj(hardware)
        })
        assertEquals("macos", api.information().hardware.platform.os)
        val host = ManagementHost(object: ManagementWire {
            override fun sha256(value: String) = error("unused")
            override suspend fun call(method: String, params: JsonObject, mutation: Boolean): JsonObject {
                calls += method; assertFalse(mutation); assertTrue(params.isEmpty()); return obj(hardware)
            }
        })
        val result = host.invoke("rpc", obj("""{"method":"management.machineInfo","userId":"cannot-override"}"""))
        assertEquals("macos", result.jsonObject["hardware"]!!.jsonObject["platform"]!!.jsonObject["os"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, result.jsonObject["components"])
        assertEquals(JsonNull, result.jsonObject["hardware"]!!.jsonObject["manufacturer"])
        assertEquals(listOf("facade.machineInfo", "facade.machineInfo"), calls)
    }
    @Test fun presentationIsLocalAndDoesNotLeakAcrossSessions() = runTest {
        var scope = "nas-a:user-a"
        var calls = 0
        val bridge = MiniBridge("network", scope, {scope}, MiniHost {_,_ -> calls++; JsonNull},
            serverPlatform = { ClientServerPlatform("windows", "x86_64") })
        val result = obj(bridge.handle("""{"id":"p","operation":"presentation"}"""))["result"]!!.jsonObject
        assertEquals("windows", result["serverPlatform"]!!.jsonObject["os"]!!.jsonPrimitive.content)
        assertEquals(0, calls)
        assertTrue(bridge.handle("""{"id":"r","operation":"rpc","params":{"method":"management.machineInfo"}}""").contains("capability_denied"))
        scope = "nas-b:user-b"
        assertTrue(bridge.handle("""{"id":"q","operation":"presentation"}""").contains("session_closed"))
    }
}
