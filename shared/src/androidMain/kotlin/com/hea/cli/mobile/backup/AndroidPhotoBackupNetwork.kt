package com.hea.cli.mobile.backup

import androidx.room.withTransaction
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.storage.StoredRecord
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.mobile.task.BackupKind
import com.hea.cli.mobile.task.NetworkRequirement
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** Shared by UI, workers and reopened task leases through the account's own database. */
class AndroidPhotoBackupNetwork internal constructor(
    val scope: AccountScope,
    private val database: AccountDatabase,
    private val deviceName: String,
    private val checkOpen: () -> Unit,
) {
    private val records get() = database.records()
    private fun stored(value: NetworkRequirement) =
        StoredRecord(KIND, KEY, JSONObject().put("network", value.name).toString(), System.currentTimeMillis())

    private suspend fun saved() = records.get(KIND, KEY)?.let {
        savedPhotoNetwork(JSONObject(it.json).optString("network"))
    }

    // Capture the selected profile before a tag change. Never search other profiles for permission.
    internal suspend fun current(): NetworkRequirement {
        checkOpen()
        return saved() ?: database.withTransaction {
            saved() ?: run {
                val selected = records.get("backup_selection", deviceName)
                val tag = selected?.let { JSONObject(it.json).getString("tag") } ?: DEFAULT_BACKUP_TAG
                val id = BackupProfile(deviceName, tag).policyId
                val old = records.get("backup_policy", id)?.let { JSONObject(it.json) }
                val value = savedPhotoNetwork(old?.takeIf {
                    it.optString("id") == id && it.optString("kind") == BackupKind.PHOTO_BACKUP.name
                }?.optJSONObject("conditions")?.optString("network"))
                records.put(stored(value))
                value
            }
        }
    }

    suspend fun load(): Outcome<NetworkRequirement> = androidIo { current() }

    internal fun changes() = records.observeJson(KIND, KEY).distinctUntilChanged().map { Unit }

    internal suspend fun save(value: NetworkRequirement): Outcome<Unit> = androidIo {
        checkOpen()
        require(value == NetworkRequirement.WIFI_ONLY || value == NetworkRequirement.ANY)
        database.withTransaction {
            if (saved() != value) records.put(stored(value))
            database.tasks().recheckPhotoNetwork()
        }
        Unit
    }

    internal suspend fun recheck() = androidIo {
        checkOpen()
        database.tasks().recheckPhotoNetwork()
    }

    private companion object {
        const val KIND = "photo_backup_network"
        const val KEY = "current"
    }
}
