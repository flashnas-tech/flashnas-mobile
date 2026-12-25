package com.hea.cli.protocol.syscenter

import com.hea.cli.protocol.common.DeviceIdentity
import com.hea.cli.protocol.common.ServiceEntry

data class DeviceStatus(
    val identity: DeviceIdentity,
    val name: String? = null,
    val online: Boolean,
    val activated: Boolean? = null,
    val entries: List<ServiceEntry> = emptyList(),
    val accessName: String? = null,
)

data class SystemSummary(
    val identity: DeviceIdentity,
    val name: String? = null,
    val version: String? = null,
    val storage: List<StorageVolume> = emptyList(),
    val osName: String? = null,
    val osVersion: String? = null,
    val osArchitecture: String? = null,
    val cpuModel: String? = null,
    val cpuCores: Int? = null,
    val totalMemoryBytes: Long? = null,
    val networkInterfaces: List<NetworkInterface> = emptyList(),
    val systemUptimeSeconds: Long? = null,
)

data class NetworkInterface(
    val name: String,
    val addresses: List<String>,
    val macAddress: String? = null,
    val status: String? = null,
)

enum class SystemScope { BASIC, VERSION, HARDWARE, TIME, NETWORK, STORAGE_DEVICES, STORAGE_ALL_USERS }

data class StorageVolume(
    val name: String,
    val mountPath: String? = null,
    val capacityBytes: Long? = null,
    val freeBytes: Long? = null,
    val removable: Boolean = false,
)

data class AccessConfiguration(
    val accessName: String? = null,
    val enabled: Boolean = false,
    val entries: List<ServiceEntry> = emptyList(),
)

data class UpdateAccessConfiguration(val accessName: String?, val enabled: Boolean)
