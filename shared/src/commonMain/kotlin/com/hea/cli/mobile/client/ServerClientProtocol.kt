package com.hea.cli.mobile.client

internal class ServerClientProtocol(private val wire: ClientWire) {
    suspend fun bootstrap(candidate: ClientEndpoint): ClientConnectionSetup = decodeClientConnectionSetup(
        candidate, wire.rpc(candidate.address.trimEnd('/') + ServerContract.RPC, ServerContract.BOOTSTRAP, fields()))

    suspend fun login(
        candidate: ClientEndpoint,
        name: String,
        password: String,
        deviceInfo: Map<String, String>,
    ): AuthenticatedClient {
        if (name.isEmpty() || password.isEmpty()) fail("missing_credentials")
        val endpoint = candidate.address.trimEnd('/') + ServerContract.RPC
        val bootstrap = wire.rpc(endpoint, ServerContract.BOOTSTRAP, fields())
        val id = bootstrap.obj("server").text("deviceId")
        if (id.isEmpty() || candidate.expectedDeviceId?.let { it != id } == true)
            fail("identity_mismatch")
        val challenge = wire.rpc(endpoint, ServerContract.PRE_AUTH,
            fields("userName" to name, "purpose" to "login"))
        if (challenge.text("algorithm") != "challenge_v1") fail("unsupported_auth_algorithm")
        fun required(key: String) = challenge.text(key).ifEmpty { fail("invalid_response") }
        val result = wire.rpc(endpoint, ServerContract.LOGIN, fields(
            "userName" to name, "preAuthId" to required("preAuthId"),
            "clientProof" to wire.hash(required("challenge") + wire.hash(required("salt") + password)),
            "sessionTransport" to "bearer",
            "deviceInfo" to deviceInfo.filterKeys { it in setOf("deviceId", "deviceName", "osType", "osVersion", "appVersion") },
        ))
        val context = result.obj("context")
        if (context.obj("server").text("deviceId") != id) fail("identity_mismatch")
        val user = context.obj("user")
        return AuthenticatedClient(ClientSession(id,
            user.text("userId").ifEmpty { fail("invalid_response") },
            user.text("userName").ifEmpty { fail("invalid_response") },
            candidate, wire.uuid(), false, user.flag("needChangePassword"),
            presentation = ClientAccountPresentation(user.text("nickname"), context.obj("server").text("displayName"))),
            result.obj("session").text("accessToken").ifEmpty { fail("invalid_response") },
            result.obj("session").number("expiresAt") ?: fail("invalid_response"),
            server = decodeClientServerInfo(context.obj("server")),
            nickname = user.text("nickname").takeIf { it.isNotBlank() },
            personalRoot = context.text("personalRoot").takeIf { it.isNotEmpty() })
    }

    suspend fun register(candidate: ClientEndpoint, name: String, password: String, personalRoot: String? = null, nickname: String? = null) {
        candidate.requireRegistrationTransport()
        if (name.isBlank() || password.isEmpty()) fail("missing_credentials")
        val endpoint = candidate.address.trimEnd('/') + ServerContract.RPC
        if (bootstrap(candidate).step != ClientConnectionStep.REGISTER) fail("registration_disabled")
        val c = wire.rpc(endpoint, ServerContract.PRE_AUTH, fields("userName" to name, "purpose" to "register"))
        if (c.text("algorithm") != "challenge_v1" || c.text("preAuthId").isEmpty() || c.text("salt").isEmpty()) fail("invalid_response")
        wire.rpc(endpoint, ServerContract.REGISTER, fields("userName" to name,
            "preAuthId" to c.text("preAuthId"), "passwordVerifier" to wire.hash(c.text("salt") + password),
            "nickname" to null, "smbCredential" to smbCredential(c,password,wire.hash(c.text("salt")+password),wire::hash)))

    }
}
