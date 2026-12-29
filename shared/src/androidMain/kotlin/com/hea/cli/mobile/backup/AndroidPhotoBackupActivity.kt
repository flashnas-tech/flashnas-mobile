package com.hea.cli.mobile.backup

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.task.*
import kotlinx.coroutines.flow.*

/** UI and the existing notification consume the same account snapshot, including other tags. */
internal fun observePhotoActivity(
    database: AccountDatabase,
    network: AndroidNetworkMonitor,
    preference: AndroidPhotoBackupNetwork,
    routes: AndroidTaskRoutes,
    planning: Flow<Map<String, AccountScope>>,
): Flow<PhotoBackupActivity> {
    val scope = preference.scope
    val links = channelFlow {
        network.observe { state ->
            send((state.internetAvailable || state.localNetworkAvailable) to network.hasWifi())
        }
    }.distinctUntilChanged()
    return combine(
        database.tasks().observePhotoQueue().distinctUntilChanged(),
        links,
        preference.changes().map { preference.current() }.distinctUntilChanged(),
        routes.photoWriters.map { writers -> writers.values.any { it.scope == scope } }.distinctUntilChanged(),
        planning.map { scope in it.values }.distinctUntilChanged()
    ) { rows, link, requirement, sending, scanning ->
        val items = rows.map { PhotoQueueItem(TaskState.valueOf(it.state), it.reason) }
        PhotoBackupActivity(photoBackupStatus(items, scanning, sending, link.first,
            requirement == NetworkRequirement.WIFI_ONLY, link.second), scanning)
    }.distinctUntilChanged()
}
