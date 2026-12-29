package com.hea.cli.mobile.backup

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import org.json.JSONArray
import org.json.JSONObject

/** Confirmed roots live in the account database; suggested defaults are never persisted here. */
class AndroidBackupRootStore(override val scope: AccountScope, private val database: AccountDatabase,
    private val checkOpen: () -> Unit) : BackupRootStore {
    override suspend fun selectedTag(deviceName: String): Outcome<String?> = androidIo {
        checkOpen(); database.records().get("backup_selection", deviceName)?.let { normalizeBackupTag(JSONObject(it.json).getString("tag")) }
    }
    override suspend fun selectTag(deviceName: String, tag: String): Outcome<Unit> = androidIo {
        checkOpen(); database.records().put(StoredRecord("backup_selection", deviceName,
            JSONObject().put("tag", normalizeBackupTag(tag)).toString(), System.currentTimeMillis()))
    }
    override suspend fun load(profile: BackupProfile): Outcome<BackupRoot?> = androidIo {
        checkOpen()
        database.records().get("backup_root", profile.storageKey)?.let {
            BackupRoot(JSONObject(it.json).getString("root"))
        }
    }
    override suspend fun save(profile: BackupProfile, root: BackupRoot): Outcome<Unit> = androidIo {
        checkOpen()
        database.records().put(StoredRecord("backup_root", profile.storageKey,
            JSONObject().put("root", root.value).toString(), System.currentTimeMillis()))
    }
}

class AndroidBackupPolicyStore(override val scope: AccountScope, private val database: AccountDatabase, private val checkOpen: () -> Unit) : BackupPolicyStore {
    internal val deviceName = android.os.Build.MODEL.replace(Regex("[<>:\"/\\\\|?* ]"), "_").trim().ifEmpty { "Unknown_Device" }
    val photoNetwork = AndroidPhotoBackupNetwork(scope, database, deviceName, checkOpen)

    override suspend fun list() = androidIo {
        checkOpen(); val dao = database.records(); val result = mutableListOf<BackupPolicy>(); var offset = 0L
        while (true) { val batch = dao.page("backup_policy", 100, offset); if (batch.isEmpty()) break; result += batch.map { decode(JSONObject(it.json)) }; offset += batch.size }
        val network = photoNetwork.current()
        result.map { if (it.kind == BackupKind.PHOTO_BACKUP) it.copy(conditions = it.conditions.copy(network = network)) else it }
    }
    override suspend fun save(policy: BackupPolicy) = androidIo {
        checkOpen(); require(policy.scope == scope && policy.id.isNotBlank())
        val current = if (policy.kind == BackupKind.PHOTO_BACKUP)
            policy.copy(conditions = policy.conditions.copy(network = photoNetwork.current())) else policy
        database.records().put(StoredRecord("backup_policy", policy.id, encode(current).toString(), System.currentTimeMillis()))
    }
    override suspend fun remove(policyId: String) = androidIo { checkOpen(); database.records().delete("backup_policy", policyId) }
    private fun encode(policy: BackupPolicy): JSONObject = with(policy) {
        JSONObject().put("profile", profile?.let { JSONObject().put("model", it.deviceModel).put("tag", it.tag) }).put("id", id).put("kind", kind.name).put("enabled", enabled).put("destination", destination.value)
            .put("sources", JSONArray(sources.map { when (it) {
                is BackupSource.Directory -> JSONObject().put("type", "directory").put("id", it.grantId)
                is BackupSource.MediaAlbum -> JSONObject().put("type", "media").put("id", it.albumId)
                is BackupSource.AlbumMetadata -> JSONObject().put("type", "album").put("id", it.albumId)
            } })).put("conditions", with(conditions) { JSONObject().put("network", network.name).put("charging", chargingOnly).put("battery", minimumBatteryPercent)
                .put("idle", onlyWhenIdle).put("triggers", JSONArray(triggers.map { it.name })) })
            .put("limits", with(transferLimits) { JSONObject().put("speed", maxBytesPerSecond).put("bytes", maxBytesPerJob).put("jobs", maxConcurrentJobs).put("metered", allowMeteredNetwork).put("class", trafficClass.name) })
    }
    private fun decode(json: JSONObject): BackupPolicy {
        val sources = json.getJSONArray("sources"); val conditions = json.getJSONObject("conditions"); val limits = json.getJSONObject("limits"); val triggers = conditions.getJSONArray("triggers")
        val kind = BackupKind.valueOf(json.getString("kind"))
        val network = if (kind == BackupKind.PHOTO_BACKUP) savedPhotoNetwork(conditions.optString("network"))
            else NetworkRequirement.valueOf(conditions.getString("network"))
        return BackupPolicy(scope, json.getString("id"), kind, json.getBoolean("enabled"), (0 until sources.length()).map { sources.getJSONObject(it).let { source ->
            when (source.getString("type")) { "directory" -> BackupSource.Directory(source.getString("id")); "media" -> BackupSource.MediaAlbum(source.getString("id")); "album" -> BackupSource.AlbumMetadata(source.getString("id")); else -> throw IllegalArgumentException("unknown backup source") }
        } }, RemotePath(json.getString("destination")), BackupConditions(network, conditions.getBoolean("charging"), conditions.longOrNull("battery")?.toInt(), conditions.getBoolean("idle"),
            (0 until triggers.length()).map { BackupTrigger.valueOf(triggers.getString(it)) }.toSet()),
            TransferLimits(limits.longOrNull("speed"), limits.longOrNull("bytes"), limits.getInt("jobs"), limits.getBoolean("metered"), TrafficClass.valueOf(limits.getString("class"))),
            profile = json.optJSONObject("profile")?.let { BackupProfile(it.getString("model"), it.getString("tag")) })
    }
}

class AndroidBackupCatalog(override val scope: AccountScope, private val database: AccountDatabase, private val checkOpen: () -> Unit) : BackupCatalog {
    override suspend fun baseline(key: String) = androidIo { checkOpen(); database.records().get("backup_baseline", storageKey(key)) != null }
    override suspend fun completeBaseline(key: String) = androidIo { checkOpen(); database.records().put(StoredRecord("backup_baseline", storageKey(key), "{}", System.currentTimeMillis())); Unit }
    private fun key(policy: String, source: ContentRef) = storageKey(policy + "\u0000" + source.id)
    override suspend fun find(policyId: String, source: ContentRef) = androidIo { checkOpen(); database.records().get("backup:$policyId", key(policyId, source))?.let { decode(policyId, JSONObject(it.json)) } }
    override suspend fun findBatch(policyId:String,sources:List<ContentRef>) = androidIo {
        checkOpen()
        sources.chunked(100).flatMap { batch -> database.records().getMany("backup:$policyId",batch.map {key(policyId,it)}) }
            .map {decode(policyId,JSONObject(it.json))}.associateBy {it.source}
    }
    override suspend fun save(mapping: BackupMapping) = androidIo {
        checkOpen(); require(mapping.scope == scope)
        database.records().put(StoredRecord("backup:${mapping.policyId}", key(mapping.policyId, mapping.source), JSONObject().put("source", mapping.source.id).put("revision", mapping.sourceRevision)
            .put("remoteId", mapping.remoteFileId).put("publishedSize", mapping.publishedSizeBytes).put("path", mapping.remotePath.value).put("at", mapping.verifiedAtEpochMillis).toString(), mapping.verifiedAtEpochMillis))
    }
    override suspend fun list(policyId: String, page: PageRequest) = androidIo {
        checkOpen(); require(page.perPage <= 1000)
        val kind = "backup:$policyId"
        Page(database.records().page(kind, page.perPage, (page.page.toLong() - 1) * page.perPage).map { decode(policyId, JSONObject(it.json)) }, page.page, page.perPage, database.records().count(kind))
    }
    private fun decode(policy: String, json: JSONObject) = BackupMapping(scope, policy, ContentRef(json.getString("source")), json.getString("revision"), json.stringOrNull("remoteId"), RemotePath(json.getString("path")), json.getLong("at"), publishedSizeBytes = json.longOrNull("publishedSize"))
}
