package com.hea.cli.mobile.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** UI dispatcher confined. All foreground imports in one account share one finite status loop.
 * The NAS owns long-running scans. Leaving this account never cancels a server job.
 */
class GalleryImportMonitor(
    private val scope: CoroutineScope,
    private val api: ServerAccountApi,
    private val current: suspend () -> Boolean,
    private val onFinish: suspend (failed: Boolean) -> Unit,
) {
    private val jobs = linkedMapOf<String, Int>()
    private var observer: Job? = null

    fun track(id: String) {
        if (id.isBlank()) return
        jobs.getOrPut(id) { 0 }
        if (observer?.isActive == true) return
        observer = scope.launch {
            var interval = 500L
            while (jobs.isNotEmpty()) {
                delay(interval)
                if (!current()) { jobs.clear(); break }
                var completed = false
                var failed = false
                for (key in jobs.keys.toList()) {
                    val state = try { api.galleryJobState(key) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { "unavailable" }
                    if (!current()) { jobs.clear(); return@launch }
                    when (state) {
                        "pending", "running" -> { jobs[key] = 0; continue }
                        "completed", "failed", "cancelled", "interrupted" -> Unit
                        else -> {
                            // Losing the status response cannot establish a successful import.
                            val misses = (jobs[key] ?: 0) + 1
                            if (misses < 3) { jobs[key] = misses; continue }
                        }
                    }
                    jobs.remove(key)
                    completed = true
                    failed = failed || state != "completed"
                }
                if (completed) onFinish(failed)
                interval = (interval * 2).coerceAtMost(10_000L)
            }
        }
    }
    fun close() { observer?.cancel(); observer = null; jobs.clear() }
}
