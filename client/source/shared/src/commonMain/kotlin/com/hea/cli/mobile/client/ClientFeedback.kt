package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.diagnostics.CrashPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Platform capabilities only. Request signing, workflow and response validation are shared. */
interface FeedbackPlatform {
    fun material(): String
    fun installationId(): String
    fun uuid(): String
    fun now(): Long
    fun osVersion(): String = "unknown"
    fun manufacturer(): String? = null
    fun model(): String? = null
    fun recordFailure(method: String, code: String) {}
    fun recordDiagnostic(event: com.hea.cli.common.logging.LogEvent) {}
    suspend fun exchangeObserved(url: String, method: String, proof: String, body: ByteArray, requestId: String): String = exchange(url,method,proof,body)
    fun sha256(bytes: ByteArray): String
    fun hmac(key: ByteArray, bytes: ByteArray): String
    suspend fun exchange(url: String, method: String, proof: String, body: ByteArray): String
    suspend fun diagnosticLines(): List<String>
    suspend fun crashRecords(): List<String> = emptyList()
    suspend fun load(key: String): String?
    suspend fun save(key: String, value: String)
    suspend fun removeFeedback(key: String): Unit = fail("storage_write_failed")
}

data class NasFeedbackReceipt(val deviceId: String, val operationId: String, val feedbackId: String?, val state: String)
class ServerFeedbackApi(val deviceId: String, private val wire: ServerAccountTransport, val configured: Boolean = true) {
    suspend fun submit(operationId: String, description: String, occurredAt: Long, submission: JsonObject): NasFeedbackReceipt = decode(
        wire.call("feedback.submit", fields("deviceId" to deviceId, "operationId" to operationId,
            "title" to "App feedback", "description" to description, "occurredAt" to occurredAt, "submission" to submission,
            "includeDiagnostics" to true, "diagnosticConsentVersion" to FEEDBACK_CONSENT), ReplaySafety.NON_REPLAYABLE), operationId)
    suspend fun status(operationId: String): NasFeedbackReceipt = decode(wire.call("feedback.status",
        fields("deviceId" to deviceId, "operationId" to operationId), ReplaySafety.READ_ONLY), operationId)
    private fun decode(row: JsonObject, operationId: String): NasFeedbackReceipt {
        if (row.text("deviceId") != deviceId || row.text("operationId") != operationId) fail("identity_mismatch")
        val state = row.text("diagnosticState")
        if (state !in setOf("none", "queued", "pending", "ready", "cancelRequested", "cancelled", "expired", "deleted")) fail("invalid_response")
        val status = if (state == "deleted") when (row["attachment"]) {
            null, JsonNull -> state
            is JsonObject -> "attachmentDeleted"
            else -> fail("invalid_response")
        } else state
        return NasFeedbackReceipt(deviceId, operationId, row.optionalText("feedbackId"), status)
    }
}

private val feedbackMutex = Mutex()
const val FEEDBACK_CONSENT = "feedback-20261101"
/** Transient progress for the initiating view only. Never persisted or replayed. */
enum class FeedbackStage { COLLECTING, SENDING, UPLOADING, WAITING_FOR_NAS }
/** Receipt information only. A disabled retry button does not establish delivery. */
enum class FeedbackDelivery { UNCONFIRMED, NAS_PENDING, COMPLETE }

/** No credentials in this state; native views map status keys to localized copy. */
data class ClientFeedbackState(
    val serverState: String = "checking", // available / offline
    val busy: Boolean = false,
    val appState: String = "idle", // sent / failed / materialMissing
    val nasState: String = "none", // queued / ready / failed / desktopRequired / uncertain
    val feedbackId: String? = null,
    val nasFeedbackId: String? = null,
    val draft: ClientFeedbackDraft? = null,
    val pending: List<ClientFeedbackDraft> = emptyList(),
    val appError: String? = null,
) {
    // A retired operation remains readable and removable. It must not be sent as a new request.
    val retired: Boolean get() = appState == "retired" || nasState == "deleted"
    val appUnavailable: Boolean get() = appState == "materialMissing" || appError == "invalid_address"
    val canRetryApp: Boolean get() = draft != null && !retired && !appUnavailable &&
        appState in setOf("idle", "failed")
    val canRetryNas: Boolean get() = draft?.includeServer == true && !retired &&
        (nasState in setOf("none", "failed", "uncertain") || (nasState == "desktopRequired" && serverState == "available"))
    val canPollNas: Boolean get() = draft?.includeServer == true && !retired && serverState != "offline" &&
        nasState in setOf("queued", "pending", "uncertain")
    val offerNew: Boolean get() = retired || (draft != null && !canRetryApp && !canRetryNas)
    val delivery: FeedbackDelivery
        get() = when {
            appState != "sent" -> FeedbackDelivery.UNCONFIRMED
            draft?.includeServer != true -> FeedbackDelivery.COMPLETE
            nasState == "queued" || nasState == "pending" -> FeedbackDelivery.NAS_PENDING
            nasState == "ready" || nasState == "attachmentDeleted" -> FeedbackDelivery.COMPLETE
            else -> FeedbackDelivery.UNCONFIRMED
        }
    // Once both selected origins have accepted the task, only the NAS owns delivery.
    val submitted: Boolean get() = delivery != FeedbackDelivery.UNCONFIRMED
}

data class ClientFeedbackDraft(val submissionId: String, val description: String,
    val includeAppLogs: Boolean, val includeServer: Boolean, val statusOnly: Boolean = false,
    val savedDelivery: FeedbackDelivery = FeedbackDelivery.UNCONFIRMED)

/** One explicit feedback screen captures one account session. NAS failure never rolls back App success.
 * Pending App bytes/operation are persisted, retries never recollect or silently switch endpoints.
 * No autonomous NAS retry: only a user action on the original session can trigger the server.
 */
class ClientFeedbackController(
    private val platform: FeedbackPlatform,
    private val endpoint: String,
    private val nas: ServerFeedbackApi?,
    private val accountScope: String,
    private val checkContext: suspend () -> Unit,
) {
    private var submissionId: String? = null
    private val mutex = feedbackMutex
    private val endpointHash = platform.sha256(endpoint.encodeToByteArray())
    private val indexKey = platform.sha256(("feedback-index:" + accountScope + ":" + endpointHash).encodeToByteArray())
    private fun taskKey(id: String) = platform.sha256((accountScope + ":" + id).encodeToByteArray())
    private suspend fun pendingIds(): List<String> = platform.load(indexKey)?.let { Json.parseToJsonElement(it).jsonArray.map { value -> value.jsonPrimitive.content } } ?: emptyList()
    private suspend fun saveIndex(ids: List<String>) = platform.save(indexKey, JsonArray(ids.distinct().map(::JsonPrimitive)).toString())
    private suspend fun loadTask(id: String): JsonObject {
        requireIdentifier(id)
        return decodeTask(id, platform.load(taskKey(id)) ?: fail("invalid_response"))
    }
    private fun decodeTask(id: String, raw: String): JsonObject {
        val task = Json.parseToJsonElement(raw).jsonObject
        if (task.text("operationId") != id || task.text("endpointHash") != endpointHash ||
            task.obj("submission").text("originClientInstallationId") != platform.installationId()) fail("identity_mismatch")
        return task
    }
    // The endpoint and embedded configuration are fixed for this controller. No network or log collection.
    private val configurationError: String? by lazy {
        try { appCloud(); null } catch (e: ClientException) { feedbackFailureCode(e) }
    }
    private fun editor(pending: List<ClientFeedbackDraft>) = ClientFeedbackState(
        serverState = state.serverState, pending = pending, appError = configurationError,
        appState = when (configurationError) {
            null -> "idle"
            "feedback_material_missing" -> "materialMissing"
            else -> "failed"
        })

    /** Restoring a row and pressing it must agree about whether there is anything left to send. */
    private fun restored(task: JsonObject): ClientFeedbackState {
        val draft = ClientFeedbackDraft(task.text("operationId"), task.text("description"),
            task.flag("includeAppLogs"), task.flag("includeServer"))
        val current = editor(state.pending).copy(draft = draft, nasState = task.text("nasState"),
            feedbackId = task.optionalText("feedbackId"), nasFeedbackId = task.optionalText("nasFeedbackId"))
        val result = when {
            task["retired"] == JsonPrimitive(true) -> current.copy(appState = "retired", appError = null)
            task.flag("appReady") -> current.copy(appState = "sent", appError = null)
            else -> current
        }
        return result.copy(draft = draft.copy(statusOnly = result.offerNew, savedDelivery = result.delivery))
    }
    private fun draft(task: JsonObject) = checkNotNull(restored(task).draft)
    private suspend fun refreshPending() {
        val ids = pendingIds()
        val pending = ids.mapNotNull { id ->
            // A process can die between removing the snapshot and updating its index.
            requireIdentifier(id)
            val raw = platform.load(taskKey(id)) ?: return@mapNotNull null
            draft(decodeTask(id, raw))
        }
        if (ids.size != pending.size) saveIndex(pending.map { it.submissionId })
        state = state.copy(pending = pending)
    }

    /** Remove only the selected local retry snapshot. No network cancellation or log deletion. */
    @Throws(Exception::class)
    suspend fun discard(id: String): ClientFeedbackState = mutex.withLock {
        checkContext()
        val ids = pendingIds()
        if (id !in ids) fail("invalid_params")
        val task = loadTask(id)
        if (nas != null && task.flag("includeServer") && task.obj("submission").optionalText("targetDeviceId") != nas.deviceId)
            fail("identity_mismatch")
        val remaining = ids.filterNot { it == id }
        val pending = remaining.map { draft(loadTask(it)) }
        checkContext()
        withContext(NonCancellable) {
            platform.removeFeedback(taskKey(id))
            try { saveIndex(remaining) }
            catch (e: Exception) {
                platform.save(taskKey(id), task.toString())
                throw e
            }
            if (submissionId == id) {
                submissionId = null
                state = editor(pending)
            } else state = state.copy(pending = pending)
        }
        checkContext()
        state
    }

    // Validate only this installation's configuration. A later build can restore support.
    private fun appCloud(): ClientCloud {
        val raw = platform.material().takeIf { it.isNotBlank() } ?: fail("feedback_material_missing")
        return try { ClientCloud(platform, endpoint, raw, checkContext) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if ((e as? ClientException)?.code == "invalid_address") throw e
            fail("feedback_material_missing")
        }
    }

    /** Selecting a saved submission never sends a request. Explicit submit is still required. */
    @Throws(Exception::class)
    suspend fun resume(id: String): ClientFeedbackState = mutex.withLock {
        checkContext()
        if (id !in pendingIds()) fail("invalid_params")
        val task = loadTask(id)
        if (nas != null && task.flag("includeServer") && task.obj("submission").optionalText("targetDeviceId") != nas.deviceId) fail("identity_mismatch")
        val result = restored(task)
        submissionId = id
        state = result
        state
    }

    @Throws(Exception::class)
    suspend fun newSubmission(): ClientFeedbackState = mutex.withLock {
        checkContext(); submissionId = null
        state = editor(state.pending)
        state
    }
    var state = ClientFeedbackState()
        private set

    @Throws(Exception::class)
    suspend fun prepare(): ClientFeedbackState = mutex.withLock {
        checkContext()
        // Both platforms supply a NAS transport only for the current signed-in session.
        if (submissionId == null) state = editor(state.pending)
        state = state.copy(serverState = if (nas?.configured == true) "available" else "offline")
        refreshPending()
        state
    }

    /** Read the receipt only. NAS owns upload/retry after accepting the operation. */
    @Throws(Exception::class)
    suspend fun refreshServerStatus(): ClientFeedbackState = mutex.withLock {
        checkContext()
        if (!state.canPollNas) return@withLock state
        val id = submissionId ?: return@withLock state
        val server = nas?.takeIf { it.configured } ?: return@withLock state
        var task = loadTask(id)
        if (task["retired"] == JsonPrimitive(true) || !task.flag("includeServer") ||
            task.text("nasState") !in setOf("queued", "pending", "uncertain")) return@withLock state
        if (task.obj("submission").optionalText("targetDeviceId") != server.deviceId) fail("identity_mismatch")
        val receipt = server.status("$id-nas")
        checkContext()
        task = task.with("nasState", JsonPrimitive(receipt.state))
            .with("nasFeedbackId", receipt.feedbackId?.let(::JsonPrimitive) ?: JsonNull)
        platform.save(taskKey(id), task.toString())
        checkContext()
        if (task.flag("appReady") && receipt.state in setOf("ready", "attachmentDeleted")) saveIndex(pendingIds().filterNot { it == id })
        checkContext()
        state = state.copy(nasState = receipt.state, nasFeedbackId = receipt.feedbackId)
        refreshPending()
        state
    }

    @Throws(Exception::class)
    suspend fun submit(description: String, includeAppLogs: Boolean, includeServer: Boolean): ClientFeedbackState =
        submitWithProgress(description, includeAppLogs, includeServer) {}

    @Throws(Exception::class)
    suspend fun submitWithProgress(description: String, includeAppLogs: Boolean, includeServer: Boolean,
                                   onStage: (FeedbackStage) -> Unit): ClientFeedbackState = mutex.withLock {
        if (description.isBlank() || description.encodeToByteArray().size > 16000) fail("invalid_params")
        checkContext()
        state = state.copy(busy = true)
        try {
            val operationId = submissionId ?: platform.uuid()
            val storageKey = taskKey(operationId)
            val indexed = pendingIds()
            // A stale view cannot recreate a removed task or reopen a completed one.
            if (submissionId != null && operationId !in indexed) fail("feedback_frozen")
            val old = if (submissionId != null) loadTask(operationId) else null
            if (old != null && (old["retired"] == JsonPrimitive(true) || old.text("nasState") == "deleted")) {
                state = state.copy(appState = if (old["retired"] == JsonPrimitive(true)) "retired" else state.appState,
                    nasState = old.text("nasState"))
                return@withLock state.copy(busy = false)
            }
            if (old == null && platform.load(storageKey) != null) fail("identity_mismatch")
            if (old != null && (old.text("description") != description || old.flag("includeAppLogs") != includeAppLogs ||
                old.flag("includeServer") != includeServer || old.text("endpointHash") != endpointHash)) fail("feedback_frozen")
            val textOnly = !includeAppLogs && platform.usesLocalNasDiscovery()
            val submission = fields("submissionId" to operationId, "originClientInstallationId" to platform.installationId(),
                "targetDeviceId" to nas?.deviceId?.takeIf { includeServer || !platform.usesLocalNasDiscovery() })
            var task = old ?: fields("operationId" to operationId, "occurredAt" to platform.now(), "collectedAt" to platform.now(),
                "endpointHash" to endpointHash, "description" to description, "includeAppLogs" to includeAppLogs,
                "includeServer" to includeServer, "sendAttachment" to !textOnly, "submission" to submission, "feedbackId" to null, "appReady" to false,
                "nasState" to "none", "nasFeedbackId" to null)
            suspend fun persist() { platform.save(storageKey, task.toString()) }
            if (old == null) {
                persist()
                saveIndex(indexed + operationId)
                submissionId = operationId
            }
            // A concurrent status read may have recorded acceptance since this screen last rendered.
            state = state.copy(draft = draft(task), nasState = task.text("nasState"),
                nasFeedbackId = task.optionalText("nasFeedbackId"))
            val operation = task.text("operationId")
            try {
            if (!task.flag("appReady") && state.canRetryApp) {
                val cloud = appCloud()
                if (task["diagnostics"] == null) {
                    if (includeAppLogs) onStage(FeedbackStage.COLLECTING)
                    task = task.with("diagnostics", fields("schemaVersion" to 1, "submission" to task.obj("submission"),
                        "version" to cloud.version, "logs" to JsonArray(if (includeAppLogs) feedbackDiagnosticRecords(platform.diagnosticLines()) else emptyList()),
                        "crashes" to JsonArray(if (includeAppLogs) platform.crashRecords().mapNotNull { raw -> CrashPolicy.normalize(raw)?.let { Json.parseToJsonElement(it) } } else emptyList())))
                    persist()
                }
                onStage(FeedbackStage.SENDING)
                // Pre-existing submissions keep their original request and attachment on retry.
                val sendAttachment = task["sendAttachment"] == null || task.flag("sendAttachment")
                checkContext()
                val feedback = cloud.feedback("feedback.create", fields("operationId" to operation, "kind" to "userFeedback",
                    "title" to "App feedback", "description" to description, "occurredAt" to task.number("occurredAt"),
                    "version" to task.obj("diagnostics").text("version"), "crash" to null, "diagnosticConsentVersion" to FEEDBACK_CONSENT.takeIf { sendAttachment },
                    "submission" to task.obj("submission"), "collectedAt" to task.number("collectedAt")))
                val id = feedback.text("id").also { requireIdentifier(it) }
                if (feedback.text("ownerId") != platform.installationId()) fail("identity_mismatch")
                task = task.with("feedbackId", JsonPrimitive(id)); persist()
                if (sendAttachment) {
                    val bytes = task.obj("diagnostics").toString().encodeToByteArray()
                    val hash = platform.sha256(bytes)
                    val attachment = cloud.feedback("feedback.prepareAttachment", fields("feedbackId" to id,
                        "operationId" to "$operation-attachment", "filename" to "app-diagnostics.json",
                        "sizeBytes" to bytes.size, "sha256" to hash, "diagnosticConsentVersion" to FEEDBACK_CONSENT))
                    val attachmentId = attachment.text("id").also { requireIdentifier(it) }
                    if (attachment.text("feedbackId") != id || attachment.text("sha256") != hash || attachment.number("sizeBytes") != bytes.size.toLong()) fail("invalid_response")
                    checkContext()
                    onStage(FeedbackStage.UPLOADING)
                    val uploaded = cloud.uploadFeedback(attachmentId, bytes)
                    if (uploaded.text("id") != attachmentId || uploaded.text("state") != "ready" || uploaded.text("sha256") != hash || uploaded.number("sizeBytes") != bytes.size.toLong()) fail("invalid_response")
                }
                task = task.with("appReady", JsonPrimitive(true)); persist()
            }
            if (task.flag("appReady")) state = state.copy(appState = "sent", appError = null, feedbackId = task.optionalText("feedbackId"))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if ((e as? ClientException)?.code == "feedback_retired") {
                    task = task.with("retired", JsonPrimitive(true))
                    persist()
                    state = state.copy(appState = "retired", appError = null, feedbackId = task.optionalText("feedbackId"))
                } else state = state.copy(appState = if ((e as? ClientException)?.code == "feedback_material_missing")
                    "materialMissing" else "failed", appError = feedbackFailureCode(e))
            }
            if (state.canRetryNas) {
                val nasState = try {
                    checkContext()
                    onStage(FeedbackStage.WAITING_FOR_NAS)
                    if (nas == null || !nas.configured) {
                        state = state.copy(serverState = "offline")
                        "desktopRequired"
                    } else {
                        // Persist uncertainty before dispatch. A lost reply is reconciled by same operation ID.
                        task = task.with("nasState", JsonPrimitive("uncertain")); persist()
                        checkContext()
                        val receipt = nas.submit("$operation-nas", task.text("description"), task.number("occurredAt") ?: fail("invalid_response"), task.obj("submission"))
                        checkContext()
                        task = task.with("nasFeedbackId", receipt.feedbackId?.let(::JsonPrimitive) ?: JsonNull)
                        receipt.state
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { "uncertain" }
                checkContext()
                task = task.with("nasState", JsonPrimitive(nasState)); persist()
            }
            state = state.copy(nasState = task.text("nasState"), nasFeedbackId = task.optionalText("nasFeedbackId"))
            if (task.flag("appReady") && (!includeServer || task.text("nasState") in setOf("ready", "attachmentDeleted"))) {
                saveIndex(pendingIds().filterNot { it == operationId })
            }
            refreshPending()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            state = state.copy(appState = if (state.appState == "sent") "sent" else if ((e as? ClientException)?.code == "feedback_material_missing") "materialMissing" else "failed",
                appError = if (state.appState == "sent") state.appError else feedbackFailureCode(e))
        } finally { state = state.copy(busy = false) }
        state
    }
}

private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))
private fun JsonObject.optionalText(key: String): String? = get(key)?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
internal fun requireIdentifier(value: String) { if (!value.matches(Regex("[A-Za-z0-9_.-]{1,128}"))) fail("invalid_response") }

private val geometryField = Regex("(safe|pane|fold[01])(Left|Top|Right|Bottom)")
private fun isWindowField(key: String, value: String): Boolean {
    fun number(range: IntRange) = value.toIntOrNull()?.let { it in range && value == it.toString() } == true
    return when (key) {
        "layoutTrigger" -> value in setOf("created", "recreated", "changed")
        "navigation" -> value in setOf("wide", "rail", "bottom", "hidden")
        "surface" -> value in setOf("files", "photos", "more", "mine", "connection")
        "orientation" -> value in setOf("portrait", "landscape", "unknown")
        "appLanguage" -> com.hea.cli.mobile.app.AppLanguages.selected(value) != null
        "fold0Axis", "fold1Axis" -> value in setOf("vertical", "horizontal")
        "fold0Posture", "fold1Posture" -> value in setOf("flat", "half")
        "dark", "multiWindow", "foldReported", "fold0Separating", "fold1Separating",
        "fold0Occluded", "fold1Occluded" -> value == "true" || value == "false"
        "windowWidth", "windowHeight", "safeWidthDp", "safeHeightDp" -> number(1..65535)
        "densityDpi" -> number(1..2000)
        "fontPercent" -> number(1..1000)
        "foldCount" -> number(0..16)
        else -> geometryField.matches(key) && number(0..65535)
    }
}

/** Same projection for local export and upload; no params, paths, tokens or exception messages. */
internal fun feedbackLogRecord(line: String): JsonObject? = runCatching {
    val row = Json.parseToJsonElement(line).jsonObject
    val event = row.text("event").takeIf { it.matches(Regex("[a-z][a-z0-9_.]{0,100}")) } ?: return null
    val result = mutableMapOf<String, JsonElement>("event" to JsonPrimitive(event))
    for (key in listOf("timestamp", "level", "component", "errorType")) {
        val value = (row[key] as? JsonPrimitive)?.content ?: continue
        if (value.matches(Regex("[A-Za-z0-9_.:+-]{1,160}"))) result[key] = JsonPrimitive(value)
    }
    val indicatorEvent = event == "indicator.displayed" && result["component"] == JsonPrimitive("mobile.connection")
    val values = (row["fields"] as? JsonObject).orEmpty().filter { (key, value) ->
        val text = (value as? JsonPrimitive)?.content ?: return@filter false
        if (event == "window.layout" || result["component"] == JsonPrimitive("mobile.window")) {
            return@filter event == "window.layout" && result["component"] == JsonPrimitive("mobile.window") &&
                isWindowField(key, text)
        }
        when (key) {
            "albumPages", "memberPages", "verifyBatches", "verifyItems", "planHits", "indexHits", "waitMs", "pageMs", "slowestMs" ->
                event in setOf("backup.photo.page", "backup.photo.lookup") && text.matches(Regex("[0-9]{1,18}"))
            "photoStatus" -> event in setOf("backup.photo.status", "notification.submitted", "notification.blocked", "notification.removed") &&
                (text == "NONE" || com.hea.cli.mobile.task.PhotoBackupStatus.entries.any { it.name == text })
            "servers", "accounts", "count", "bytes", "totalBytes", "durationMs", "elapsedMs", "attempt", "offset", "page", "httpStatus", "completedBytes", "revision", "expectedRevision", "retries", "rawCount", "pairs", "eligible", "policyIndex", "sourceIndex", "policies", "queued", "skipped", "nextAttemptAt", "payloadBytes", "sizeBytes", "resumeBytes" -> text.matches(Regex("[0-9]{1,18}"))
            "method" -> text.matches(Regex("[A-Za-z][A-Za-z0-9]{0,40}(\\.[A-Za-z][A-Za-z0-9]{0,60}){1,5}"))
            "requestId", "operationId", "scanId" -> text.matches(Regex("[A-Za-z0-9_-]{1,80}"))
            "indicator" -> indicatorEvent && text in setOf("checking", "unconfirmed", "direct", "relay", "offline")
            "connectionPath" -> indicatorEvent && text in setOf("UNKNOWN", "DIRECT", "RELAY")
            "networkTransport" -> indicatorEvent && text in setOf("UNKNOWN", "NONE", "WIFI", "CELLULAR", "ETHERNET", "OTHER")
            "tailcatPath" -> text in setOf("UNKNOWN", "DIRECT_IPV4", "DIRECT_IPV6", "RELAY")
            "ipv4Available", "ipv6Available" -> text in setOf("true", "false")
            "variant" -> text in setOf("THUMBNAIL","PREVIEW","ORIGINAL")
            "target" -> text in setOf("nas","cloud")
            "source" -> text in setOf("cloud", "local")
            "targetHash" -> text.matches(Regex("[a-f0-9]{16}"))
            "channel", "resultChannel", "previousChannel" -> text in setOf("main","test","stable")
            "miniAppId" -> text in com.hea.cli.mobile.miniapp.MINI_APP_IDS
            "version" -> text.matches(Regex("[0-9]{1,9}\\.[0-9]{1,3}\\.[0-9]{1,3}"))
            "candidate" -> text in setOf("true","false")
            "resultReason" -> text in setOf("media_origin_rejected", "network_timeout", "name_resolution_failed", "connection_failed", "unexpected_eof", "media_io_failed", "ready","paused","noCompatibleRelease","upToDate","noMatchingModule","serverUpgradeRequired","moduleUnavailable", "receiving", "completed", "preparationFailed", "finalizing", "unavailable")
            "code" -> text.matches(Regex("-?[0-9]{1,8}|[A-Z][A-Z0-9_]{0,80}|[a-z][a-z0-9_]{0,80}"))
            "images", "videos", "imagesGrant", "videosGrant" -> text in setOf("FULL", "SELECTED", "DENIED")
            "taskId" -> text.matches(Regex("[A-Za-z0-9_-]{1,80}"))
            "type" -> text.matches(Regex("[A-Za-z][A-Za-z0-9_$]{0,100}"))
            "state", "previousState", "targetState" -> text in setOf("NONE", "VERIFIED", "CACHED", "AUTHENTICATION_REQUIRED", "PASSWORD_CHANGE_REQUIRED", "IDENTITY_REJECTED") || text in com.hea.cli.mobile.task.TaskState.entries.map { it.name }
            "phase" -> text == "NONE" || text in com.hea.cli.mobile.task.TaskPhase.entries.map { it.name }
            "trigger" -> text in com.hea.cli.mobile.backup.BackupTrigger.entries.map { it.name }
            "payload" -> text in setOf("UPLOAD", "DOWNLOAD", "BACKUP", "ALBUM_METADATA_BACKUP", "REMOTE_DOWNLOAD")
            "action" -> text in setOf("pause", "resume", "retry", "cancel")
            "decision" -> text in setOf("COMPLETE", "COMMIT", "RESTART", "RESUME", "KEEP", "REPLACE", "APPEND_OR_REPLACE", "UPDATE", "UIDT", "WORK_MANAGER")
            "access" -> text in setOf("FULL", "SELECTED", "DENIED", "LEGACY")
            "networkRequirement" -> text in setOf("ANY", "WIFI_ONLY", "UNMETERED")
            "trafficClass" -> text in setOf("INTERACTIVE", "BACKGROUND", "BACKUP")
            "transport" -> text in setOf("NONE", "WIFI", "CELLULAR", "ETHERNET", "OTHER")
            "bridgeStage" -> text in setOf("connect", "transfer")
            "endpointTransport" -> text in setOf("HTTP", "TAILCAT")
            "entryKind" -> text in setOf("LAN", "NAT", "PUBLIC", "CUSTOM", "PENDING", "DIRECT", "RELAY", "LOCAL_NETWORK", "PUBLIC_NETWORK")
            "stage" -> text in setOf("recover", "drain", "scan", "plan", "upload", "refresh", "catalog", "resources", "host", "open", "save", "restore", "idle", "checking", "current", "available", "downloading", "ready", "permission", "failed", "start", "policies", "location", "conditions", "verify", "verify_repair", "mapping", "enqueue", "publication", "association", "query", "finalize", "prepare", "verify_prefix", "send", "environment", "claim", "execute", "commit_result", "local_commit", "destination", "receive", "queue_policy", "schedule", "control", "task_control", "hold", "session", "scan_admission", "source", "metadata", "staging", "media_read", "motion_resolve")
            "accepted", "saved", "internet", "lan", "metered", "retrying", "legacy", "enabled", "allowed", "selected", "granted", "channelEnabled", "published", "resumable", "userInitiated", "working", "attention" -> text in setOf("true", "false")
            "asset" -> text == "external" || text == "undeclared" || com.hea.cli.mobile.miniapp.safeMiniPath(text)
            "line" -> text.matches(Regex("[0-9]{1,9}"))
            "androidApi" -> text.matches(Regex("[0-9]{1,3}"))
            "reason" -> text in setOf("ENTITLEMENT_REQUIRED", "ENTITLEMENT_VERIFICATION_REQUIRED", "network_failed", "content_invalidated", "unauthenticated", "http_404", "http_500", "http_503", "other")
            else -> false
        }
    }
    result["fields"] = JsonObject(values)
    JsonObject(result)
}.getOrNull()

private fun feedbackFailureCode(error: Exception): String = when ((error as? ClientException)?.code) {
    "invalid_address" -> "invalid_address"
    "feedback_material_missing" -> "feedback_material_missing"
    "feedback_cloud_rejected" -> "feedback_cloud_rejected"
    "consent_required" -> "consent_required"
    else -> "feedback_cloud_failed"
}
