package com.hea.cli.mobile.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.app.AndroidAccountResources
import com.hea.cli.mobile.client.LocalOriginal
import com.hea.cli.mobile.client.LocalOriginalKind
import com.hea.cli.mobile.client.LocalRemovalFiles
import com.hea.cli.mobile.client.LocalRemovalIssue
import com.hea.cli.mobile.client.LocalRemovalReview
import com.hea.cli.mobile.miniapp.AndroidSyncLocations
import com.hea.cli.mobile.miniapp.removalSyncLink
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import com.hea.cli.mobile.task.TaskJson
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** No Room creation, migrations, remote probes or account activation during preflight. */
internal class AndroidLocalRemoval(private val context: Context, private val storage: AndroidPlatformStorage) {
    private val copies = RemovalCopies { uri ->
        checkNotNull(context.contentResolver.openInputStream(Uri.parse(uri)))
    }

    private fun bindings(scope: AccountScope) =
        AndroidSyncLocations(context, File(storage.accountRoot(scope).canonicalFile, "sync").path)

    private fun children(file: File): List<File> {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return emptyList()
        check(file.canonicalFile == file.absoluteFile)
        return requireNotNull(file.listFiles()).toList().onEach {
            check(it.isDirectory && !Files.isSymbolicLink(it.toPath()))
        }
    }

    private fun readableOriginal(raw: String): Boolean = try {
        val uri = Uri.parse(raw)
        // A temporary share from this app is not an independent original.
        uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
            !uri.authority.orEmpty().startsWith(context.packageName + ".") &&
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.createInputStream().use { it.read() != -1 || descriptor.length == 0L }
            } == true
    } catch (_: Exception) { false }

    suspend fun inspect(scope: AccountScope): LocalRemovalReview {
        val account = storage.accountRoot(scope)
        check(!Files.isSymbolicLink(account.toPath()))
        val root = account.canonicalFile
        val exists = !Files.notExists(root.toPath(), NOFOLLOW_LINKS)
        if (exists) {
            check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
            val identity = openAtomicReadOrNull(File(root, "identity.json"))?.bufferedReader()?.use { JSONObject(it.readText()) }
            if (identity == null) check(children(root).isEmpty()) else {
                check(identity.getString("deviceId") == scope.server.deviceId && identity.getString("userId") == scope.userId)
            }
        }
        val syncBindings = bindings(scope).releaseAccount(scope, commit = false)
        if (!exists) return LocalRemovalReview(syncBindings = syncBindings)
        val guard = LocalRemovalFiles(scope)
        val inspection = currentCoroutineContext()
        fun files(folder: File, kind: LocalOriginalKind) = localFilesUnder(root, folder, kind) { inspection.ensureActive() }
        val offline = files(File(root, "offline"), LocalOriginalKind.OFFLINE)
        val offlineNames = mutableMapOf<String, String>()
        val db = File(root, "database/client.db")
        if (!Files.notExists(db.toPath(), NOFOLLOW_LINKS)) {
            check(db.isFile && db.canonicalFile == db.absoluteFile)
            SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                database.rawQuery("SELECT id, state, revision, json FROM tasks", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        inspection.ensureActive()
                        val row = TaskJson.decode(cursor.getString(3), scope)
                        check(row.ref.id == cursor.getString(0) && row.state.name == cursor.getString(1) &&
                            row.revision == cursor.getLong(2))
                        guard.accept(row)
                    }
                }
                if (offline.isNotEmpty()) database.rawQuery("SELECT json FROM records WHERE kind='content'", null).use { rows ->
                    while (rows.moveToNext()) {
                        val record = JSONObject(rows.getString(0))
                        if (record.optBoolean("offline"))
                            offlineNames[record.getString("ref")] = record.getString("path").substringAfterLast('/')
                    }
                }
            }
        }
        val sync = File(root, "sync")
        val homes = listOf(sync) + children(File(sync, "folders")) + children(File(sync, "shared-folders"))
        val syncLinks = homes.mapNotNull { home ->
            val record = File(home, "state.json")
            check(record.canonicalFile == record && !Files.isSymbolicLink(File(home, "state.json.bak").toPath()))
            val state = openAtomicReadOrNull(record)?.bufferedReader()?.use {
                Json.parseToJsonElement(it.readText()).jsonObject
            } ?: return@mapNotNull null
            removalSyncLink(state, home.name.takeUnless { home == sync })
        }
        check(syncLinks.distinctBy { it.folder }.size == syncLinks.size)
        val prefix = "hea-private:" + storageKey(scope.server.deviceId + "\u0000" + scope.userId) + ":0:"
        val tasks = guard.pending
        val sources = tasks.flatMap { it.sources }.toSet()
        val originals = mutableSetOf<LocalOriginal>()
        suspend fun collect(file: File, kind: LocalOriginalKind) {
            val id = prefix + Uri.encode(file.relativeTo(root).path)
            if (kind == LocalOriginalKind.UPLOAD && id !in sources && !guard.needsCopy(id)) return
            val name = guard.stagedName(id) ?: offlineNames[id] ?: file.name
            val entry = LocalOriginal(id, kind, file.length(), file.lastModified(), name)
            originals += entry.copy(verifiedCopy = copies.verify(scope, entry, file))
        }
        for (file in offline) collect(file, LocalOriginalKind.OFFLINE)
        for (home in homes) for (file in files(File(home,"files"), LocalOriginalKind.SYNC))
            collect(file, LocalOriginalKind.SYNC)
        for (file in files(File(root, "work/upload"), LocalOriginalKind.UPLOAD))
            collect(file, LocalOriginalKind.UPLOAD)
        for (file in files(File(root, "work/media"), LocalOriginalKind.UPLOAD))
            if (file.extension == "m4a" || prefix + Uri.encode(file.relativeTo(root).path) in sources)
                collect(file, LocalOriginalKind.UPLOAD)
        val local = originals.mapTo(mutableSetOf()) { it.id }
        val problem = when {
            tasks.any { !it.reconstructible } || sources.any { it !in local && !readableOriginal(it) } ->
                LocalRemovalIssue.SOURCE_UNAVAILABLE
            else -> null
        }
        return LocalRemovalReview(tasks, originals, problem, syncBindings, syncLinks.toSet())
    }

    suspend fun save(owner: AndroidAccountResources, review: LocalRemovalReview) {
        val scope = owner.session.account.scope
        for (file in review.originals) {
            currentCoroutineContext().ensureActive()
            if (file.verifiedCopy != null) continue
            val ref = ContentRef(file.id)
            val source = checkNotNull(owner.content.privateFile(ref))
            check(source.isFile && source.length() == file.size && source.lastModified() == file.modified &&
                owner.content.reference(source) == ref)
            val name = file.displayName.takeIf { it.isNotBlank() && it != "." && it != ".." &&
                it.none { c -> c == '/' || c == '\\' || c.code < 32 } } ?: source.name
            val copy = owner.exports.download(ref, name, "application/octet-stream")
            check(copy is Outcome.Success)
            checkNotNull(copies.verify(scope, file, source, copy.value.id))
        }
    }

    fun release(scope: AccountScope, expected: String?) {
        bindings(scope).releaseAccount(scope, commit = true, expected)
        copies.clear(scope)
    }
}

/** Never traverse links, including removable-storage aliases. A partial cleanup keeps
 * the identity until the other files are gone, so the account can be retried. */
internal fun erasePrivateTree(root: File, keepIdentityUntilLast: Boolean = false) {
    if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) return
    if (Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) {
        val entries = requireNotNull(root.listFiles())
        for (entry in entries) {
            if (!keepIdentityUntilLast || entry.name != "identity.json") erasePrivateTree(entry)
        }
        if (keepIdentityUntilLast) Files.deleteIfExists(File(root, "identity.json").toPath())
    }
    Files.deleteIfExists(root.toPath())
}

internal fun eraseAccountTree(account: File, keepIdentityUntilLast: Boolean = false) {
    val accounts = requireNotNull(account.parentFile)
    require(accounts.name == "accounts")
    val server = requireNotNull(accounts.parentFile)
    // Android's base directory can be an alias. The scoped subdirectories must not be.
    for (parent in listOf(requireNotNull(server.parentFile), server, accounts)) {
        check(!Files.isSymbolicLink(parent.toPath()))
    }
    erasePrivateTree(account, keepIdentityUntilLast)
    pruneAccountContainers(account)
}

/** Only remove the empty account containers and hashed server folder. Another
 * account can exist under the same server, including one with an open handle. */
internal fun pruneAccountContainers(accountRoot: File) {
    val accounts = requireNotNull(accountRoot.parentFile)
    require(accounts.name == "accounts")
    val server = requireNotNull(accounts.parentFile)
    for (directory in listOf(accountRoot, accounts, server)) {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) continue
        try { Files.deleteIfExists(directory.toPath()) }
        catch (_: java.nio.file.DirectoryNotEmptyException) { break }
    }
}
