package com.hea.cli.mobile.client

import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.serialization.json.*

internal fun entitlementRefused(code: String) =
    code == "entitlement_required" || code == "entitlement_verification_required"

internal fun ProtocolFailure.entitlementCode(): String? =
    (this as? ProtocolFailure.Remote)?.code?.takeIf(::entitlementRefused)

/** Validate association before interpreting an error as a NAS authentication decision. */
internal fun validateNasRpcEnvelope(envelope: JsonObject, requestId: String) {
    if (envelope["jsonrpc"] != JsonPrimitive("2.0") || envelope.text("id") != requestId ||
        (envelope["error"] != null) == (envelope["result"] != null)) fail("invalid_response")
}

/** Only an explicit NAS upload refusal may explain a 403. Never echo a provider's text. */
internal fun uploadEntitlementFailure(status: Int, mediaType: String?, body: () -> ByteArray): String? {
    if (status != 403 || !mediaType?.substringBefore(';')?.trim().equals("application/json", ignoreCase = true))
        return null
    val refusal = try {
        val bytes = body()
        if (bytes.size > 4096) return null
        Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject ?: return null
    } catch (_: IllegalArgumentException) { return null }
    if (refusal["code"] != JsonPrimitive("PERMISSION_DENIED")) return null
    val reason = (refusal["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return clientRpcFailure("1002", reason).code.takeUnless { it == "permission_denied" }
}

/** HTTP/provider status never becomes a NAS authorization rejection. */
internal fun clientAuthorizationFailure(error: ClientException?, accountProtected: Boolean,
    credentialVerification: Boolean = false): com.hea.cli.common.session.AuthorizationFailure {
    if (error?.remoteAccessFailure != null || error?.code == "http_failed" || error?.code?.startsWith("http_") == true)
        return com.hea.cli.common.session.AuthorizationFailure.NONE
    return com.hea.cli.common.session.authorizationFailure(
        if (error?.code == "rpc_failed") error.detail else error?.code, accountProtected, credentialVerification)
}

/** Stable contracts/common/error.rs codes, independent of localized server messages.
 * Preserve the raw code for existing authentication gates; unknown codes prove no rejection.
 */
internal fun clientRpcFailure(raw: String, reason: String? = null): ClientException = ClientException(when (raw) {
    "1001" -> "unauthenticated"
    "-32602" -> "invalid_params"
    "1002" -> when (reason) {
        "ENTITLEMENT_REQUIRED" -> "entitlement_required"
        "ENTITLEMENT_VERIFICATION_REQUIRED" -> "entitlement_verification_required"
        else -> "permission_denied"
    }
    "1003" -> "not_found"
    "1004" -> "already_exists"
    "1005" -> "conflict"
    "1006" -> "unsupported"
    else -> "rpc_failed"
}, raw)
