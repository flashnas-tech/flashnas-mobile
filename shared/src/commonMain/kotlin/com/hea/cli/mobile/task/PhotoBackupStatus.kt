package com.hea.cli.mobile.task

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Only the current account's photo queue belongs here. A claim or a saved offset is not a live send. */
enum class PhotoBackupStatus {
    TRANSFERRING, WAITING_WIFI, OFFLINE, WAITING_NETWORK, CONNECTION_FAILED,
    CHECKING, PREPARING, VERIFYING, QUEUED, PAUSED, PERMISSION, LOGIN, FAILED, FINISHED
}

data class PhotoBackupActivity(val status: PhotoBackupStatus?, val scanning: Boolean)

internal data class PhotoQueueItem(val state: TaskState, val reason: String? = null)

/** Live execution only. A saved checkpoint may describe an interrupted or paused attempt. */
internal class PhotoBackupWork {
    private val attempts = MutableStateFlow<Map<Any, Pair<TaskRef, TaskPhase>>>(emptyMap())

    fun observe(scope: AccountScope) = attempts.map { active ->
        val phases = active.values.filter { it.first.scope == scope }.map { it.second }
        phases.firstOrNull { it == TaskPhase.SYNCING } ?: phases.firstOrNull()
    }.distinctUntilChanged()

    suspend fun <T> track(ref: TaskRef, block: suspend ((TaskPhase) -> Unit) -> T): T {
        val token = Any()
        attempts.update { it + (token to (ref to TaskPhase.READING)) }
        return try {
            block { phase ->
                attempts.update { active ->
                    if (active[token]?.second == phase || token !in active) active
                    else active + (token to (ref to phase))
                }
            }
        } finally {
            attempts.update { it - token }
        }
    }

    fun clear(scope: AccountScope) = attempts.update { active -> active.filterValues { it.first.scope != scope } }
}

internal fun photoBackupStatus(
    items: Collection<PhotoQueueItem>,
    scanning: Boolean,
    sending: Boolean,
    online: Boolean?,
    wifiOnly: Boolean,
    wifiAvailable: Boolean?,
    activePhase: TaskPhase? = null,
): PhotoBackupStatus? {
    if (sending) return PhotoBackupStatus.TRANSFERRING
    val pending = items.filter { it.state in TASK_QUEUE_STATES || it.state == TaskState.RUNNING }
    if (pending.isNotEmpty() || activePhase != null) {
        if (online == false) return PhotoBackupStatus.OFFLINE
        if (wifiOnly && wifiAvailable == false) return PhotoBackupStatus.WAITING_WIFI
        // Only the HTTP body writer establishes a transfer. During recovery, a persisted
        // TRANSFERRING checkpoint can still precede a lookup that sends no bytes at all.
        if (activePhase != null) return when (activePhase) {
            TaskPhase.READING, TaskPhase.EXTRACTING -> PhotoBackupStatus.PREPARING
            TaskPhase.SYNCING, TaskPhase.TRANSFERRING -> PhotoBackupStatus.VERIFYING
        }
        // A saved condition can be obsolete after a network change or a switch. Do not
        // present charging, idle or an old Wi-Fi restriction as a current network outage.
        if (pending.all { it.state == TaskState.WAITING_NETWORK && it.reason == "wifi_required" } &&
            wifiOnly && wifiAvailable == null) return PhotoBackupStatus.WAITING_WIFI
        if (pending.all { it.state == TaskState.WAITING_NETWORK &&
                (it.reason == null || it.reason == "unmetered_required" ||
                    it.reason == "network_unavailable" && online == null) })
            return PhotoBackupStatus.WAITING_NETWORK
        if (pending.all { it.connectionFailed() })
            return PhotoBackupStatus.CONNECTION_FAILED
    }
    return when {
        items.any { it.state == TaskState.WAITING_AUTHENTICATION } -> PhotoBackupStatus.LOGIN
        items.any { it.state == TaskState.WAITING_PERMISSION } -> PhotoBackupStatus.PERMISSION
        pending.isNotEmpty() -> PhotoBackupStatus.QUEUED
        items.any { it.state == TaskState.PAUSED } -> PhotoBackupStatus.PAUSED
        scanning -> PhotoBackupStatus.CHECKING
        items.any { it.state == TaskState.FAILED && it.connectionFailed() } -> PhotoBackupStatus.CONNECTION_FAILED
        items.any { it.state == TaskState.FAILED } -> PhotoBackupStatus.FAILED
        items.isNotEmpty() && items.all { it.state == TaskState.SUCCEEDED } -> PhotoBackupStatus.FINISHED
        else -> null
    }
}

private fun PhotoQueueItem.connectionFailed() =
    reason == "core_transport_failed" || reason == "backup_connection_failed" || reason == "backup_root_unavailable"
