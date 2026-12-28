package com.hea.cli.mobile.backup

import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.client.entitlementCode
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.serialization.json.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Final root relative to the signed-in user's directory. Preserve case; never append a device name. */
data class BackupRoot(val value: String) {
    init {
        require(value.split('/').all {
            it.isNotBlank() && it !in setOf(".", "..") && '\\' !in it && it.none { c -> c.code < 32 || c.code in 127..159 }
        })
    }
}

const val DEFAULT_BACKUP_TAG = "default"
const val PHOTO_BACKUP_TYPE = "photoLibrary"
const val MAX_BACKUP_TAG_LENGTH = 40

/** Stable identity, never a network endpoint or a display translation. */
data class BackupProfile(val deviceModel: String, val tag: String = DEFAULT_BACKUP_TAG, val backupType: String = PHOTO_BACKUP_TYPE) {
    init { require(deviceModel.isNotBlank() && deviceModel.encodeToByteArray().size <= 512 && deviceModel.none { it.code < 32 || it.code in 127..159 } && tag == normalizeBackupTag(tag) && backupType == PHOTO_BACKUP_TYPE) }
    val storageKey: String get() = if (tag == DEFAULT_BACKUP_TAG) deviceModel else JsonArray(listOf(deviceModel, tag, backupType).map(::JsonPrimitive)).toString()
    val policyId: String get() = if (tag == DEFAULT_BACKUP_TAG) "phone-photos" else "phone-photos:" + storageKey
}
fun normalizeBackupTag(value: String): String = value.trim().ifEmpty { DEFAULT_BACKUP_TAG }.also {
    require(it.length <= MAX_BACKUP_TAG_LENGTH && it !in setOf(".", "..") && it.none { c -> c in "/\\" || c.code < 32 || c.code in 127..159 }) { "invalid_backup_tag" }
}

/** Preserve unknown backup types/fields while merging only the selected photo root. */
data class BackupRootDocument(val json: JsonObject = buildJsonObject {}) {
    init {
        json.forEach { (_, value) ->
            if (value is JsonPrimitive) { require(value.isString); BackupRoot(value.content) }
            else value.jsonObject.forEach { (_, types) ->
                types.jsonObject[PHOTO_BACKUP_TYPE]?.jsonObject?.let { photo ->
                    val root = requireNotNull(photo["root"]) { "backup_root_missing" }
                    require(root.jsonPrimitive.isString); BackupRoot(root.jsonPrimitive.content)
                }
            }
        }
    }
    fun tags(model: String): Map<String, BackupRoot> {
        val device = json[model] ?: return emptyMap()
        // Preserve installed pre-tag clients' confirmed default path on first tagged save.
        if (device is JsonPrimitive) return mapOf(DEFAULT_BACKUP_TAG to BackupRoot(device.content))
        return device.jsonObject.mapNotNull { (tag, types) ->
            types.jsonObject[PHOTO_BACKUP_TYPE]?.jsonObject?.get("root")?.jsonPrimitive?.content?.let { tag to BackupRoot(it) }
        }.toMap()
    }
    fun root(profile: BackupProfile) = tags(profile.deviceModel)[profile.tag]
    fun withRoot(profile: BackupProfile, root: BackupRoot): BackupRootDocument {
        val original = json[profile.deviceModel]
        val device = if (original is JsonPrimitive) buildJsonObject {
            put(DEFAULT_BACKUP_TAG, buildJsonObject { put(PHOTO_BACKUP_TYPE, buildJsonObject { put("root", original) }) })
        } else original?.jsonObject ?: buildJsonObject {}
        val types = device[profile.tag]?.jsonObject ?: buildJsonObject {}
        val fields = types[profile.backupType]?.jsonObject ?: buildJsonObject {}
        val photo = JsonObject(fields + ("root" to JsonPrimitive(root.value)))
        val updatedTypes = JsonObject(types + (profile.backupType to photo))
        val updatedDevice = JsonObject(device + (profile.tag to updatedTypes))
        return BackupRootDocument(JsonObject(json + (profile.deviceModel to updatedDevice)))
    }
}
enum class BackupRootOrigin { LOCAL, REMOTE, CREATED }
data class BackupRootInitialization(val root: BackupRoot?, val suggestedRoot: BackupRoot, val origin: BackupRootOrigin,
    val profile: BackupProfile, val tags: Map<String, BackupRoot> = emptyMap(), val selectionRequired: Boolean = false)

interface BackupRootStore {
    val scope: AccountScope
    suspend fun load(profile: BackupProfile): Outcome<BackupRoot?>
    suspend fun save(profile: BackupProfile, root: BackupRoot): Outcome<Unit>
    suspend fun selectedTag(deviceName: String): Outcome<String?>
    suspend fun selectTag(deviceName: String, tag: String): Outcome<Unit>
}
interface BackupRootRemote {
    val scope: AccountScope
    suspend fun read(): Outcome<BackupRootDocument?>
    /** Non-replayable write; read back even after a lost response. */
    suspend fun write(roots: BackupRootDocument, replaceExisting: Boolean): Outcome<Unit>
}
interface BackupRoots {
    val scope: AccountScope
    val suggestedRoot: BackupRoot
    suspend fun profile(): Outcome<BackupProfile>
    suspend fun load(): Outcome<BackupRoot?>
    suspend fun initialize(): Outcome<BackupRootInitialization>
    suspend fun select(tag: String): Outcome<BackupRootInitialization>
    suspend fun available(): Outcome<Map<String, BackupRoot>>
    suspend fun refresh(profile: BackupProfile? = null): Outcome<BackupRoot?>
    suspend fun confirm(root: BackupRoot): Outcome<BackupRoot>
}

class DefaultBackupRoots(
    override val scope: AccountScope,
    private val deviceName: String,
    private val local: BackupRootStore,
    private val remote: BackupRootRemote?,
    private val logger: Logger,
) : BackupRoots {
    private val mutex = Mutex()
    override val suggestedRoot = BackupRoot("MobileBackup/$deviceName")
    init { require(deviceName.isNotBlank() && '/' !in deviceName && local.scope == scope && (remote == null || remote.scope == scope)) }
    override suspend fun profile(): Outcome<BackupProfile> = when(val tag = local.selectedTag(deviceName)) {
        is Outcome.Failure -> tag
        is Outcome.Success -> Outcome.Success(BackupProfile(deviceName, tag.value ?: DEFAULT_BACKUP_TAG))
    }
    private fun suggestion(key: BackupProfile) = if(key.tag == DEFAULT_BACKUP_TAG) suggestedRoot else
        BackupRoot("MobileBackup/${deviceName}_${key.tag.replace(Regex("[<>:\"|?* ]"), "_")}")
    override suspend fun load(): Outcome<BackupRoot?> = mutex.withLock {
        when(val key = profile()) { is Outcome.Failure -> key; is Outcome.Success -> local.load(key.value) }
    }
    override suspend fun initialize(): Outcome<BackupRootInitialization> = mutex.withLock {
        when(val key = profile()) { is Outcome.Failure -> key; is Outcome.Success -> initializeKey(key.value) }
    }
    override suspend fun select(tag: String): Outcome<BackupRootInitialization> = mutex.withLock {
        val key = BackupProfile(deviceName, normalizeBackupTag(tag))
        when(val result = initializeKey(key)) {
            is Outcome.Failure -> result
            is Outcome.Success -> when(val saved = local.selectTag(deviceName, key.tag)) {
                is Outcome.Failure -> saved
                is Outcome.Success -> Outcome.Success(result.value.copy(selectionRequired = false))
            }
        }
    }
    override suspend fun available(): Outcome<Map<String, BackupRoot>> = mutex.withLock {
        when(val read = remote?.read() ?: Outcome.Failure(ProtocolFailure.Unavailable)) {
            is Outcome.Failure -> read
            is Outcome.Success -> Outcome.Success(read.value?.tags(deviceName).orEmpty())
        }
    }
    private suspend fun initializeKey(key: BackupProfile): Outcome<BackupRootInitialization> {
        when(val cached = local.load(key)) {
            is Outcome.Failure -> return cached
            is Outcome.Success -> if(cached.value != null) return Outcome.Success(BackupRootInitialization(cached.value, suggestion(key), BackupRootOrigin.LOCAL, key))
        }
        val source = remote ?: return Outcome.Failure(ProtocolFailure.Unavailable)
        val roots = when(val read = source.read()) { is Outcome.Failure -> return read; is Outcome.Success -> read.value }
        val observed = roots ?: run {
            val written = source.write(BackupRootDocument(), false)
            if (written is Outcome.Failure && written.reason.entitlementCode() != null) return written
            when(val read = source.read()) { is Outcome.Failure -> return read; is Outcome.Success -> read.value ?: return written as? Outcome.Failure ?: Outcome.Failure(ProtocolFailure.Unavailable) }
        }
        val selected = when(val read = local.selectedTag(deviceName)) { is Outcome.Failure -> return read; is Outcome.Success -> read.value }
        return when(val restored = restore(key, observed.root(key))) {
            is Outcome.Failure -> restored
            is Outcome.Success -> Outcome.Success(BackupRootInitialization(restored.value, suggestion(key),
                if(roots == null) BackupRootOrigin.CREATED else BackupRootOrigin.REMOTE, key, observed.tags(deviceName),
                selected == null && key.tag == DEFAULT_BACKUP_TAG && restored.value == null && observed.tags(deviceName).isNotEmpty()))
        }
    }
    // Reuse the complete, account-scoped configuration read by destination verification.
    // gallery.list lacks a tag, so a directory belonging to a different tag must be excluded.
    private var verifiedRoots: BackupRootDocument? = null
    internal suspend fun verifiedPhotoRoots(): Map<String, Set<String>> = mutex.withLock {
        val document = verifiedRoots ?: return@withLock emptyMap()
        val personal = com.hea.cli.mobile.client.SpacePaths.personalRoot(scope.userId)
        val roots = mutableMapOf<String, MutableSet<String>>()
        for (model in document.json.keys) for ((tag, root) in document.tags(model)) {
            roots.getOrPut("$personal/${root.value}") { mutableSetOf() }.add(tag)
        }
        roots
    }

    override suspend fun refresh(profile: BackupProfile?): Outcome<BackupRoot?> = mutex.withLock {
        val key = profile ?: when(val current = this.profile()) { is Outcome.Failure -> return@withLock current; is Outcome.Success -> current.value }
        require(key.deviceModel == deviceName)
        when(val read = remote?.read() ?: Outcome.Failure(ProtocolFailure.Unavailable)) {
            is Outcome.Failure -> read
            is Outcome.Success -> {
                verifiedRoots = read.value
                restore(key, read.value?.root(key))
            }
        }
    }
    override suspend fun confirm(root: BackupRoot): Outcome<BackupRoot> = mutex.withLock {
        val key = when(val current = profile()) { is Outcome.Failure -> return@withLock current; is Outcome.Success -> current.value }
        when(val cached = local.load(key)) {
            is Outcome.Failure -> return@withLock cached
            is Outcome.Success -> if(cached.value != null && cached.value != root) return@withLock Outcome.Failure(ProtocolFailure.Conflict)
        }
        val source = remote ?: return@withLock Outcome.Failure(ProtocolFailure.Unavailable)
        val roots = when(val read = source.read()) { is Outcome.Failure -> return@withLock read; is Outcome.Success -> read.value }
        val existing = roots?.root(key)
        if(existing != null && existing != root || roots?.tags(deviceName)?.any { (tag, value) -> tag != key.tag && value == root } == true)
            return@withLock Outcome.Failure(ProtocolFailure.Conflict)
        if(existing == null) {
            val merged = (roots ?: BackupRootDocument()).withRoot(key, root)
            val written = source.write(merged, roots != null)
            if (written is Outcome.Failure && written.reason.entitlementCode() != null) return@withLock written
            val observed = when(val read = source.read()) { is Outcome.Failure -> return@withLock read; is Outcome.Success -> read.value ?: return@withLock written as? Outcome.Failure ?: Outcome.Failure(ProtocolFailure.Unavailable) }
            // Also check unrelated nodes; an uncertain concurrent merge cannot claim success.
            if(merged.json.any { (name, value) -> observed.json[name] != value }) return@withLock Outcome.Failure(ProtocolFailure.Conflict)
        }
        when(val saved = local.save(key, root)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> { logger.info("backup.root_confirmed"); Outcome.Success(root) }
        }
    }
    private suspend fun restore(key: BackupProfile, root: BackupRoot?): Outcome<BackupRoot?> {
        when(val cached = local.load(key)) {
            is Outcome.Failure -> return cached
            is Outcome.Success -> if(cached.value != null && cached.value != root) return Outcome.Failure(ProtocolFailure.Conflict)
        }
        if(root != null) when(val saved = local.save(key, root)) { is Outcome.Failure -> return saved; is Outcome.Success -> Unit }
        return Outcome.Success(root)
    }
}
