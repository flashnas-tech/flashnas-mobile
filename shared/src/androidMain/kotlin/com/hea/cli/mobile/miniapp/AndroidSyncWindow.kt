package com.hea.cli.mobile.miniapp

import com.hea.cli.common.logging.Logger
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/**
 * The caller holds AndroidSyncWindows.window and owns cleanup. A folder error is a
 * progress sample, not a request to stop the account's process. Syncthing retries
 * failed pulls and scans in that same process. Never reapply trust from this loop.
 */
internal suspend fun SyncCoordinator.runAndroidSyncWindow(
    scheduled: Boolean,
    isCurrent: () -> Boolean,
    foreground: () -> Boolean = { false },
    publish: suspend (SyncWindowSummary) -> Unit = {},
): String {
    currentCoroutineContext().ensureActive()
    if (!isCurrent()) return "session_changed"
    resume()
    var remaining = 20
    while (isCurrent()) {
        currentCoroutineContext().ensureActive()
        val sample = try {
            windowSummary()
        } catch (error: IOException) {
            if (scheduled) throw error // Preserve WorkManager retry on a failed window.
            SyncWindowSummary(buildJsonObject { put("state", "waiting") })
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return "session_changed"
        publish(sample)
        val state = (sample.status["state"] as? JsonPrimitive)?.contentOrNull
        when (state) {
            "disabled", "paused", "engineUnavailable" -> return state
            "upToDate" -> if (scheduled) return state
        }
        delay(if (scheduled || foreground() || state == "syncing") 3_000 else 15_000)
        if (scheduled && --remaining == 0) return "window_limit"
    }
    return "session_changed"
}

/** Confined to the coordinator lock. Only log changes, never paths, IDs or engine text. */
internal class AndroidSyncFolderHealth(private val log: Logger) {
    private val problems = mutableMapOf<String, String>()

    fun observe(id: String, folder: JsonObject) {
        val state = (folder["state"] as? JsonPrimitive)?.contentOrNull
        val errors = (folder["errors"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val reason = when {
            state == "error" -> "folder_error"
            errors != null && errors > 0 -> "item_errors"
            state == "idle" && errors == 0L -> {
                if (problems.remove(id) != null) log.info("sync.folder_health", mapOf("reason" to "clear"))
                return
            }
            else -> return
        }
        if (problems.put(id, reason) != reason) log.warn("sync.folder_health", mapOf("reason" to reason))
    }

    fun forget(id: String) { problems.remove(id) }
    fun clear() = problems.clear()
}
