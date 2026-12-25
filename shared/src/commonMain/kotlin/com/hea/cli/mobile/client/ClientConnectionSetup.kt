package com.hea.cli.mobile.client

import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Shared onboarding decisions; native screens only render the server-authorized next step. */
enum class ClientConnectionStep { REGISTER, LOGIN, SETUP_UNAVAILABLE }

data class ClientConnectionSetup(
    val candidate: ClientEndpoint,
    val server: ClientServerInfo,
    val step: ClientConnectionStep,
    val trialOnPersonalSpace: Boolean = false,
    val trialDays: Int? = null,
)

internal fun ClientEndpoint.requireRegistrationTransport() {
    if (transport != EndpointTransport.HTTP) fail("registration_disabled")
}

// Identity probes still need the server ID even when this route cannot create an account.
internal fun ClientConnectionSetup.forSelectedRoute(): ClientConnectionSetup {
    if (step == ClientConnectionStep.REGISTER) candidate.requireRegistrationTransport()
    return this
}

// An absent or malformed duration must never become a locally assumed offer.
internal fun JsonObject.optionalTrialDays(): Int? = (this["trialDays"] as? JsonPrimitive)
    ?.takeUnless { it.isString }?.content?.toIntOrNull()
    ?.takeIf { it > 0 && it.toLong() * 86_400_000L <= 9_007_199_254_740_991L }

internal fun decodeClientConnectionSetup(candidate: ClientEndpoint, context: JsonObject): ClientConnectionSetup {
    val server = decodeClientServerInfo(context.obj("server"))
    if (candidate.expectedDeviceId?.let { it != server.deviceId } == true) fail("identity_mismatch")
    val setup = context.obj("setup")
    fun requiredFlag(key: String) = (setup[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: fail("invalid_response")
    val initialized = requiredFlag("initialized")
    val allowed = requiredFlag("registrationAllowed")
    if (initialized && allowed) fail("invalid_response")
    val step = when {
        initialized -> ClientConnectionStep.LOGIN
        allowed -> ClientConnectionStep.REGISTER
        else -> ClientConnectionStep.SETUP_UNAVAILABLE
    }
    val trial = (setup["trialOnPersonalSpace"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true
    val eligible = step == ClientConnectionStep.REGISTER && server.brandId == "flashnas" && trial
    return ClientConnectionSetup(candidate.copy(expectedDeviceId = server.deviceId), server, step,
        trialOnPersonalSpace = eligible, trialDays = if (eligible) setup.optionalTrialDays() else null)
}
