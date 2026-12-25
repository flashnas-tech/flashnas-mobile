package com.hea.cli.mobile.client

import com.hea.cli.common.routing.Endpoint
import com.hea.cli.common.routing.NetworkState
import com.hea.cli.protocol.common.Outcome
import kotlinx.serialization.json.*

/** Public facade server facts. Never part of account identity or route authorization. */
data class ClientServerInfo(
    val deviceId: String,
    val displayName: String,
    val brandId: String,
    val serverVersion: String,
    val updatePlan: String?,
    val cloudRpcUrl: String? = null,
    val platform: ClientServerPlatform? = null,
    val accessName: String? = null,
    val accessEnabled: Boolean? = null,
) {
    /** An unavailable/unsynchronized snapshot cannot revoke a saved locator. */
    fun resolvedAccessName(previous: String?): String? = when (accessEnabled) {
        false -> null
        else -> accessName?.trim()?.takeIf { it.isNotEmpty() } ?: previous
    }
    /** Cloud update plans are stable and test; only test has a badge. */
    val updatePlanBadge: String? get() = updatePlan?.trim()?.takeIf { it == "test" }
}

internal fun decodeClientServerInfo(server: JsonObject) = ClientServerInfo(
    accessEnabled = (server["accessEnabled"] as? JsonPrimitive)?.booleanOrNull,
    platform = (server["platform"] as? JsonObject)?.let { ClientServerPlatform(it.text("os"), it.text("architecture")) },
    accessName = server.text("accessName").trim().takeIf { it.isNotEmpty() },
    deviceId = server.text("deviceId").ifBlank { fail("invalid_response") },
    displayName = server.text("displayName"),
    brandId = server.text("brandId"),
    serverVersion = server.text("serverVersion"),
    cloudRpcUrl = server.text("cloudRpcUrl").takeIf { it.isNotBlank() },
    updatePlan = server.text("updatePlan").trim().takeIf { it.isNotEmpty() },
)

/** Discovery consumes the same bootstrap response as identity verification. */
fun interface ServerSummaryProbe {
    suspend fun verify(endpoint: Endpoint, network: NetworkState): Outcome<ClientServerInfo>
}
