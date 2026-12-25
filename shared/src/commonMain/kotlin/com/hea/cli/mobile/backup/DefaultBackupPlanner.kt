package com.hea.cli.mobile.backup

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*

class DefaultBackupPlanner(override val scope: AccountScope, private val logger: Logger? = null) : BackupPlanner {
    override suspend fun plan(policy: BackupPolicy, items: List<BackupItem>, remote: BackupRemoteProbe): Outcome<BackupPlan> {
        // Per-item success logging is intentionally aggregated by the scan coordinator.
        if (policy.scope != scope || remote.scope != scope) return Outcome.Failure(ProtocolFailure.InvalidInput)
        if (!policy.enabled) return Outcome.Success(BackupPlan(emptyList(), 0, setOf(BackupBlockReason.DISABLED)))
        val tasks = mutableListOf<TaskRequest>()
        val verifiedExisting = mutableListOf<Pair<BackupItem, RemoteBackupProbe>>()
        var skipped = 0; var probed = 0
        val results = when (val result = remote.probeBatch(policy, items)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value
        }
        if (results.size != items.size) return Outcome.Failure(ProtocolFailure.InvalidResponse("backup_batch_size"))
        for ((item, result) in items.zip(results)) {
            val destination = policy.destinationFor(item)
            // The server is authoritative. The Flutter upload executor skips an
            // existing complete target with the same size; the local catalog
            // is updated after success, but it must not weaken this preflight.
            probed++
            val sameSizeExistingFile = result.matches(item)
            if (sameSizeExistingFile) {
                skipped++
                verifiedExisting += item to result
                continue
            }
            tasks += TaskRequest(scope, TaskPayload.Backup(policy.kind, policy.id, item.source, item.revision, destination, item.fileName,
                remoteFileId = result.remoteFileId, remoteRevision = result.remoteRevision,
                resumableOffset = if (result.complete) 0 else result.resumableOffset, sourceTime = item.sourceTime,
                sourceFileTimes = item.sourceFileTimes, motionPhoto = item.motionPhoto, profile = policy.profile),
                // Length-prefixed values prevent collisions when IDs include separators.
                listOf(scope.server.deviceId, scope.userId, policy.id, item.source.id, item.revision, destination.value).joinToString("") { "${it.length}:$it" },
                constraints = policy.conditions.toTaskConstraints(), limits = policy.transferLimits)
        }
        return Outcome.Success(BackupPlan(tasks, skipped, emptySet(), probed, verifiedExisting))
    }
}

class DefaultAlbumBackupPlanner(override val scope: AccountScope) : AlbumBackupPlanner {
    override suspend fun plan(policy: BackupPolicy, items: List<AlbumBackupItem>, remote: AlbumBackupRemote): Outcome<AlbumBackupPlan> {
        if (policy.scope != scope || remote.scope != scope) return Outcome.Failure(ProtocolFailure.InvalidInput)
        if (!policy.enabled) return Outcome.Success(AlbumBackupPlan(emptyList(), items.size))
        val operations = mutableListOf<AlbumSyncOperation>(); var skipped = 0
        for (item in items) {
            val existing = when (val result = remote.find(policy, item)) { is Outcome.Failure -> return result; is Outcome.Success -> result.value }
            if (existing == null) { operations += AlbumSyncOperation.Create(item); continue }
            val before = operations.size
            if (existing.name != item.name || existing.description != item.description || existing.type != item.type || existing.coverMediaId != item.coverMediaId) operations += AlbumSyncOperation.Update(existing.remoteAlbumId, item)
            val added = item.mediaIds.toSet() - existing.mediaIds
            if (added.isNotEmpty()) operations += AlbumSyncOperation.AddMedia(existing.remoteAlbumId, added.toList())
            // Backup is additive. Deleting a local photo must never remove a NAS photo implicitly.
            if (before == operations.size) skipped++
        }
        return Outcome.Success(AlbumBackupPlan(operations, skipped))
    }
}
