package com.hea.cli.protocol.common

data class UserIdentity(val userId: String, val userName: String) {
    init {
        require(userId.isNotBlank())
        require(userName.isNotBlank())
    }
}

data class DeviceIdentity(val deviceId: String? = null, val serialNumber: String? = null)
