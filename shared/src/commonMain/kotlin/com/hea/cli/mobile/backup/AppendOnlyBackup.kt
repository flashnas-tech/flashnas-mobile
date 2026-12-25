package com.hea.cli.mobile.backup

import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*

/** Length framing preserves target/source identity without treating revision as a new photo. */
fun backupIdentity(vararg values: String): String = values.joinToString("") { "${it.length}:$it" }
fun BackupPolicy.ledgerId(): String = backupIdentity(id, destination.value)
fun TaskPayload.Backup.ledgerId(): String = backupRoot?.let { backupIdentity(policyId, it.value) } ?: policyId
fun BackupPolicy.baselineKey(source: BackupSource): String = backupIdentity(ledgerId(), source.toString())

/** No network calls, file reads, or deletion propagation. The durable task owns all IO. */
class AppendOnlyBackup(private val catalog: BackupCatalog, private val tasks: TaskCenter) {
    suspend fun register(policy: BackupPolicy, items: List<BackupItem>, recovering: Boolean): Outcome<BackupRunSummary> {
        if (policy.scope != catalog.scope || tasks.scope != policy.scope) return Outcome.Failure(ProtocolFailure.InvalidInput)
        var queued = 0L; var skipped = 0L
        val mappings = when(val result=catalog.findBatch(policy.ledgerId(),items.map {it.source})) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value
        }
        for (item in items) {
            val saved = mappings[item.source]
            if (saved?.remoteFileId != null) { skipped++; continue }
            val key = backupIdentity(policy.scope.server.deviceId, policy.scope.userId, policy.ledgerId(), item.source.id)
            // Recovery mode is frozen on first discovery. Both modes must deduplicate the same source.
            val request = TaskRequest(policy.scope, TaskPayload.Backup(policy.kind, policy.id, item.source,
                item.revision, policy.destinationFor(item), item.fileName, sourceTime=item.sourceTime,
                sourceFileTimes=item.sourceFileTimes, motionPhoto=item.motionPhoto, profile=policy.profile, backupRoot=policy.destination),
                "append:" + key, constraints=policy.conditions.toTaskConstraints(), limits=policy.transferLimits)
            val record = when (val result = tasks.enqueue(request.copy(payload=(request.payload as TaskPayload.Backup).copy(recoverExisting=recovering)))) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value
            }
            if (record.state in TASK_QUEUE_STATES || record.state == TaskState.RUNNING) queued++ else skipped++
        }
        return Outcome.Success(BackupRunSummary(1, queued, skipped))
    }
}
