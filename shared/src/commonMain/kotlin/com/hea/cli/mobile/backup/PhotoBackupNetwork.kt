package com.hea.cli.mobile.backup

import com.hea.cli.mobile.task.NetworkRequirement
import com.hea.cli.mobile.task.TaskRecord
import com.hea.cli.mobile.task.isPhotoBackupTask

/** Only a saved, explicit opt-in authorizes cellular photo backup. */
internal fun savedPhotoNetwork(value: String?): NetworkRequirement =
    if (value == NetworkRequirement.ANY.name) NetworkRequirement.ANY else NetworkRequirement.WIFI_ONLY

/** The task snapshot remains intact for compatibility, including non-network constraints. */
internal fun TaskRecord.effectiveNetwork(photoNetwork: NetworkRequirement?): NetworkRequirement =
    if (isPhotoBackupTask()) photoNetwork ?: NetworkRequirement.WIFI_ONLY else request.constraints.network

internal fun networkBlockReason(
    requirement: NetworkRequirement,
    online: Boolean,
    wifiAvailable: Boolean,
    metered: Boolean,
    allowMetered: Boolean,
): String? = when {
    !online -> "network_unavailable"
    requirement == NetworkRequirement.WIFI_ONLY && !wifiAvailable -> "wifi_required"
    metered && (requirement == NetworkRequirement.UNMETERED || !allowMetered) -> "unmetered_required"
    else -> null
}
