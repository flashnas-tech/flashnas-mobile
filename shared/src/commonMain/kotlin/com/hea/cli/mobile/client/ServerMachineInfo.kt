package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class ClientServerPlatform(val os: String, val architecture: String)
@Serializable data class ClientGpu(val model: String, val memoryKind: String, val dedicatedMemoryBytes: Long? = null)
@Serializable data class ClientMachineHardware(
    val computerName: String? = null, val manufacturer: String? = null, val model: String? = null,
    val platform: ClientServerPlatform, val osVersion: String? = null,
    val cpuModel: String? = null, val cpuCores: Int? = null, val memoryTotalBytes: Long? = null,
    val gpus: List<ClientGpu>? = null,
)
@Serializable data class ClientComponentVersion(val componentId: String, val packageType: String, val version: String)
@Serializable data class ClientMachineInfo(val hardware: ClientMachineHardware, val serverVersion: String,
    val components: List<ClientComponentVersion>? = null)
@Serializable data class ClientMachineRuntime(val sampledAt: Long, val uptimeSeconds: Long? = null,
    val cpuUsagePercent: Double? = null, val memoryTotalBytes: Long? = null,
    val memoryUsedBytes: Long? = null, val memoryAvailableBytes: Long? = null)

/** Typed facts, shared by native clients and mini-apps. No cache outside the account lifetime. */
class ServerMachineInfo(private val transport: ServerAccountTransport) {
    suspend fun information(): ClientMachineInfo = decodeInfo(read("facade.machineInfo"))
    suspend fun runtime(): ClientMachineRuntime = decodeRuntime(read("facade.machineRuntime"))
    private suspend fun read(method: String) = transport.call(method, buildJsonObject {}, ReplaySafety.READ_ONLY)
    companion object {
        private val codec = Json { ignoreUnknownKeys = true }
        fun decodeInfo(value: JsonObject): ClientMachineInfo = codec.decodeFromJsonElement<ClientMachineInfo>(value).also { info ->
            val h = info.hardware
            require(h.cpuCores == null || h.cpuCores > 0) { "invalid_response" }
            require(h.memoryTotalBytes == null || h.memoryTotalBytes > 0) { "invalid_response" }
            h.gpus?.forEach { gpu ->
                require(gpu.model.isNotBlank() && gpu.memoryKind in setOf("dedicated", "unified", "unknown")) { "invalid_response" }
                require(gpu.dedicatedMemoryBytes == null || gpu.dedicatedMemoryBytes > 0) { "invalid_response" }
                require(gpu.memoryKind == "dedicated" || gpu.dedicatedMemoryBytes == null) { "invalid_response" }
            }
        }
        fun decodeRuntime(value: JsonObject): ClientMachineRuntime = codec.decodeFromJsonElement<ClientMachineRuntime>(value).also { r ->
            require(r.sampledAt >= 0 && (r.uptimeSeconds == null || r.uptimeSeconds >= 0)) { "invalid_response" }
            require(r.cpuUsagePercent == null || (r.cpuUsagePercent.isFinite() && r.cpuUsagePercent in 0.0..100.0)) { "invalid_response" }
            require(r.memoryTotalBytes == null || r.memoryTotalBytes > 0) { "invalid_response" }
            for (v in listOf(r.memoryAvailableBytes, r.memoryUsedBytes)) require(v == null || v >= 0 && (r.memoryTotalBytes == null || v <= r.memoryTotalBytes)) { "invalid_response" }
            if (r.memoryTotalBytes != null && r.memoryUsedBytes != null && r.memoryAvailableBytes != null)
                require(r.memoryUsedBytes == r.memoryTotalBytes - r.memoryAvailableBytes) { "invalid_response" }
        }
    }
}
