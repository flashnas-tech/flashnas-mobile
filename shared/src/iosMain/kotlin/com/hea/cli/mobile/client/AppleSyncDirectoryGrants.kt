@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.cinterop.*
import platform.Foundation.*
import com.hea.cli.mobile.miniapp.requireSyncDirectoryName
import platform.FileProvider.NSFileProviderErrorDomain
import platform.FileProvider.NSFileProviderErrorNoSuchItem

/** Native authorization only. Neither bookmarks nor arbitrary JS paths confer a grant. */
internal class AppleSyncDirectoryGrants(
    private val durable: String,
    private val owner: String,
    private val access: (NSURL) -> Boolean = { it.startAccessingSecurityScopedResource() },
    private val release: (NSURL) -> Unit = { it.stopAccessingSecurityScopedResource() },
    private val reportFailure: (String, String, Long) -> Unit = { _, _, _ -> },
) {
    private val directory = "$durable/sync-grants"
    private val registry = "$directory/locations.plist"
    private fun key(folder: String, account: String = owner): String {
        require(folder.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid_sync_folder" }
        return sha256(AppleIO.json(listOf(account, folder)).bytesArray())
    }

    internal class Lease internal constructor(
        val url: NSURL, val path: String, val identity: String, private val release: (NSURL) -> Unit,
    ) {
        private val lock = NSRecursiveLock()
        private var closed = false
        fun <T> withAccess(block: () -> T): T {
            lock.lock()
            try { check(!closed) { "sync_storage_permission_required" }; return block() } finally { lock.unlock() }
        }
        fun close() {
            lock.lock()
            try { if (!closed) { closed = true; release(url) } } finally { lock.unlock() }
        }
    }

    /** Called only with the actual URL returned by the native directory picker. */
    fun selected(url: NSURL): Lease {
        require(url.isFileURL()) { "sync_invalid_location" }
        check(access(url)) { reportFailure("acquire", "", 0); "sync_storage_permission_required" }
        try {
            val (path, id) = checkedRoot(url)
            return Lease(url, path, id, release)
        } catch (e: Throwable) { release(url); throw e }
    }

    private fun <T> locked(block: () -> T): T {
        registryLock.lock()
        try { return block() } finally { registryLock.unlock() }
    }

    private fun records(): Map<String, Map<*, *>> {
        checkPrivateLocation()
        if (!AppleIO.fm.fileExistsAtPath(registry)) return emptyMap()
        val data = NSData.dataWithContentsOfFile(registry) ?: error("sync_storage_unavailable")
        check(data.length <= 4_194_304uL) { "sync_location_registry_invalid" }
        val root = NSPropertyListSerialization.propertyListWithData(data, NSPropertyListImmutable, null, null) as? Map<*, *>
            ?: error("sync_location_registry_invalid")
        check(root.long("version") == 1L) { "sync_location_registry_invalid" }
        val values = root["bindings"] as? Map<*, *> ?: error("sync_location_registry_invalid")
        return values.entries.associate { (k, v) ->
            check(k is String && k.matches(Regex("[a-f0-9]{64}"))) { "sync_location_registry_invalid" }
            val row = v as? Map<*, *> ?: error("sync_location_registry_invalid")
            check(row["bookmark"] is NSData && row.text("path").startsWith('/') &&
                row.text("identity").isNotEmpty()) { "sync_location_registry_invalid" }
            k to row
        }
    }

    private fun write(rows: Map<String, Map<*, *>>) {
        checkPrivateLocation()
        AppleIO.mkdir(directory)
        check(NSURL.fileURLWithPath(directory).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) { "sync_storage_unavailable" }
        check(AppleIO.fm.setAttributes(mapOf(NSFileProtectionKey to NSFileProtectionCompleteUntilFirstUserAuthentication), directory, null)) { "sync_storage_unavailable" }
        val bytes = com.hea.cli.mobile.app.binaryPropertyList(mapOf("version" to 1, "bindings" to rows))
            ?: error("sync_storage_unavailable")
        check(bytes.writeToFile(registry, NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null)) { "sync_storage_unavailable" }
    }

    private fun checkPrivateLocation() {
        for (path in listOf(directory, registry)) {
            check(AppleIO.fm.attributesOfItemAtPath(path, null)?.get(NSFileType) != NSFileTypeSymbolicLink) { "sync_location_registry_invalid" }
        }
    }

    private fun bookmark(url: NSURL): NSData = url.bookmarkDataWithOptions(NSURLBookmarkCreationMinimalBookmark, null, null, null)
        ?: error("sync_storage_unavailable")

    private fun resolved(row: Map<*, *>): Pair<NSURL, Boolean>? = memScoped {
        val stale = alloc<BooleanVar>()
        stale.value = false
        val failure = alloc<ObjCObjectVar<NSError?>>()
        val url = NSURL.URLByResolvingBookmarkData(row["bookmark"] as NSData, 0u, null, stale.ptr, failure.ptr)
        if (url == null) {
            val cause = failure.value
            val missing = when (cause?.domain) {
                NSFileProviderErrorDomain -> cause?.code == NSFileProviderErrorNoSuchItem
                NSCocoaErrorDomain -> cause?.code == NSFileNoSuchFileError.toLong() ||
                    cause?.code == NSFileReadNoSuchFileError.toLong()
                else -> false
            }
            if (missing) {
                return@memScoped null
            }
            reportFailure("resolve", cause?.domain.orEmpty(), cause?.code ?: 0L)
            error("sync_storage_permission_required")
        }
        url to stale.value
    }

    private fun identity(url: NSURL): String {
        // NSURL caches resource identifiers; a replaced root must not reuse that cached proof.
        url.removeAllCachedResourceValues()
        val values = url.resourceValuesForKeys(listOf(NSURLIsDirectoryKey, NSURLIsSymbolicLinkKey, NSURLVolumeUUIDStringKey, NSURLFileResourceIdentifierKey), null)
            ?: error("sync_storage_unavailable")
        check(values[NSURLIsDirectoryKey] == true && values[NSURLIsSymbolicLinkKey] != true) { "sync_invalid_location" }
        val volume = values[NSURLVolumeUUIDStringKey] as? String ?: error("sync_storage_unavailable")
        val file = values[NSURLFileResourceIdentifierKey] ?: error("sync_storage_unavailable")
        val id = when (file) {
            is NSData -> sha256(file.bytesArray())
            is NSNumber -> file.stringValue
            is String -> file
            else -> error("sync_storage_unavailable")
        }
        check(volume.isNotEmpty() && id.isNotEmpty()) { "sync_storage_unavailable" }
        val path = url.path ?: error("sync_invalid_location")
        check(AppleIO.fm.isReadableFileAtPath(path) && AppleIO.fm.isWritableFileAtPath(path)) {
            reportFailure("readWrite", "", 0); "sync_storage_permission_required"
        }
        return sha256(AppleIO.json(listOf(volume, id)).bytesArray())
    }

    // Keep the original security-scoped URL. Foundation may spell its resolved
    // sandbox prefix /var even when the picker handed us /private/var.
    private fun checkedRoot(url: NSURL): Pair<String, String> {
        val raw = url.path ?: error("sync_invalid_location")
        val path = url.URLByResolvingSymlinksInPath?.path ?: error("sync_invalid_location")
        fun systemPath(value: String) = if (value.startsWith("/private/var/")) value.removePrefix("/private") else value
        check(raw.startsWith('/') && raw.split('/').none { it == "." || it == ".." } &&
            systemPath(raw) == systemPath(path)) { "sync_invalid_location" }
        val id = identity(url)
        if (raw != path) check(identity(NSURL.fileURLWithPath(path)) == id) { "sync_invalid_location" }
        return path to id
    }

    fun verifyRoot(lease: Lease, url: NSURL = lease.url) = lease.withAccess {
        check(checkedRoot(url) == (lease.path to lease.identity)) { "sync_root_changed" }
    }

    /** Create one unused child. The parent is never a binding or a proposed sync root. */
    fun createChild(parent: Lease, name: String, checkCurrent: () -> Unit): Pair<NSURL, String> = parent.withAccess {
        requireSyncDirectoryName(name)
        var result: Result<Pair<NSURL, String>>? = null
        NSFileCoordinator(null).coordinateWritingItemAtURL(parent.url, NSFileCoordinatorWritingForMerging, null) { url ->
            result = runCatching {
                val directory = url ?: error("sync_root_missing")
                verifyRoot(parent, directory)
                val path = "${parent.path}/$name"
                val manager = AppleIO.fm
                locked {
                    verifyNoOverlap(records(), "", path, parent.identity)
                    check(AppleSyncRoot.previousMarker(parent.path) == null) { "sync_foreign_root" }
                    checkCurrent()
                    verifyRoot(parent)
                    check(manager.attributesOfItemAtPath(path, null) == null) { "sync_file_exists" }
                    // No intermediate directories and no adoption of an existing item.
                    check(manager.createDirectoryAtPath(path, false, null, null)) {
                        if (manager.attributesOfItemAtPath(path, null) != null) "sync_file_exists" else "sync_storage_unavailable"
                    }
                    verifyRoot(parent)
                    val child = directory.URLByAppendingPathComponent(name, isDirectory = true) ?: error("sync_invalid_location")
                    val proof = checkedRoot(child)
                    check(proof.first == path) { "sync_root_changed" }
                    val target = resolved(mapOf("bookmark" to bookmark(child)))?.first ?: error("sync_storage_permission_required")
                    check(checkedRoot(target) == proof) { "sync_root_changed" }
                    target to proof.second
                }
            }
        }
        (result ?: error("sync_storage_permission_required")).getOrThrow()
    }

    private fun overlap(a: String, b: String): Boolean {
        val x = a.trimEnd('/'); val y = b.trimEnd('/')
        return x == y || x.startsWith("$y/") || y.startsWith("$x/")
    }

    private fun verifyNoOverlap(rows: Map<String, Map<*, *>>, key: String, path: String, id: String) {
        for ((other, row) in rows) {
            if (other == key) continue
            // Only the exact, jointly registered root may share a physical directory.
            val own = rows[key]
            if (own != null && own.text("group").isNotBlank() && own["group"] == row["group"] &&
                own["folder"] == row["folder"] && own["marker"] == row["marker"] &&
                own["certificate"] == row["certificate"] && row.text("identity") == id &&
                own.text("identity") == id && row.text("path") == path && own.text("path") == path) continue
            check(row.text("identity") != id && !overlap(row.text("path"), path)) { "sync_location_overlap" }
            // A bookmark follows a renamed directory; its old display path is not an ownership proof.
            // Resolve only the root metadata, never inspect another account's content.
            val (url, _) = resolved(row) ?: continue
            val lease = selected(url)
            try {
                // Validate this binding's identity only when restoring it. An unrelated
                // stale binding must not prevent another account from choosing a root.
                check(identity(url) != id) { "sync_location_overlap" }
                val current = url.URLByResolvingSymlinksInPath?.path ?: error("sync_root_missing")
                check(!overlap(current, path)) { "sync_location_overlap" }
            } finally { lease.close() }
        }
    }

    private fun Map<*, *>.updated(changes: Map<String, Any>) =
        entries.associate { (k, v) -> k as String to requireNotNull(v) } + changes

    data class Member(val owner: String, val folder: String, val group: String,
        val identity: String, val path: String, val marker: String, val certificate: String, val grant: String)

    private fun Map<*, *>.member(): Member? {
        if (this["group"] == null) return null
        val result = Member(text("owner"), text("folder"), text("group"), text("identity"),
            text("path"), text("marker"), text("certificate"), text("grant"))
        check((result.group.matches(Regex("[a-f0-9]{64}")) || result.group == "retained-" + result.certificate) &&
            listOf(result.owner, result.certificate, result.grant, result.identity)
            .all { it.matches(Regex("[0-9a-f]{64}")) } &&
            result.folder.matches(Regex("[A-Za-z0-9_-]{1,128}")) &&
            result.marker.matches(Regex("[a-fA-F0-9-]{36}"))) { "sync_location_registry_invalid" }
        return result
    }

    fun members() = locked {
        records().mapNotNull { (k, row) -> row.member()?.also {
            check(k == key(it.folder, it.owner)) { "sync_location_registry_invalid" }
        } }
    }
    fun member(folder: String) = locked { records()[key(folder)]?.member() }

    /** A picker result is a lease, never a JS path or a display name. */
    fun inspect(lease: Lease): Pair<String, Set<String>> = lease.withAccess { locked {
        verifyRoot(lease)
        val identity = lease.identity
        val path = lease.path
        val rows = records()
        val matching = rows.filterValues { it.text("identity") == identity }
        check(matching.values.all { it.text("path") == path }) { "sync_root_changed" }
        verifyNoOverlap(rows - matching.keys, "", path, identity)
        identity to matching.keys
    } }

    fun owns(folder: String, candidates: Set<String>) = key(folder) in candidates

    fun share(lease: Lease, expected: Member, targetGrant: String, authorized: Set<String>) = lease.withAccess { locked {
        val rows = records()
        verifyRoot(lease)
        val src = key(expected.folder, expected.owner)
        val dst = key(expected.folder)
        val original = rows[src] ?: error("sync_root_changed")
        check(src != dst && dst !in rows && src in authorized &&
            rows.filterValues { it.text("identity") == expected.identity }.keys == authorized &&
            lease.identity == expected.identity && original.text("identity") == expected.identity &&
            original.text("path") == lease.path && expected.path == lease.path) { "sync_root_changed" }
        check(original.member()?.let { it == expected } ?: (expected.group == expected.owner && authorized.size == 1)) {
            "sync_location_overlap"
        }
        verifyNoOverlap(rows - authorized, "", lease.path, expected.identity)
        AppleSyncRoot.verifyMarker(lease.path, expected.marker)
        val shared = mapOf("group" to expected.group, "folder" to expected.folder,
            "marker" to expected.marker, "certificate" to expected.certificate)
        val source = original.updated(shared + mapOf("owner" to expected.owner, "grant" to expected.grant))
        val target = shared + mapOf("owner" to owner, "grant" to targetGrant, "path" to lease.path,
            "identity" to expected.identity, "bookmark" to bookmark(lease.url))
        check(source.member() == expected && target.member() != null)
        write(rows + mapOf(src to source, dst to target))
    } }

    fun renew(member: Member, grant: String) = locked {
        val rows = records()
        val k = key(member.folder)
        val row = rows.getValue(k)
        check(member.owner == owner && row.member() == member) { "sync_root_changed" }
        AppleSyncRoot.verifyMarker(member.path, member.marker)
        write(rows + (k to row.updated(mapOf("grant" to grant))))
    }

    fun engineRoot(group: String): String {
        if (group.matches(Regex("retained-[a-f0-9]{64}"))) return "$directory/$group"
        check(group.matches(Regex("[a-f0-9]{64}"))) { "sync_state_invalid" }
        return "$durable/accounts/$group/sync"
    }

    // Called with the runtime drained. Only the engine identity and its one index
    // follow surviving members. Account grants, enrollment journals and files do not.
    private fun retainEngine(certificate: String, commit: Boolean): String {
        val retained = "retained-$certificate"
        val from = engineRoot(owner)
        val to = engineRoot(retained)
        val manager = AppleIO.fm
        fun isDirectory(path: String): Boolean {
            val attrs = manager.attributesOfItemAtPath(path, null) ?: return false
            check(attrs[NSFileType] == NSFileTypeDirectory) { "sync_storage_unavailable" }
            return true
        }
        isDirectory(to)
        val parts = listOf("config", "data")
        for (part in parts) {
            // A previous interrupted move can finish; never merge or overwrite.
            check(isDirectory("$from/$part") xor isDirectory("$to/$part")) { "sync_storage_unavailable" }
        }
        val config = if (isDirectory("$from/config")) "$from/config" else "$to/config"
        check(AppleIO.regular("$config/key.pem") && AppleIO.regular("$config/cert.pem") &&
            AppleIO.size("$config/cert.pem") in 1..65536L &&
            NSData.dataWithContentsOfFile("$config/cert.pem")?.bytesArray()?.let { sha256(it) } == certificate
        ) { "sync_identity_changed" }
        if (commit) {
            AppleIO.mkdir(to)
            for (part in parts) if (isDirectory("$from/$part")) AppleIO.move("$from/$part", "$to/$part")
        }
        return retained
    }

    fun releaseOwner(folders: List<String>, commit: Boolean) = locked {
        val rows = records()
        val keys = folders.map(::key).toSet()
        val remaining = rows.filterNot { (id, row) ->
            if (id in keys) check(row["owner"] == null || row["owner"] == owner)
            id in keys || row["owner"] == owner
        }
        val anchored = remaining.values.mapNotNull { it.member() }.filter { it.group == owner }
        val retained = if (anchored.isEmpty()) null else retainEngine(anchored.map { it.certificate }.distinct().single(), commit)
        if (commit && remaining.size != rows.size) {
            val next = remaining.mapValues { (_, row) ->
                if (retained != null && row["group"] == owner) row.updated(mapOf("group" to retained)) else row
            }
            val retired = rows.values.mapNotNull { it.member()?.group }.distinct()
                .filter { group -> group.startsWith("retained-") && next.values.none { it["group"] == group } }
            if (next.isEmpty()) AppleIO.remove(registry) else write(next)
            retired.forEach { AppleIO.remove(engineRoot(it)) }
        }
    }

    fun boundPath(folder: String): String? = locked { records()[key(folder)]?.text("path") }

    fun adoptedMarker(folder: String) = locked { records()[key(folder)]?.get("adoptMarker") as? String }

    fun bind(folder: String, lease: Lease, acceptExisting: Boolean, previousMarker: String? = null) = lease.withAccess { locked {
        verifyRoot(lease)
        val id = lease.identity
        val path = lease.path
        val k = key(folder); val rows = records()
        rows[k]?.let { old ->
            check(old["group"] == null) { "sync_confirmation_required" }
            check(old.text("identity") == id) { "sync_location_already_bound" }
        }
        verifyNoOverlap(rows, k, path, id)
        if (rows[k] == null) {
            check(AppleSyncRoot.previousMarker(path) == previousMarker) { "sync_foreign_root" }
            val names = AppleIO.fm.contentsOfDirectoryAtPath(path, null) ?: error("sync_storage_unavailable")
            check(previousMarker != null || acceptExisting || names.isEmpty()) { "sync_existing_files_confirmation_required" }
        }
        val marker = previousMarker ?: rows[k]?.get("adoptMarker") as? String
        val value = mapOf("owner" to owner, "path" to path, "identity" to id, "bookmark" to bookmark(lease.url))
        write(rows + (k to if (marker == null) value else value + ("adoptMarker" to marker)))
    } }

    fun verify(folder: String, lease: Lease) = lease.withAccess { locked {
        val row = records()[key(folder)] ?: error("sync_location_required")
        verifyRoot(lease)
        check(lease.identity == row.text("identity") && lease.path == row.text("path")) { "sync_root_changed" }
    } }

    /** Caller retains this lease until its native engine is fully stopped. Never creates a root. */
    fun restore(folder: String): Lease = locked {
        val k = key(folder); val rows = records()
        val row = rows[k] ?: error("sync_location_required")
        val (url, stale) = resolved(row) ?: error("sync_root_missing")
        val lease = selected(url)
        try {
            check(lease.identity == row.text("identity")) { "sync_root_changed" }
            val path = lease.path
            verifyNoOverlap(rows, k, path, row.text("identity"))
            if (stale || path != row.text("path")) {
                write(rows + (k to row.updated(mapOf("path" to path, "bookmark" to bookmark(url)))))
            }
            lease
        } catch (e: Exception) { lease.close(); throw e }
    }

    companion object { private val registryLock = NSLock() }
}
