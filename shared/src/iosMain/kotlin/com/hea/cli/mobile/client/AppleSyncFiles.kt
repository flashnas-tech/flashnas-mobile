@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*

/** Explicit miniapp file operations, confined to the granted root and coordinated with providers. */
internal class AppleSyncFiles(private val lease: AppleSyncDirectoryGrants.Lease, private val checkCurrent: () -> Unit) {
    private fun hidden(name: String) = name in setOf(".stfolder", ".stignore", ".stversions") ||
        (name.startsWith(".syncthing.") || name.startsWith("~syncthing~")) && name.endsWith(".tmp")

    private fun resolve(relative: String, rootAllowed: Boolean = false): String {
        checkCurrent()
        require(rootAllowed && relative.isEmpty() || relative.isNotBlank() && relative.split('/').all {
            it.isNotEmpty() && it != "." && it != ".." && '\\' !in it && '\u0000' !in it && !hidden(it)
        }) { "invalid_sync_path" }
        val root = lease.url.URLByResolvingSymlinksInPath?.path ?: error("sync_root_missing")
        val target = if (relative.isEmpty()) root else "$root/$relative"
        check(NSURL.fileURLWithPath(target).URLByResolvingSymlinksInPath?.path == target) { "sync_path_denied" }
        return target
    }

    fun regular(path: String): String = lease.withAccess {
        resolve(path).also { check(AppleIO.regular(it)) { "sync_file_missing" } }
    }

    suspend fun list(path: String, page: Int): JsonObject = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        lease.withAccess {
        require(page in 1..100_000) { "invalid_request" }
        val location = resolve(path, true)
        var result: Result<JsonObject>? = null
        NSFileCoordinator(null).coordinateReadingItemAtURL(NSURL.fileURLWithPath(location), 0u, null) { url ->
            result = runCatching {
                checkCurrent(); check(url?.URLByResolvingSymlinksInPath?.path == resolve(path, true)) { "sync_path_denied" }
                check(AppleIO.fm.attributesOfItemAtPath(location, null)?.get(NSFileType) == NSFileTypeDirectory) { "sync_directory_missing" }
                var enumerationFailed = false
                val enumerator = AppleIO.fm.enumeratorAtURL(NSURL.fileURLWithPath(location),
                    listOf(NSURLIsDirectoryKey, NSURLIsSymbolicLinkKey, NSURLFileSizeKey),
                    NSDirectoryEnumerationSkipsSubdirectoryDescendants, { _, _ -> enumerationFailed = true; false }) ?: error("sync_storage_unavailable")
                data class Row(val name: String, val directory: Boolean, val size: Long)
                val order = compareBy<Row> { !it.directory }.thenBy { it.name }
                val retained = ArrayList<Row>()
                var count = 0
                val limit = page * 50
                while (true) {
                    context.ensureActive()
                    val item = enumerator.nextObject() as? NSURL ?: break
                    val name = item.lastPathComponent ?: continue
                    if (hidden(name)) continue
                    val values = item.resourceValuesForKeys(listOf(NSURLIsDirectoryKey, NSURLIsSymbolicLinkKey, NSURLFileSizeKey), null)
                        ?: error("sync_storage_unavailable")
                    if (values[NSURLIsSymbolicLinkKey] == true) continue
                    val row = Row(name, values[NSURLIsDirectoryKey] == true, (values[NSURLFileSizeKey] as? NSNumber)?.longLongValue ?: 0)
                    count++
                    val index = retained.binarySearch(row, order).let { if (it < 0) -it - 1 else it }
                    if (index < limit) { retained.add(index, row); if (retained.size > limit) retained.removeAt(retained.lastIndex) }
                }
                check(!enumerationFailed) { "sync_storage_unavailable" }
                checkCurrent()
                buildJsonObject {
                    put("path", path); put("page", page); put("hasMore", count > limit)
                    put("files", JsonArray(retained.drop((page - 1) * 50).map { row -> buildJsonObject {
                        put("name", row.name); put("path", if (path.isEmpty()) row.name else "$path/${row.name}")
                        put("directory", row.directory); put("size", row.size)
                    } }))
                }
            }
        }
        (result ?: error("sync_storage_permission_required")).getOrThrow()
    } }

    suspend fun remove(path: String): JsonObject = withContext(Dispatchers.Default) { lease.withAccess {
        val target = regular(path)
        var result: Result<JsonObject>? = null
        NSFileCoordinator(null).coordinateWritingItemAtURL(NSURL.fileURLWithPath(target), NSFileCoordinatorWritingForDeleting, null) { url ->
            result = runCatching {
                checkCurrent(); check(url?.URLByResolvingSymlinksInPath?.path == regular(path)) { "sync_path_denied" }
                // This API removes files only; recursive deletion has a separate confirmation contract.
                check(AppleIO.fm.removeItemAtPath(target, null)) { "sync_delete_failed" }
                buildJsonObject { put("removed", true) }
            }
        }
        (result ?: error("sync_storage_permission_required")).getOrThrow()
    } }
}
