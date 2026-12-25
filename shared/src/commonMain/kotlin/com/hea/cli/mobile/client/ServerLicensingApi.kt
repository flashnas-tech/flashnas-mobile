package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import kotlinx.serialization.json.*

enum class ClientLicenseVerification(val wire: String) {
    MISSING("missing"), VERIFIED("verified"), CLOCK_INVALID("clockInvalid")
}
enum class ClientLicenseOperationState(val wire: String) {
    PENDING("pending"), RECONCILING("reconciling"), APPLIED("applied"), REJECTED("rejected"), NEEDS_INPUT("needsInput")
}
data class ClientLicenseAccess(val allowed: Boolean, val validUntil: Long?, val reason: String)
data class ClientLicenseTrial(val deviceId: String, val startedAt: Long, val validUntil: Long, val revision: Long)
data class ClientLicenseSummary(
    val deviceId: String,
    val formalActivation: Boolean,
    val formalActivationUntil: Long?,
    val nasBusiness: ClientLicenseAccess,
    val cloudDiscovery: ClientLicenseAccess,
    val trial: ClientLicenseTrial?,
    val revision: Long,
)
data class ClientLicenseStatus(
    val deviceId: String,
    val verification: ClientLicenseVerification,
    val canUseNasBusiness: Boolean,
    val status: ClientLicenseSummary?,
    val observedAt: Long,
    private val certificateOnly: Boolean = false,
    private val trialDays: Int? = null,
) {
    /** Render an observation, never grant access. elapsedMillis is relative to receipt, not a phone timestamp. */
    fun presentation(elapsedMillis: Long): ClientLicensePresentation {
        val unknown = ClientLicensePresentation(ClientLicensePhase.UNKNOWN)
        if (verification == ClientLicenseVerification.CLOCK_INVALID) return ClientLicensePresentation(ClientLicensePhase.CLOCK_INVALID)
        val value = status ?: return unknown
        if (verification != ClientLicenseVerification.VERIFIED || observedAt < 0 || value.deviceId != deviceId) return unknown
        val access = value.nasBusiness
        if (value.formalActivation) {
            if (certificateOnly && (access.reason != "perpetual" || value.formalActivationUntil != null ||
                access.validUntil != null)) return unknown
            return if (canUseNasBusiness && access.allowed) ClientLicensePresentation(ClientLicensePhase.ACTIVE,
                until = value.formalActivationUntil) else unknown
        }
        // Conflicting observations cannot prove expiration or activation. Only a coherent
        // running trial can be counted down with elapsed time since the observation.
        if (certificateOnly) {
            if (value.formalActivationUntil != null || access.allowed != canUseNasBusiness) return unknown
            val deadline = access.validUntil ?: value.trial?.validUntil
            val consistent = when (access.reason) {
                "awaitingSetup" -> !access.allowed && deadline == null && value.revision == 0L
                "expired" -> !access.allowed && deadline != null && deadline <= observedAt
                "trial" -> access.allowed && deadline != null && deadline > observedAt
                else -> false
            }
            if (!consistent) return unknown
        }
        // The server has already combined any extension with the original local trial.
        val until = access.validUntil ?: value.trial?.validUntil
            ?: return if (!access.allowed && !canUseNasBusiness &&
                (access.reason == "none" || (access.reason == "awaitingSetup" && value.revision == 0L)))
                ClientLicensePresentation(ClientLicensePhase.UNSTARTED,
                    trialDays = if (certificateOnly && access.reason == "awaitingSetup") trialDays else null) else unknown
        if (until < 0) return unknown
        val remaining = (until - observedAt).coerceAtLeast(0L) - elapsedMillis.coerceAtLeast(0L)
        if (remaining <= 0L || access.reason == "expired")
            return ClientLicensePresentation(ClientLicensePhase.EXPIRED, until)
        if (!canUseNasBusiness || !access.allowed) return unknown
        return ClientLicensePresentation(ClientLicensePhase.TRIAL, until, (remaining - 1L) / 60_000L + 1L)
    }
}

enum class ClientLicensePhase { UNKNOWN, CLOCK_INVALID, UNSTARTED, TRIAL, EXPIRED, ACTIVE }
data class ClientLicensePresentation(
    val phase: ClientLicensePhase,
    val until: Long? = null,
    val minutes: Long = 0,
    val trialDays: Int? = null,
)

data class ClientLicenseOperation(
    val operationId: String,
    val state: ClientLicenseOperationState,
    val cloudError: String?,
    val status: ClientLicenseStatus,
)

/** Use a transport captured for one authenticated account/session, never a mutable active account.
 * NAS owns authorization and persistence. This mapper retains neither codes nor operation state.
 */
class ServerLicensingApi(private val deviceId: String, private val transport: ServerAccountTransport,
                         internal val certificateOnly: Boolean) {
    constructor(deviceId: String, transport: ServerAccountTransport) : this(deviceId, transport, false)

    /** Validate only the file envelope. The selected NAS verifies the original signed bytes. */
    internal fun validateActivation(original: String) {
        if (original.isBlank()) fail("invalid_params")
        if (!certificateOnly) return
        if (original.length > 16384 || original.encodeToByteArray().size > 16384) fail("invalid_params")
        val root = try { Json.parseToJsonElement(original) } catch (_: IllegalArgumentException) { fail("invalid_params") }
        val cert = (if (root is JsonArray) root.singleOrNull() else root) as? JsonObject ?: fail("invalid_params")
        if (cert.keys != setOf("payload", "signature") || cert.values.any {
                it !is JsonPrimitive || !it.isString || it.content.isBlank()
            }) fail("invalid_params")
    }

    init { if (deviceId.isBlank()) fail("invalid_params") }

    suspend fun status(): ClientLicenseStatus = decodeStatus(
        transport.call("licensing.status", fields(), ReplaySafety.READ_ONLY))

    suspend fun refresh(): ClientLicenseStatus = decodeStatus(
        transport.call("licensing.refresh", fields(), ReplaySafety.NON_REPLAYABLE))

    suspend fun activate(operationId: String, expectedRevision: Long, activationCode: String): ClientLicenseOperation {
        validateCommand(operationId, expectedRevision)
        validateActivation(activationCode)
        return command("licensing.activate", operationId, fields("operationId" to operationId,
            "expectedRevision" to expectedRevision, "activationCode" to activationCode))
    }

    suspend fun startTrial(operationId: String, expectedRevision: Long): ClientLicenseOperation {
        validateCommand(operationId, expectedRevision)
        return command("licensing.startTrial", operationId,
            fields("operationId" to operationId, "expectedRevision" to expectedRevision))
    }

    /** Query may reconcile the NAS journal. Unknown results never cause a new activation. */
    suspend fun operation(operationId: String): ClientLicenseOperation {
        if (operationId.isBlank()) fail("invalid_params")
        return command("licensing.operation", operationId, fields("operationId" to operationId))
    }

    private fun validateCommand(id: String, revision: Long) {
        if (id.isBlank() || revision < 0) fail("invalid_params")
    }

    private suspend fun command(method: String, id: String, params: JsonObject): ClientLicenseOperation {
        val row = transport.call(method, params, ReplaySafety.NON_REPLAYABLE)
        if (row.requiredString("operationId") != id) fail("invalid_response")
        val state = row.requiredString("state").let { value ->
            ClientLicenseOperationState.entries.firstOrNull { it.wire == value } ?: fail("invalid_response")
        }
        val error = when (val value = row.requiredValue("cloudError")) {
            JsonNull -> null
            else -> (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it in cloudErrors } ?: fail("invalid_response")
        }
        return ClientLicenseOperation(id, state, error, decodeStatus(row.obj("status")))
    }

    private fun checkDevice(row: JsonObject): String = row.requiredString("deviceId").also {
        if (it != deviceId) fail("identity_mismatch")
    }

    private fun decodeStatus(row: JsonObject): ClientLicenseStatus {
        val id = checkDevice(row)
        val verification = row.requiredString("verification").let { value ->
            ClientLicenseVerification.entries.firstOrNull { it.wire == value } ?: fail("invalid_response")
        }
        val summary = row.optionalObject("status")?.let { status ->
            val summaryId = checkDevice(status)
            val trial = status.optionalObject("trial")?.let {
                ClientLicenseTrial(checkDevice(it), it.requiredLong("startedAt"),
                    it.requiredLong("validUntil"), it.revision())
            }
            ClientLicenseSummary(summaryId, status.requiredBoolean("formalActivation"),
                status.optionalLong("formalActivationUntil"), decodeAccess(status.obj("nasBusiness")),
                decodeAccess(status.obj("cloudDiscovery")), trial, status.revision())
        }
        return ClientLicenseStatus(id, verification, row.requiredBoolean("canUseNasBusiness"), summary,
            row.requiredLong("observedAt"), certificateOnly,
            trialDays = if (certificateOnly) row.optionalTrialDays() else null)
    }

    private fun decodeAccess(row: JsonObject) = ClientLicenseAccess(row.requiredBoolean("allowed"),
        row.optionalLong("validUntil"), row.requiredString("reason"))
}

private val cloudErrors = setOf("INVALID_PARAMS", "UNAUTHORIZED", "FORBIDDEN", "NOT_FOUND", "CONFLICT",
    "EXPIRED", "RATE_LIMITED", "UNAVAILABLE", "INTERNAL")
private fun JsonObject.requiredValue(key: String): JsonElement = get(key) ?: fail("invalid_response")
private fun JsonObject.requiredString(key: String): String = (requiredValue(key) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content ?: fail("invalid_response")
private fun JsonObject.requiredBoolean(key: String): Boolean = (requiredValue(key) as? JsonPrimitive)
    ?.takeUnless { it.isString }?.booleanOrNull ?: fail("invalid_response")
private fun JsonObject.requiredLong(key: String): Long = (requiredValue(key) as? JsonPrimitive)
    ?.takeUnless { it.isString }?.longOrNull ?: fail("invalid_response")
private fun JsonObject.revision(): Long = requiredLong("revision").also { if (it < 0) fail("invalid_response") }
private fun JsonObject.optionalLong(key: String): Long? =
    if (requiredValue(key) == JsonNull) null else requiredLong(key)
private fun JsonObject.optionalObject(key: String): JsonObject? = when (val value = requiredValue(key)) {
    JsonNull -> null
    is JsonObject -> value
    else -> fail("invalid_response")
}
