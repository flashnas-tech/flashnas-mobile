package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.miniapp.RemovalSyncLink
import com.hea.cli.mobile.task.TaskRef
import com.hea.cli.mobile.task.TaskState

/** Keep source IDs, file names and destination handles inside the account runtime. */
internal enum class LocalOriginalKind { UPLOAD, SYNC, OFFLINE }
internal data class LocalOriginal(
    val id: String, val kind: LocalOriginalKind, val size: Long, val modified: Long,
    val displayName: String, val verifiedCopy: String? = null,
)

internal enum class RemovalTaskKind { UPLOAD, BACKUP, ALBUM }
internal data class RemovalTask(
    val ref: TaskRef, val revision: Long, val state: TaskState, val kind: RemovalTaskKind,
    val sources: List<String>, val reconstructible: Boolean = true,
)

internal data class LocalRemovalReview(
    val tasks: Set<RemovalTask> = emptySet(),
    val originals: Set<LocalOriginal> = emptySet(),
    val issue: LocalRemovalIssue? = null,
    // In-memory fingerprint only. A changed set of shared sync members invalidates consent.
    val syncBindings: String? = null,
    val syncLinks: Set<RemovalSyncLink> = emptySet(),
) {
    fun counts(scope: AccountScope): RemovalCounts {
        val remaining = originals.filter { it.verifiedCopy == null }
        return RemovalCounts(scope,
            tasks.count { it.kind == RemovalTaskKind.UPLOAD },
            tasks.count { it.kind == RemovalTaskKind.BACKUP },
            tasks.count { it.kind == RemovalTaskKind.ALBUM },
            remaining.count { it.kind == LocalOriginalKind.UPLOAD },
            remaining.count { it.kind == LocalOriginalKind.SYNC },
            remaining.count { it.kind == LocalOriginalKind.OFFLINE },
            originals.size - remaining.size,
            issue ?: LocalRemovalIssue.SOURCE_UNAVAILABLE.takeIf { tasks.any { !it.reconstructible } })
    }
}

/** Only per-account totals are exposed to the device/identity dialog. */
data class RemovalCounts internal constructor(
    val scope: AccountScope,
    val uploads: Int, val backups: Int, val albums: Int,
    val staged: Int, val sync: Int, val offline: Int, val saved: Int,
    val issue: LocalRemovalIssue?,
) {
    val remainingFiles get() = staged + sync + offline
    val pendingTasks get() = uploads + backups + albums
}

internal fun LocalRemovalReview.blocker(stopPending: Boolean): LocalRemovalIssue? = when {
    issue != null -> issue
    originals.any { it.verifiedCopy == null } -> LocalRemovalIssue.UNCOMMITTED_FILES
    tasks.any { !it.reconstructible } -> LocalRemovalIssue.SOURCE_UNAVAILABLE
    tasks.isNotEmpty() && !stopPending -> LocalRemovalIssue.UNCOMMITTED_FILES
    else -> null
}

// Feedback carries only fixed reason codes and aggregate counts.
internal fun RemovalCounts.diagnostics() = mapOf(
    "uploads" to uploads, "backups" to backups, "album_rescan" to albums,
    "staged_files" to staged, "sync_files" to sync, "offline_files" to offline, "saved_files" to saved,
).filterValues { it > 0 }

internal fun LocalRemovalPlan.reviewCode(): String = when {
    counts.any { it.issue == LocalRemovalIssue.READ_FAILED } -> "read_failed"
    counts.any { it.issue == LocalRemovalIssue.SHARED_OWNER } -> "shared_owner"
    counts.any { it.issue == LocalRemovalIssue.SOURCE_UNAVAILABLE } -> "source_unavailable"
    counts.any { it.remainingFiles > 0 } -> "save_required"
    needsTaskConsent -> "task_consent"
    else -> "ready"
}
