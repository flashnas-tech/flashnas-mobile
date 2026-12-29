package com.hea.cli.mobile.task

/** Only the current account's photo queue belongs here. A claim or a saved offset is not a live send. */
enum class PhotoBackupStatus {
    TRANSFERRING, WAITING_WIFI, OFFLINE, WAITING_NETWORK, CONNECTION_FAILED,
    CHECKING, QUEUED, PAUSED, PERMISSION, LOGIN, FAILED, FINISHED
}

data class PhotoBackupActivity(val status: PhotoBackupStatus?, val scanning: Boolean)

internal data class PhotoQueueItem(val state: TaskState, val reason: String? = null)

internal fun photoBackupStatus(
    items: Collection<PhotoQueueItem>,
    scanning: Boolean,
    sending: Boolean,
    online: Boolean?,
    wifiOnly: Boolean,
    wifiAvailable: Boolean?,
): PhotoBackupStatus? {
    if (sending) return PhotoBackupStatus.TRANSFERRING
    val pending = items.filter { it.state in TASK_QUEUE_STATES || it.state == TaskState.RUNNING }
    if (pending.isNotEmpty()) {
        if (online == false) return PhotoBackupStatus.OFFLINE
        if (wifiOnly && wifiAvailable == false) return PhotoBackupStatus.WAITING_WIFI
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
