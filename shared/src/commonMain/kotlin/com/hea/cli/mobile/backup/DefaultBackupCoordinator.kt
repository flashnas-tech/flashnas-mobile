package com.hea.cli.mobile.backup

import com.hea.cli.common.logging.Logger
import com.hea.cli.common.logging.BusinessDiagnostics
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val BACKUP_SCAN_PAGE_SIZE = 100

/** Discovers photos from the local ledger in bounded batches and queues durable upload tasks.
 * The executor records a BackupMapping only after verified server completion.
 */
data class BackupRunSummary(val policies: Int, val queued: Long, val skipped: Long)
class DefaultBackupCoordinator(
    private val scope: AccountScope,
    private val policies: BackupPolicyStore,
    private val source: BackupSourceReader,
    private val planner: BackupPlanner,
    private val tasks: TaskCenter,
    private val catalog: BackupCatalog,
    private val logger: Logger,
    private val checkOpen: () -> Unit,
    private val allowed: suspend (BackupPolicy) -> Boolean,
    private val verifyLocation: suspend (BackupPolicy) -> Outcome<Unit>,
    private val now: () -> Long,
) {
    private val lock = Mutex()
    suspend fun run(trigger: BackupTrigger, remote: BackupRemoteProbe, parentOperationId: String? = null): Outcome<BackupRunSummary> = lock.withLock {
        val trace = BusinessDiagnostics(logger, "backup.scan", mapOf("trigger" to trigger.name) + (parentOperationId?.let { mapOf("operationId" to it) } ?: emptyMap()), "scanId")
        try { trace.result(plan(trigger, remote, trace)) }
        catch (error: Exception) { trace.exception(error); throw error }
    }
    private suspend fun plan(trigger: BackupTrigger, remote: BackupRemoteProbe, trace: BusinessDiagnostics): Outcome<BackupRunSummary> {
        checkOpen()
        if (remote.scope != scope) return Outcome.Failure(ProtocolFailure.InvalidInput)
        trace.stage("policies")
        val all = when (val loaded = policies.list()) { is Outcome.Failure -> return loaded; is Outcome.Success -> loaded.value }
        var queued = 0L; var skipped = 0L; var count = 0
        trace.event("policies_loaded", mapOf("count" to all.size.toString(), "eligible" to all.count { it.enabled && trigger in it.conditions.triggers }.toString()))
        for ((policyIndex, savedPolicy) in all.filter { it.enabled && trigger in it.conditions.triggers }.withIndex()) {
            trace.event("policy_selected", mapOf("policyIndex" to policyIndex.toString(), "count" to savedPolicy.sources.size.toString()))
            val policy = savedPolicy.copy(conditions = savedPolicy.conditions.forTrigger(trigger))
            currentCoroutineContext().ensureActive(); checkOpen()
            if (policy.kind == BackupKind.PHOTO_BACKUP) {
                val append = AppendOnlyBackup(catalog, tasks)
                for (input in policy.sources) {
                    val key = policy.baselineKey(input)
                    val recovering = when (val result = catalog.baseline(key)) {
                        is Outcome.Failure -> return result
                        is Outcome.Success -> !result.value || !source.hasCompleteVisibility()
                    }
                    val completeVisibilityAtStart = source.hasCompleteVisibility()
                    var page = PageRequest(1, BACKUP_SCAN_PAGE_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive(); checkOpen()
                        val batch = when (val result = source.scan(input, page)) {
                            is Outcome.Failure -> return result
                            is Outcome.Success -> result.value
                        }
                        val registered = when (val result = append.register(policy, batch.items, recovering)) {
                            is Outcome.Failure -> return result
                            is Outcome.Success -> result.value
                        }
                        queued += registered.queued; skipped += registered.skipped
                        trace.event("page_registered", mapOf("page" to page.page.toString(), "count" to batch.items.size.toString(), "queued" to registered.queued.toString(), "skipped" to registered.skipped.toString()))
                        val next = batch.nextPage ?: break
                        if (next.page <= page.page || next.perPage != BACKUP_SCAN_PAGE_SIZE) return Outcome.Failure(ProtocolFailure.InvalidResponse("invalid_backup_cursor"))
                        page = next
                    }
                    if (completeVisibilityAtStart && source.hasCompleteVisibility()) when (val result = catalog.completeBaseline(key)) { is Outcome.Failure -> return result; is Outcome.Success -> Unit }
                }
                count++; continue
            }
            trace.stage("location")
            when (val verified = verifyLocation(policy)) {
                is Outcome.Failure -> return verified
                is Outcome.Success -> Unit
            }
            trace.stage("conditions")
            if (!allowed(policy)) return Outcome.Failure(ProtocolFailure.Unavailable)
            count++
            for ((sourceIndex, input) in policy.sources.withIndex()) {
                trace.event("source_selected", mapOf("sourceIndex" to sourceIndex.toString(), "policyIndex" to policyIndex.toString()))
                if (input is BackupSource.AlbumMetadata) {
                    // Membership resolution and remote metadata application occur in the account
                    // executor, after binary uploads; source IDs never masquerade as remote IDs.
                    val request = TaskRequest(scope, TaskPayload.AlbumMetadataBackup(policy.id, input.albumId, "rescan"),
                        "album:${policy.id.length}:${policy.id}:${input.albumId.length}:${input.albumId}",
                        constraints = policy.conditions.toTaskConstraints(), limits = policy.transferLimits)
                    trace.stage("enqueue")
                    val job = when (val result = tasks.enqueue(request)) { is Outcome.Failure -> return result; is Outcome.Success -> result.value }
                    if (job.state == TaskState.SUCCEEDED || job.state == TaskState.FAILED) {
                        if (job.state == TaskState.FAILED) when (val result = tasks.retry(job.ref)) { is Outcome.Failure -> return result; is Outcome.Success -> Unit }
                        // SUCCEEDED tasks cannot be reused; periodic scan gets a distinct epoch key.
                        if (job.state == TaskState.SUCCEEDED) {
                            when (val result = tasks.enqueue(request.copy(idempotencyKey = request.idempotencyKey + ":" + now()))) {
                                is Outcome.Failure -> return result
                                is Outcome.Success -> trace.event("task_registered", mapOf("taskId" to result.value.ref.id, "state" to result.value.state.name))
                            }
                        }
                    }
                    trace.event("task_registered", mapOf("taskId" to job.ref.id, "state" to job.state.name))
                    queued++; continue
                }
                var page = 1
                while (true) {
                    currentCoroutineContext().ensureActive(); checkOpen()
                    trace.stage("conditions")
                    if (!allowed(policy)) return Outcome.Failure(ProtocolFailure.Unavailable)
                    trace.stage("scan", mapOf("page" to page.toString()))
                    val scanned = when (val result = source.scan(input, PageRequest(page, BACKUP_SCAN_PAGE_SIZE))) { is Outcome.Failure -> return result; is Outcome.Success -> result.value }
                    val items = scanned.items
                    trace.event("page_read", mapOf("page" to page.toString(), "count" to items.size.toString()))
                    currentCoroutineContext().ensureActive(); checkOpen()
                    trace.stage("conditions")
                    if (!allowed(policy)) return Outcome.Failure(ProtocolFailure.Unavailable)
                    trace.stage("verify", mapOf("page" to page.toString()))
                    val plan = when (val planned = planner.plan(policy, items, remote)) { is Outcome.Failure -> return planned; is Outcome.Success -> planned.value }
                    trace.event("page_verified", mapOf("page" to page.toString(), "queued" to plan.tasks.size.toString(), "skipped" to plan.skipped.toString()))
                    trace.stage("mapping")
                    for ((item, probe) in plan.verifiedExisting) {
                        val id = probe.remoteFileId ?: continue
                        val previous = when (val loaded = catalog.find(policy.id, item.source)) {
                            is Outcome.Failure -> return loaded
                            is Outcome.Success -> loaded.value
                        }
                        if (previous?.remoteFileId == id && previous.sourceRevision == item.revision) continue
                        val path = previous?.takeIf { it.remoteFileId == id }?.remotePath
                            ?: com.hea.cli.protocol.common.RemotePath(policy.destinationFor(item).value.trimEnd('/') + "/" + item.fileName)
                        when (val saved = catalog.save(BackupMapping(scope, policy.id, item.source, item.revision,
                            id, path, now(), publishedSizeBytes = probe.remoteSizeBytes))) {
                            is Outcome.Failure -> return saved
                            is Outcome.Success -> Unit
                        }
                    }
                    skipped += plan.skipped
                    for (request in plan.tasks) {
                        currentCoroutineContext().ensureActive(); checkOpen()
                        trace.stage("conditions", emit = false)
                        if (!allowed(policy)) return Outcome.Failure(ProtocolFailure.Unavailable)
                        trace.stage("enqueue", emit = false)
                        val record = when (val result = tasks.enqueue(request)) { is Outcome.Failure -> return result; is Outcome.Success -> result.value }
                        trace.event("task_registered", mapOf("taskId" to record.ref.id, "state" to record.state.name))
                        // A prior successful upload may have been removed remotely. Do not let
                        // local deduplication prevent the remote probe's repair decision.
                        if (record.state == TaskState.SUCCEEDED) {
                            // The bounded batch was probed before enqueue. A concurrent transfer
                            // can publish and save its mapping during that interval. Recheck the
                            // source before creating a repair; terminal state alone is stale evidence.
                            val payload = request.payload as TaskPayload.Backup
                            val item = items.first { it.source == payload.source && it.revision == payload.sourceRevision }
                            trace.stage("verify_repair")
                            val currentPlan = when (val checked = planner.plan(policy, listOf(item), remote)) {
                                is Outcome.Failure -> return checked
                                is Outcome.Success -> checked.value
                            }
                            if (currentPlan.tasks.isEmpty() && currentPlan.skipped == 1) {
                                skipped++
                                continue
                            }
                            trace.stage("enqueue", emit = false)
                            when (val result = tasks.enqueue(request.copy(idempotencyKey = request.idempotencyKey + ":repair:" + now()))) {
                                is Outcome.Failure -> return result
                                is Outcome.Success -> trace.event("task_registered", mapOf("taskId" to result.value.ref.id, "state" to result.value.state.name))
                            }
                        } else if (record.state == TaskState.CANCELLED || record.state == TaskState.PAUSED) {
                            continue
                        } else if (record.state == TaskState.FAILED) {
                            when (val result = tasks.retry(record.ref)) { is Outcome.Failure -> return result; is Outcome.Success -> Unit }
                        } else if (trigger == BackupTrigger.MANUAL && record.state in setOf(TaskState.WAITING_NETWORK, TaskState.RETRY_SCHEDULED)) {
                            // An explicit start must not remain behind an old OS retry window.
                            // The remote probe already verified this source still needs transfer.
                            // QUEUED has already been scheduled by enqueue; resuming it here
                            // duplicates OS scheduling and unnecessarily promotes it to UIDT.
                            when (val result = tasks.resume(record.ref)) {
                                is Outcome.Failure -> if (result.reason != ProtocolFailure.Conflict) return result
                                is Outcome.Success -> Unit
                            }
                        }
                        queued++
                    }
                    val next = scanned.nextPage ?: break
                    if (next.page <= page || next.perPage != BACKUP_SCAN_PAGE_SIZE) return Outcome.Failure(ProtocolFailure.InvalidResponse("invalid_backup_cursor"))
                    page = next.page
                }
            }
        }
        trace.event("planned", mapOf("trigger" to trigger.name, "policies" to count.toString(), "queued" to queued.toString(), "skipped" to skipped.toString()))
        return Outcome.Success(BackupRunSummary(count, queued, skipped))
    }
}
