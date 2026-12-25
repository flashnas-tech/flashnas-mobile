package com.hea.cli.mobile.client

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** UI consumes outcomes; shared code owns sequencing, stop conditions and never replays writes. */
data class FileBatchItem(val path: String, val status: String, val code: String = "", val result: String = "")
data class FileBatchResult(val items: List<FileBatchItem>)

/** Local admission evidence only: the mutation callback has not been entered.
 * Never construct this from a server error code without that local proof.
 */
internal class FileBatchNotStarted(val code: String) : Exception(code)

object FileBatchOperations {
    // Only errors proving rejection are safe to continue past. IO/internal/malformed replies are not.
    fun isDefiniteFailure(code: String): Boolean = entitlementRefused(code) || code in setOf(
        "permission_denied", "not_found", "already_exists", "invalid_params", "invalid_path",
        "invalid_file_name", "invalid_destination", "unsupported", "directory_download_unsupported",
    )

    suspend fun execute(
        paths: List<String>,
        validSession: () -> Boolean,
        failureCode: (Exception) -> String = { (it as? ClientException)?.code ?: "operation_uncertain" },
        skipConflicts: Boolean = false,
        perform: suspend (String) -> String,
    ): FileBatchResult {
        val snapshot = paths.distinct()
        val outcomes = mutableListOf<FileBatchItem>()
        var stopped = false
        for (path in snapshot) {
            currentCoroutineContext().ensureActive()
            if (stopped || !validSession()) {
                stopped = true
                outcomes += FileBatchItem(path, "pending")
                continue
            }
            try {
                val result = perform(path)
                currentCoroutineContext().ensureActive()
                outcomes += FileBatchItem(path, "success", result = result)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                // Cancellation must propagate even when a callback threw one without cancelling its Job.
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (error is FileBatchNotStarted) {
                    outcomes += FileBatchItem(path, "pending", error.code)
                    stopped = true
                    continue
                }
                val code = failureCode(error)
                val definite = isDefiniteFailure(code)
                outcomes += FileBatchItem(path, when {
                    skipConflicts && code == "already_exists" -> "skipped"
                    definite -> "failed"
                    else -> "uncertain"
                }, code)
                stopped = !definite || entitlementRefused(code)
            }
        }
        return FileBatchResult(outcomes)
    }
}
