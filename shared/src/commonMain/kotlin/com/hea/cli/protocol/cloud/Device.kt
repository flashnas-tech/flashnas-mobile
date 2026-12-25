package com.hea.cli.protocol.cloud

import com.hea.cli.protocol.common.ServiceEntry

/** Discovery preserves the stable identity instead of returning anonymous URLs. */
data class ResolvedDevice(
    val deviceId: String,
    val accessName: String?,
    val online: Boolean,
    val entries: List<ServiceEntry>,
) {
    init { require(deviceId.isNotBlank()) }
}
