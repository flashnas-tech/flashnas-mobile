package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

/** Only a three-parameter, authenticated member read may produce this result.
 * It says nothing about the user's right to this directory in the new session. */
internal class SyncSessionMemberMissing : Exception("sync_session_member_missing")

internal interface PhoneRecoveryNative {
    // Private to the coordinator. Never return these values to a WebView or the NAS.
    suspend fun phoneProof(id: String, path: String): PhoneProof
    suspend fun phoneState(): JsonObject?
}

internal data class PhoneProof(val root: JsonObject, val certificate: String, val session: String, val consentCurrent: Boolean = true)

internal enum class PhoneRecord { MEMBER, RETAINED, RECEIPT }

private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
private fun JsonObject.isPhoneMember(folder: String) =
    this["folderId"] == JsonPrimitive(folder) && string("enrollmentId") != null &&
        string("serverDeviceId") != null && ("revision" !in this || syncRevision() != null)

internal fun JsonObject.phoneRecord(folder: String): PhoneRecord? {
    if ("pendingRevoke" in this || "leaving" in this) return null
    if ("paused" in this && this["paused"] !in setOf(JsonPrimitive(true), JsonPrimitive(false))) return null
    if ("pending" in this) {
        val request = this["pending"] as? JsonObject ?: return null
        if ("enrollment" in this || this["phoneLocation"] !is JsonObject ||
            "phonePrevious" in this && (this["phonePrevious"] as? JsonObject)?.isPhoneMember(folder) != true ||
            "phoneReceipt" in this && (this["phoneReceipt"] as? JsonObject)?.isPhoneMember(folder) != true ||
            (request.keys - "mobileId") != setOf("operationId","expectedRevision","deviceId","deviceName","folderId") ||
            "mobileId" in request && request.string("mobileId") == null || request["folderId"] != JsonPrimitive(folder) ||
            request.string("operationId") == null || request.string("deviceId") == null ||
            request.string("deviceName") == null || (request["expectedRevision"] as? JsonPrimitive)
                ?.takeUnless { it.isString }?.longOrNull?.let { it >= 0 } != true ||
            string("phoneSession") == null || string("phoneCertificate") == null) return null
        return PhoneRecord.RECEIPT
    }
    if (keys - "sharedGrant" == setOf("paused") && this["paused"] == JsonPrimitive(true)) return PhoneRecord.RETAINED
    val enrollment = this["enrollment"] as? JsonObject ?: return null
    if (!enrollment.isPhoneMember(folder)) return null
    return PhoneRecord.MEMBER
}

/** A confirmation is bound to one host, one folder and one checked local snapshot. */
class SyncPhoneReview internal constructor(
    val reply: JsonObject,
    internal val ticket: String? = null,
    internal val confirm: (suspend () -> JsonObject)? = null,
)

internal data class PhoneCandidate(
    val id: String, val path: String, val saved: JsonObject, val proof: PhoneProof, val shared: Boolean,
) {
    val record = checkNotNull(saved.phoneRecord(id)) { "sync_foreign_root" }
    val enrollment get() = saved["enrollment"] as? JsonObject
    val pending get() = saved["pending"] as? JsonObject
    val keepPaused get() = record != PhoneRecord.RETAINED && saved["paused"] == JsonPrimitive(true)
    init {
        if (record == PhoneRecord.RECEIPT) check(saved["phoneSession"] == JsonPrimitive(proof.session) &&
            saved["phoneCertificate"] == JsonPrimitive(proof.certificate)) { "sync_foreign_root" }
    }
}

internal suspend fun SyncNative.phoneCandidate(id: String, path: String): PhoneCandidate {
    check(available && path.isNotBlank()) { "sync_engine_unavailable" }
    val location = location()
    check(location["locationBound"] == JsonPrimitive(true) && location["localPath"] == JsonPrimitive(path)) { "sync_foreign_root" }
    val recovery = this as PhoneRecoveryNative
    val proof = recovery.phoneProof(id, path)
    val saved = checkNotNull(recovery.phoneState()) { "sync_foreign_root" }
    return PhoneCandidate(id, path, saved, proof, location["sharedBinding"] == JsonPrimitive(true))
}

internal fun JsonObject.checkPhoneDirectory(id: String, minimum: Long) {
    val location = checkNotNull(this["location"] as? JsonObject) { "sync_state_invalid" }
    check(location.string("spaceId") != null && (location["path"] as? JsonPrimitive)?.isString == true &&
        directoryMembers(JsonPrimitive(id)) != null && getValue("revision").jsonPrimitive.long >= minimum) { "sync_state_invalid" }
}

internal fun JsonObject.checkEnrollment(id: String, previous: JsonObject?, request: JsonObject) {
    check(this["folderId"] == JsonPrimitive(id) && string("enrollmentId") != null && string("serverDeviceId") != null &&
        (previous == null || previous["serverDeviceId"] == this["serverDeviceId"]) &&
        (syncRevision() ?: -1) > request.getValue("expectedRevision").jsonPrimitive.long) { "sync_state_invalid" }
}

internal suspend fun AccessWire.readPhoneFolder(id: String, minimum: Long): JsonObject =
    call("sync.status", buildJsonObject { put("folderId", id) }, false).also { it.checkPhoneDirectory(id, minimum) }

internal suspend fun AccessWire.readPhoneMember(folder: JsonObject, enrollment: JsonObject): JsonObject {
    val member = call("sync.status", JsonObject(enrollment.filterKeys {
        it == "folderId" || it == "enrollmentId" || it == "serverDeviceId"
    }), false)
    check(member["location"] == folder["location"] && member["revision"] == folder["revision"] &&
        member.syncMembers(enrollment)?.singleOrNull() == enrollment.getValue("enrollmentId") &&
        enrollment.getValue("enrollmentId") in checkNotNull(folder.syncMembers(enrollment))) { "sync_state_invalid" }
    return member
}
