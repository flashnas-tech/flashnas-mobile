package com.hea.cli.protocol.usercenter

import com.hea.cli.protocol.common.DeviceIdentity
import com.hea.cli.protocol.common.UserIdentity

data class ClientDevice(
    val id: String? = null,
    val name: String? = null,
    val model: String? = null,
    val osType: String? = null,
    val osVersion: String? = null,
    val appVersion: String? = null,
)

data class PreAuthChallenge(
    val id: String,
    val challenge: String,
    val salt: String,
    val newSalt: String? = null,
    val algorithm: String,
    val expiresAtEpochMillis: Long,
)

data class LoginProof(
    val userName: String,
    val preAuthId: String,
    val clientProof: String,
    val clientDevice: ClientDevice? = null,
)

data class SessionGrant(
    val user: UserIdentity,
    val token: String,
    val role: UserRole,
    val expiresInMinutes: Long? = null,
    val activated: Boolean = true,
    val requiresPasswordChange: Boolean = false,
    val device: DeviceIdentity? = null,
)

enum class UserRole { ADMIN, MEMBER, OTHER }

data class UserProfile(val identity: UserIdentity, val role: UserRole, val enabled: Boolean = true)

data class RegisteredUser(val userId: String)

data class CreatedUser(val identity: UserIdentity, val role: UserRole)

data class RegisterUser(
    val userName: String,
    val preAuthId: String,
    val passwordVerifier: String,
    val lanId: String? = null,
)

data class ChangePassword(
    val preAuthId: String,
    val oldPasswordProof: String,
    val newPasswordVerifier: String,
)

data class AddUser(
    val userName: String,
    val preAuthId: String,
    val passwordVerifier: String,
    val role: UserRole,
)

data class ResetUserPassword(
    val userName: String,
    val preAuthId: String,
    val newPasswordVerifier: String,
)
