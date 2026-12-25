package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

data class SyncRemovalFolder(val path: String, val participants: Int)

enum class SyncRemovalPhase {
    ACCEPTED, STOPPING, DELETING, COMPLETED, STOP_FAILED, CHANGED, DELETE_FAILED, PARTIAL, UNKNOWN
}

data class SyncRemovalStatus(
    val phase: SyncRemovalPhase,
    val stopped: Int? = null,
    val removed: Int? = null,
) {
    val running get() = phase == SyncRemovalPhase.ACCEPTED ||
        phase == SyncRemovalPhase.STOPPING || phase == SyncRemovalPhase.DELETING
    val canQuery get() = running || phase == SyncRemovalPhase.UNKNOWN
}

/** One fixed selection, one consent, one NAS job. The client never stops folders itself. */
class SyncRemoval(
    private val selection: ClientFileSelectionSnapshot,
    private val permanent: Boolean,
    private val transport: ServerAccountTransport,
    private val isCurrent: () -> Boolean,
) {
    private val lock = Mutex()
    private var reviewed = false
    private var reviewId: String? = null
    private var totalFolders = 0
    private var submitted = false

    private suspend fun checkCurrent() {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) throw CancellationException("removal_source_changed")
    }

    private suspend fun call(method: String, params: JsonObject, replay: ReplaySafety): JsonObject {
        checkCurrent()
        return try { transport.call(method, params, replay) } finally { checkCurrent() }
    }

    /** Only a verified empty result or an old server's explicit method rejection permits ordinary removal. */
    suspend fun review(): List<SyncRemovalFolder> = lock.withLock {
        checkCurrent()
        if (reviewed || selection.owner.source.local || selection.count == 0) fail("invalid_params")
        reviewed = true
        val items = selection.items
        if (items.none { it.directory }) return@withLock emptyList()
        if (items.size > 1024) fail("invalid_params")
        val targets = items.map { ServerContract.target(it.path) }
        if (targets.any { "path" in it && it.text("path").isEmpty() }) fail("invalid_path")
        val response = try {
            call("storage.reviewRemove", fields("targets" to JsonArray(targets), "permanent" to permanent),
                ReplaySafety.READ_ONLY)
        } catch (error: ClientException) {
            if (error.code == "rpc_failed" && error.detail == "-32601") return@withLock emptyList()
            throw error
        }
        val rows = response.rows("syncFolders")
        if (rows.isEmpty()) {
            if ("reviewId" in response) fail("invalid_response")
            return@withLock emptyList()
        }
        val id = response.requiredString("reviewId")
        if (!REVIEW_ID.matches(id)) fail("invalid_response")
        val seen = mutableSetOf<String>()
        val folders = rows.map { row ->
            val location = row.obj("location")
            val relative = location.requiredString("path")
            val space = location.requiredString("spaceId")
            val path = ServerContract.path(location)
            if (!seen.add(path) || items.indices.none { index ->
                val target = targets[index]
                val selected = target.text("path")
                items[index].directory && space == target.text("spaceId") &&
                    ("itemId" in target || relative == selected || relative.startsWith("$selected/"))
            }) fail("invalid_response")
            SyncRemovalFolder(relative, row.count("participantCount"))
        }
        totalFolders = folders.size
        reviewId = id
        folders
    }

    suspend fun submit(): SyncRemovalStatus = lock.withLock {
        checkCurrent()
        val id = reviewId ?: fail("invalid_params")
        if (submitted) fail("invalid_params")
        submitted = true
        try {
            val accepted = call("storage.submitRemove", fields("reviewId" to id, "confirmParticipants" to true),
                ReplaySafety.NON_REPLAYABLE)
            if (accepted.requiredString("jobId") != id) fail("invalid_response")
            SyncRemovalStatus(SyncRemovalPhase.ACCEPTED)
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (error is ClientException) {
                if ((error.code == "conflict" && error.detail == "1005") || error.code == "not_found")
                    return@withLock SyncRemovalStatus(SyncRemovalPhase.CHANGED)
                if (FileBatchOperations.isDefiniteFailure(error.code) ||
                    error.code == "unauthenticated" || error.code == "online_required") throw error
            }
            // A lost or malformed acknowledgement is never a reason to replay or change methods.
            readJob(id)
        }
    }

    suspend fun query(): SyncRemovalStatus = lock.withLock {
        if (!submitted) fail("invalid_params")
        readJob(reviewId ?: fail("invalid_params"))
    }

    private suspend fun readJob(id: String): SyncRemovalStatus = try {
        val job = call("jobs.get", fields("jobId" to id), ReplaySafety.READ_ONLY)
        if (job.requiredString("jobId") != id || job.requiredString("kind") != "storage.removeAfterSync" ||
            job.requiredString("ownerId") != selection.owner.source.scope.userId) fail("invalid_response")
        val state = job.requiredString("state")
        if (job["result"] == null || job["result"] == JsonNull) {
            SyncRemovalStatus(if (state == "pending" || state == "running") SyncRemovalPhase.ACCEPTED else SyncRemovalPhase.UNKNOWN)
        } else decodeStatus(state, job.obj("result"))
    } catch (error: CancellationException) { throw error }
    catch (_: Exception) { SyncRemovalStatus(SyncRemovalPhase.UNKNOWN) }

    private fun decodeStatus(state: String, result: JsonObject): SyncRemovalStatus {
        val stopped = result.count("stoppedFolders")
        val removed = result.count("removedTargets")
        val targets = selection.count
        if (result.count("totalFolders") != totalFolders || result.count("totalTargets") != targets ||
            stopped > totalFolders || removed > targets || removed > 0 && stopped != totalFolders)
            fail("invalid_response")
        val phase = result.requiredString("phase")
        val status = when {
            state == "completed" && phase == "completed" && stopped == totalFolders && removed == targets ->
                SyncRemovalPhase.COMPLETED
            state == "running" && phase == "stopping" && removed == 0 -> SyncRemovalPhase.STOPPING
            state == "running" && phase == "deleting" && stopped == totalFolders -> SyncRemovalPhase.DELETING
            state == "failed" && phase == "stopFailed" && stopped < totalFolders && removed == 0 ->
                SyncRemovalPhase.STOP_FAILED
            state == "failed" && phase == "changed" && removed == 0 -> SyncRemovalPhase.CHANGED
            state == "failed" && phase == "deleteFailed" && stopped == totalFolders && removed < targets ->
                if (removed > 0) SyncRemovalPhase.PARTIAL else SyncRemovalPhase.DELETE_FAILED
            state == "failed" && phase == "needsReview" -> SyncRemovalPhase.UNKNOWN
            else -> return SyncRemovalStatus(SyncRemovalPhase.UNKNOWN)
        }
        return SyncRemovalStatus(status, stopped, removed)
    }

    private fun JsonObject.requiredString(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
            ?: fail("invalid_response")

    private fun JsonObject.count(key: String): Int = (this[key] as? JsonPrimitive)
        ?.takeUnless { it.isString }?.intOrNull?.takeIf { it >= 0 } ?: fail("invalid_response")

    private companion object {
        val REVIEW_ID = Regex("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}")
    }
}
