@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import androidx.sqlite.driver.NativeSQLiteDriver
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.StagedContentCodec
import com.hea.cli.mobile.app.IosPlatformStorage
import com.hea.cli.mobile.task.*
import com.hea.cli.mobile.miniapp.removalSyncLink
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.Foundation.*

internal fun AccountScope.appleKey() = sha256(AppleIO.json(listOf(server.deviceId, userId)).bytesArray())

/** An empty saved computer stays addressable after its last account is removed. No user data here. */
class IosSavedComputer internal constructor(
    val deviceId: String, val name: String, val numberedUsers: List<String>,
    val serviceName: String?, val deviceName: String?,
)

class IosSavedDirectory internal constructor(
    val computers: List<IosSavedComputer>, val accounts: List<ClientSession>,
)

internal class AppleSavedComputers(private val storage: IosPlatformStorage) {
    private val directory = "${storage.durable}/session-registry"
    private val file = "$directory/computers.plist"

    private fun read(): Map<String, String> {
        if (!present(file)) return emptyMap()
        return checkNotNull(AppleIO.readPlist(file)).entries.associate { (key, name) ->
            check(key is String && key.isNotBlank() && name is String && name.isNotBlank())
            key to name
        }
    }

    private fun write(rows: Map<String, String>) {
        if (rows.isEmpty()) return AppleIO.remove(file)
        AppleIO.mkdir(directory)
        check(NSURL.fileURLWithPath(directory).setResourceValue(true, NSURLIsExcludedFromBackupKey, null))
        val bytes = checkNotNull(com.hea.cli.mobile.app.binaryPropertyList(rows))
        check(bytes.writeToFile(file, NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null))
    }

    suspend fun all(accounts: List<StoredAccount>): List<ServerRecord> = withContext(Dispatchers.Default) {
        val names = read().toMutableMap()
        for (row in accounts) {
            val id = row.scope.server.deviceId
            names.getOrPut(id) { row.presentation.serverName?.takeIf { it.isNotBlank() } ?: id }
        }
        names.map { (id, name) -> ServerRecord(ServerIdentity(id), null, name) }
    }

    // Written only after confirmation. Even a partially failed cleanup has a visible retry target.
    suspend fun retain(server: ServerRecord) = withContext(Dispatchers.Default) {
        write(read() + (server.identity.deviceId to checkNotNull(server.displayName)))
    }

    suspend fun forget(server: ServerRecord) = withContext(Dispatchers.Default) {
        write(read() - server.identity.deviceId)
    }
}

/** An I/O failure or locked data is never equivalent to absence. */
private fun present(path: String): Boolean = memScoped {
    val error = alloc<ObjCObjectVar<NSError?>>()
    if (AppleIO.fm.attributesOfItemAtPath(path, error.ptr) != null) return@memScoped true
    val cause = checkNotNull(error.value)
    check(cause.domain == NSCocoaErrorDomain &&
        cause.code in setOf(NSFileNoSuchFileError.toLong(), NSFileReadNoSuchFileError.toLong()))
    false
}

private fun names(path: String): List<String> {
    if (!present(path)) return emptyList()
    check(AppleIO.fm.attributesOfItemAtPath(path, null)?.get(NSFileType) == NSFileTypeDirectory)
    return checkNotNull(AppleIO.fm.contentsOfDirectoryAtPath(path, null)).map { it as String }
}

private fun files(directory: String): List<String> {
    val result = mutableListOf<String>()
    for (name in names(directory)) {
        val path = "$directory/$name"
        when (AppleIO.fm.attributesOfItemAtPath(path, null)?.get(NSFileType)) {
            NSFileTypeDirectory -> result.addAll(files(path))
            NSFileTypeRegular -> result.add(path)
            else -> error("invalid_account_file")
        }
    }
    return result
}

internal class AppleLocalRemoval(private val storage: IosPlatformStorage) {
    private val offlineIndex get() = "${storage.durable}/last-verified-account.plist"

    private fun root(scope: AccountScope, base: String = storage.durable): String {
        val directory = "$base/accounts"
        val path = "$directory/${scope.appleKey()}"
        for (item in listOf(directory, path)) if (present(item))
            check(AppleIO.fm.attributesOfItemAtPath(item, null)?.get(NSFileType) == NSFileTypeDirectory)
        return path
    }

    private fun verify(scope: AccountScope, root: String) {
        if (!present(root)) return
        val manifest = "$root/scope.json"
        if (!present(manifest)) {
            check(names(root).isEmpty())
            return
        }
        check(AppleIO.regular(manifest))
        val expected = AppleIO.json(listOf(scope.server.deviceId, scope.userId)).bytesArray()
        check(checkNotNull(NSData.dataWithContentsOfFile(manifest)).bytesArray().contentEquals(expected))
    }

    private fun ownsOfflineIndex(device: ServerIdentity, userId: String?): Boolean {
        if (!present(offlineIndex)) return false
        check(AppleIO.regular(offlineIndex))
        val row = checkNotNull(AppleIO.readPlist(offlineIndex))
        check(row.text("deviceID").isNotBlank() && row.text("userID").isNotBlank())
        return row.text("deviceID") == device.deviceId && (userId == null || row.text("userID") == userId)
    }

    private fun grants(scope: AccountScope, root: String, commit: Boolean) {
        val sync = "$root/sync"
        if (present(sync)) check(AppleIO.fm.attributesOfItemAtPath(sync, null)?.get(NSFileType) == NSFileTypeDirectory)
        AppleSyncDirectoryGrants(storage.durable, scope.appleKey()).releaseOwner(names("$sync/folders"), commit)
    }

    private suspend fun records(scope: AccountScope, root: String, block: (TaskRecord) -> Unit) {
        val path = "$root/account.sqlite"
        if (!present(path)) {
            check(!present("$path-wal") && !present("$path-shm"))
            return
        }
        check(AppleIO.regular(path))
        for (suffix in listOf("-wal", "-shm", "-journal")) if (present(path + suffix)) check(AppleIO.regular(path + suffix))
        // No Room initialization, migration or activation of another account.
        NativeSQLiteDriver().open(path, flags = 1 /* SQLITE_OPEN_READONLY */).use { db ->
            db.prepare("SELECT id, state, revision, dedup, json FROM tasks").use { cursor ->
                while (cursor.step()) {
                    currentCoroutineContext().ensureActive()
                    val row = TaskRecordCodec.decode(cursor.getText(4), scope)
                    check(row.ref.id == cursor.getText(0) && row.state.name == cursor.getText(1) &&
                        row.revision == cursor.getLong(2) && row.request.idempotencyKey == cursor.getText(3))
                    block(row)
                }
            }
        }
    }

    suspend fun inspect(scope: AccountScope, copies: AppleRemovalCopies): LocalRemovalReview = withContext(Dispatchers.Default) {
        val root = root(scope)
        verify(scope, root)
        this@AppleLocalRemoval.root(scope, storage.cache)
        this@AppleLocalRemoval.root(scope, storage.temporary)
        ownsOfflineIndex(scope.server, scope.userId)
        grants(scope, root, false)
        val folders = "$root/sync/folders"
        val links = names(folders).mapNotNull { id ->
            val directory = "$folders/$id"
            check(AppleIO.fm.attributesOfItemAtPath(directory, null)?.get(NSFileType) == NSFileTypeDirectory)
            val path = "$directory/state.json"
            if (!present(path)) return@mapNotNull null
            check(AppleIO.regular(path))
            val data = checkNotNull(NSData.dataWithContentsOfFile(path))
            check(data.length <= 1_048_576uL)
            val state = Json.parseToJsonElement(data.bytesArray().decodeToString(throwOnInvalidSequence = true)).jsonObject
            removalSyncLink(state, id)
        }.toSet()
        val tasks = LocalRemovalFiles(scope)
        val photos = mutableMapOf<String, TaskPayload.Backup>()
        val downloads = mutableSetOf<String>()
        records(scope, root) { row ->
            tasks.accept(row)
            when (val payload = row.request.payload) {
                is TaskPayload.Backup -> photos[sha256((payload.source.id + payload.sourceRevision).encodeToByteArray())] = payload
                is TaskPayload.Download -> downloads += row.ref.id + "/" + AppleDownloadTasks.outputName(payload)
                else -> Unit
            }
        }
        val pending = tasks.pending
        val required = pending.flatMap { it.sources }.toMutableSet()
        val originals = mutableSetOf<LocalOriginal>()
        suspend fun protect(path: String, name: String, kind: LocalOriginalKind) {
            currentCoroutineContext().ensureActive()
            val entry = LocalOriginal(path.removePrefix("$root/"), kind, AppleIO.size(path),
                (checkNotNull(AppleIO.modified(path)) * 1_000_000).toLong(), name)
            originals += entry.copy(verifiedCopy = copies.verify(scope, entry, path))
        }
        for (file in files("$root/uploads")) {
            val key = file.substringBeforeLast('/').substringAfterLast('/')
            check(file == "$root/uploads/$key/source")
            if (required.remove(key) || tasks.needsCopy(key))
                protect(file, tasks.stagedName(key) ?: "Upload-$key", LocalOriginalKind.UPLOAD)
        }
        // A readable, unchanged PhotoKit asset survives local removal. Never request access here.
        val work = "$root/backup/work"
        val backup = "$root/backup"
        if (present(backup)) check(AppleIO.fm.attributesOfItemAtPath(backup, null)?.get(NSFileType) == NSFileTypeDirectory)
        val local = files(work).toSet()
        for ((key, payload) in photos) {
            val path = "$work/$key"
            if (path !in local && payload.source.id !in required) continue
            if (AppleBackupPhotos.hasOriginal(payload.source, payload.sourceRevision)) {
                required.remove(payload.source.id)
            } else if (path in local) {
                protect(path, payload.fileName, LocalOriginalKind.UPLOAD)
                required.remove(payload.source.id)
            }
        }
        for (file in local) {
            val key = file.substringAfterLast('/')
            if (key.matches(Regex("[0-9a-f]{64}")) && key !in photos)
                protect(file, "Backup-$key", LocalOriginalKind.UPLOAD)
        }
        val offline = "$root/offline"
        val blobs = files(offline)
        val cache = mutableSetOf<String>()
        val retained = mutableMapOf<String, String>()
        for (file in blobs) {
            val name = file.substringAfterLast('/')
            if (!name.startsWith("content-") || !name.endsWith(".plist")) continue
            val row = checkNotNull(AppleIO.readPlist(file))
            val id = row.text("id")
            check(StagedContentCodec.validId(id))
            if (row.containsKey("retained") && !row.bool("retained")) cache += id
            else retained[id] = row.text("path").substringAfterLast('/')
        }
        for (file in blobs) {
            val key = file.substringAfterLast('/')
            if (StagedContentCodec.validId(key) && (key !in cache || key in retained))
                protect(file, retained[key] ?: key, LocalOriginalKind.OFFLINE)
        }
        for (file in files("$root/downloads")) {
            val name = file.substringAfterLast('/')
            // Check the task's exact result name first. A user file may itself end in ".part".
            if (file.removePrefix("$root/downloads/") !in downloads &&
                (name.endsWith(".part") || name.endsWith(".photos.plist") || name.matches(Regex(".*[.]part-[A-Fa-f0-9-]{36}")))) continue
            protect(file, name, LocalOriginalKind.OFFLINE)
        }
        LocalRemovalReview(pending, originals, LocalRemovalIssue.SOURCE_UNAVAILABLE.takeIf { required.isNotEmpty() },
            syncLinks = links)
    }

    suspend fun save(scope: AccountScope, review: LocalRemovalReview, copies: AppleRemovalCopies, destination: NSURL) {
        val root = root(scope)
        verify(scope, root)
        copies.save(scope, review.originals, root, destination)
    }

    suspend fun erase(scope: AccountScope) = withContext(Dispatchers.Default) {
        val root = root(scope)
        AppleStagedContent.locks.withResource(root) {
            verify(scope, root)
            grants(scope, root, true)
            if (ownsOfflineIndex(scope.server, scope.userId)) AppleIO.remove(offlineIndex)
            storage.withCacheFiles { AppleIO.remove(this@AppleLocalRemoval.root(scope, storage.cache)) }
            AppleIO.remove(this@AppleLocalRemoval.root(scope, storage.temporary))
            for (name in names(root)) if (name != "scope.json") AppleIO.remove("$root/$name")
            AppleIO.remove("$root/scope.json")
            AppleIO.remove(root)
            check(!present(root))
        }
        Unit
    }

    suspend fun eraseDevice(device: ServerIdentity) = withContext(Dispatchers.Default) {
        if (ownsOfflineIndex(device, null)) AppleIO.remove(offlineIndex)
    }
}

/** Swift receives account labels and counts only. The reviewed identities and proof stay in KMP. */
class IosRemovalMember internal constructor(account: AccountRecord, plan: LocalRemovalPlan, val counts: RemovalCounts) {
    val userId = account.scope.userId
    val name = account.user.userName
    val number = plan.accountNumber(account)
    val problem = counts.issue?.name
    val disconnectsSync = plan.disconnectsSync(account.scope)
}

class IosRemovalReview internal constructor(
    internal val plan: LocalRemovalPlan, internal val copies: AppleRemovalCopies, internal val generation: Long,
) {
    val members = plan.accounts.zip(plan.counts).map { (row, counts) -> IosRemovalMember(row, plan, counts) }
    val canRemove = plan.canRemove
    val needsTaskConsent = plan.needsTaskConsent
    val canSave = plan.counts.any { it.remainingFiles > 0 }
    val wholeDevice = plan.wholeDevice
    val deviceId = plan.server.identity.deviceId
}

class IosRemovalOutcome internal constructor(result: LocalRemovalResult) {
    val removedUsers = result.removed.map { it.userId }
    val disconnectedUsers = result.disconnected.map { it.userId }
    val forgotten = result.forgotten != null
    val problem = result.problem?.name
}
