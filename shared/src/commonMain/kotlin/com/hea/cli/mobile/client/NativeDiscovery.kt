package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.serialization.json.*

internal const val DISCOVER_NATIVE_CONNECTION = "discovery.connectionResolve"

/** Transport information has no user identity and never grants business authorization. */
internal class DiscoveredTailcatConnection internal constructor(
    val deviceId: String,
    val stale: Boolean,
    private val material: TailcatMaterial,
    private val fromImportedCard: Boolean = false,
) {
    val port: Int get() = material.port
    fun materialForTransport(): TailcatMaterial = material
    fun capabilityForTransport(): String = material.capabilityForTransport()
    /** Call only after the NAS has authenticated the account and its device identity. */
    fun bindAuthenticatedAccount(scope: AccountScope): TailcatConnection {
        if (scope.server.deviceId != deviceId) fail("identity_mismatch")
        return material.forAccount(scope, fromImportedCard)
    }
    override fun toString(): String = "DiscoveredTailcatConnection([redacted])"
}

/** Short-lived candidates; the logical origin is never a public URL or a system HTTP target. */
internal class DiscoveredServer(
    val deviceId: String,
    http: List<ClientEndpoint>,
    val native: DiscoveredTailcatConnection?,
    attemptId: String,
) {
    init {
        requireIdentifier(attemptId)
        if (native != null && native.deviceId != deviceId || http.any {
            it.expectedDeviceId != deviceId || it.transport != com.hea.cli.protocol.common.EndpointTransport.HTTP
        }) fail("identity_mismatch")
    }
    val nativeCandidate = native?.let { ClientEndpoint("https://tailcat-$attemptId.invalid", false, deviceId,
        com.hea.cli.protocol.common.ConnectionPath.UNKNOWN, com.hea.cli.protocol.common.EndpointTransport.TAILCAT) }
    val candidates = http + listOfNotNull(nativeCandidate)
    init { if (candidates.isEmpty()) fail("no_candidates") }
    fun contains(candidate: ClientEndpoint): Boolean = candidate in candidates
    override fun toString() = "DiscoveredServer([redacted])"
}

internal class TailcatMaterial(val port: Int, private val capability: String, val syncPort: Int? = null) {
    fun capabilityForTransport(): String = capability
    fun forAccount(scope: AccountScope, fromImportedCard: Boolean = false): TailcatConnection =
        TailcatConnection(scope, port, capability, syncPort, fromImportedCard)
    override fun toString(): String = "TailcatMaterial([redacted])"
}

/** Shared by authenticated LAN acquisition and local protected server cache. */
internal fun decodeTailcatMaterial(row: JsonObject): TailcatMaterial {
    fun text(key: String): String = (row[key] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content ?: fail("invalid_response")
    fun integer(key: String): Int = (row[key] as? JsonPrimitive)
        ?.takeUnless { it.isString }?.intOrNull ?: fail("invalid_response")
    if (integer("schemaVersion") != 1 || text("provider") != "tailcat") fail("invalid_response")
    val port = integer("port")
    val syncPort = row["syncPort"]?.takeUnless { it == JsonNull }?.let { integer("syncPort") }
    val capability = text("capability")
    if (port !in 1..65535 || syncPort != null && (syncPort !in 1..65535 || syncPort == port) || capability.isEmpty() || capability.length > 4096 ||
        capability.any { it.code !in 33..126 }) fail("invalid_response")
    return TailcatMaterial(port, capability, syncPort)
}
