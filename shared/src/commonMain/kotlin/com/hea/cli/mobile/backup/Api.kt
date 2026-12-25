package com.hea.cli.mobile.backup

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.task.TaskRequest
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.Page
import com.hea.cli.protocol.common.PageRequest

interface BackupPolicyStore {
    val scope: AccountScope
    suspend fun list(): Outcome<List<BackupPolicy>>
    suspend fun save(policy: BackupPolicy): Outcome<Unit>
    /** Removing a policy never deletes the user's remote files. */
    suspend fun remove(policyId: String): Outcome<Unit>
}

interface BackupCatalog {
    val scope: AccountScope
    suspend fun find(policyId: String, source: LocalContentRef): Outcome<BackupMapping?>
    suspend fun findBatch(policyId:String,sources:List<LocalContentRef>):Outcome<Map<LocalContentRef,BackupMapping>> {
        val found=mutableMapOf<LocalContentRef,BackupMapping>()
        for(source in sources) when(val result=find(policyId,source)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value?.let {found[source]=it}
        }
        return Outcome.Success(found)
    }
    /** Record only after verified upload completion; reject mismatched scope. */
    suspend fun save(mapping: BackupMapping): Outcome<Unit>
    suspend fun list(policyId: String, page: PageRequest): Outcome<Page<BackupMapping>>
    suspend fun baseline(key: String): Outcome<Boolean>
    suspend fun completeBaseline(key: String): Outcome<Unit>
}

/** Platform scan only. Account-specific backup decisions belong to BackupPlanner. */
data class BackupScanPage(val items: List<BackupItem>, val nextPage: PageRequest?)

interface BackupSourceReader {
    /** Partial grants can expand without a stable OS generation; do not certify a full baseline. */
    fun hasCompleteVisibility(): Boolean = true
    suspend fun scan(source: BackupSource, page: PageRequest): Outcome<BackupScanPage>
}

/** Before content preparation/hashing. Candidate-only embedded checks may classify a logical pair first. */
interface BackupRemoteProbe {
    val scope: AccountScope
    suspend fun probe(policy: BackupPolicy, item: BackupItem): Outcome<RemoteBackupProbe>
    suspend fun probeBatch(policy: BackupPolicy, items: List<BackupItem>): Outcome<List<RemoteBackupProbe>> {
        val results = mutableListOf<RemoteBackupProbe>()
        for (item in items) when (val result = probe(policy, item)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> results += result.value
        }
        return Outcome.Success(results)
    }
}

data class BackupPlan(
    val tasks: List<TaskRequest>,
    val skipped: Int,
    val blocked: Set<BackupBlockReason>,
    val probed: Int = 0,
    val verifiedExisting: List<Pair<BackupItem, RemoteBackupProbe>> = emptyList(),
)

interface BackupPlanner {
    val scope: AccountScope
    /** Compares a bounded scan batch with remote probe results; does not start uploads.
     * Photo discovery uses AppendOnlyBackup; this planner is for explicit remote verification.
     */
    suspend fun plan(
        policy: BackupPolicy,
        items: List<BackupItem>,
        remote: BackupRemoteProbe,
    ): Outcome<BackupPlan>
}

interface AlbumBackupRemote {
    val scope: AccountScope
    suspend fun find(policy: BackupPolicy, item: AlbumBackupItem): Outcome<RemoteAlbumState?>
    /** Adapters translate these operations to the existing filecenter AlbumProtocol. */
    suspend fun apply(operation: AlbumSyncOperation): Outcome<Unit>
}

interface AlbumBackupPlanner {
    val scope: AccountScope
    suspend fun plan(
        policy: BackupPolicy,
        items: List<AlbumBackupItem>,
        remote: AlbumBackupRemote,
    ): Outcome<AlbumBackupPlan>
}
