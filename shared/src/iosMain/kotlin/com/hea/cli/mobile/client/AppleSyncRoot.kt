@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import platform.Foundation.*

/** Root marker journal. Missing established roots/markers are errors, never deletion events. */
internal class AppleSyncRoot(private val accountRoot: String, private val grants: AppleSyncDirectoryGrants) {
    fun ensure(folder: String, lease: AppleSyncDirectoryGrants.Lease, allowInitialize: Boolean): String = lease.withAccess {
        rootLock.lock()
        try {
        require(folder.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid_sync_folder" }
        grants.verify(folder, lease)
        grants.member(folder)?.let { member ->
            check(member.path == lease.path) { "sync_root_changed" }
            verifyMarker(lease.path, member.marker)
            return@withAccess lease.path
        }
        val privateRoot = "$accountRoot/folders/$folder"
        val journal = "$privateRoot/root-binding.plist"
        for (path in listOf(accountRoot, "$accountRoot/folders", privateRoot, journal)) {
            check(AppleIO.fm.attributesOfItemAtPath(path, null)?.get(NSFileType) != NSFileTypeSymbolicLink) { "sync_root_changed" }
        }
        val existed = AppleIO.fm.fileExistsAtPath(journal)
        val stored = if (existed) AppleIO.readPlist(journal) ?: error("sync_root_changed") else null
        if (stored != null) {
            val initialized = stored["initialized"]
            check((initialized is Boolean || initialized is NSNumber && initialized.longLongValue in 0L..1L) &&
                stored.text("marker").matches(Regex("[A-Fa-f0-9-]{36}"))) { "sync_root_changed" }
        }
        check(stored != null || allowInitialize) { "sync_root_missing" }
        var result: Result<String>? = null
        NSFileCoordinator(null).coordinateWritingItemAtURL(lease.url, NSFileCoordinatorWritingForMerging, null) { resolved ->
            result = runCatching {
                val coordinated = resolved ?: error("sync_root_missing")
                grants.verify(folder, lease)
                grants.verifyRoot(lease, coordinated)
                val root = lease.path
                val markerRoot = "$root/.stfolder"
                val markerPath = "$markerRoot/flashnas-root"
                val previous = if (stored == null) grants.adoptedMarker(folder) else null
                val marker = stored?.text("marker") ?: previous ?: uuid()
                if (stored == null) {
                    check(previousMarker(root) == previous) { "sync_foreign_root" }
                    AppleIO.mkdir(privateRoot)
                    write(journal, marker, previous != null)
                }
                if (stored?.bool("initialized") != true && previous == null) {
                    if (!AppleIO.fm.fileExistsAtPath(markerRoot)) {
                        check(AppleIO.fm.createDirectoryAtPath(markerRoot, false, null, null)) { "sync_storage_unavailable" }
                    }
                    check(AppleIO.fm.attributesOfItemAtPath(markerRoot, null)?.get(NSFileType) == NSFileTypeDirectory) { "sync_root_changed" }
                    if (!AppleIO.fm.fileExistsAtPath(markerPath)) {
                        val names = AppleIO.fm.contentsOfDirectoryAtPath(markerRoot, null) ?: error("sync_storage_unavailable")
                        check(names.isEmpty()) { "sync_foreign_root" }
                        // Never replace an existing marker, including one created after our check.
                        check(marker.encodeToByteArray().data().writeToFile(markerPath, NSDataWritingWithoutOverwriting, null)) { "sync_storage_unavailable" }
                    }
                }
                check(AppleIO.fm.attributesOfItemAtPath(markerRoot, null)?.get(NSFileType) == NSFileTypeDirectory && AppleIO.regular(markerPath)) { "sync_root_missing" }
                check(AppleIO.size(markerPath) == marker.encodeToByteArray().size.toLong()) { "sync_root_changed" }
                check(NSData.dataWithContentsOfFile(markerPath)?.bytesArray()?.decodeToString() == marker) { "sync_root_changed" }
                grants.verify(folder, lease)
                if (stored?.bool("initialized") != true) write(journal, marker, true)
                root
            }
        }
        (result ?: error("sync_storage_permission_required")).getOrThrow()
        } finally { rootLock.unlock() }
    }

    private fun write(path: String, marker: String, initialized: Boolean) {
        check(NSURL.fileURLWithPath(accountRoot).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) { "sync_storage_unavailable" }
        val bytes = com.hea.cli.mobile.app.binaryPropertyList(mapOf("marker" to marker, "initialized" to initialized)) ?: error("sync_storage_unavailable")
        check(bytes.writeToFile(path, NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, null)) { "sync_storage_unavailable" }
    }

    companion object {
        private val rootLock = NSLock()

        private val legacy = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}")

        // One standalone FlashNAS UUID can be explicitly adopted. It never proves membership.
        fun previousMarker(root: String): String? {
            val dir = "$root/.stfolder"
            val file = "$dir/flashnas-root"
            val manager = AppleIO.fm
            val attributes = manager.attributesOfItemAtPath(dir, null)
            if (attributes == null) {
                val names = manager.contentsOfDirectoryAtPath(root, null) ?: error("sync_storage_unavailable")
                check(".stfolder" !in names) { "sync_foreign_root" }
                return null
            }
            check(attributes[NSFileType] == NSFileTypeDirectory &&
                manager.contentsOfDirectoryAtPath(dir, null)?.singleOrNull() == "flashnas-root" &&
                AppleIO.regular(file) && AppleIO.size(file) == 36L &&
                (manager.attributesOfItemAtPath(file, null)?.get(NSFileReferenceCount) as? NSNumber)?.longLongValue == 1L
            ) { "sync_foreign_root" }
            val marker = NSData.dataWithContentsOfFile(file)?.bytesArray()?.decodeToString()
            check(marker != null && legacy.matches(marker)) { "sync_foreign_root" }
            return marker
        }

        fun verifyMarker(root: String, marker: String) {
            val directory = "$root/.stfolder"
            val file = "$directory/flashnas-root"
            check(marker.matches(Regex("[a-fA-F0-9-]{36}")) &&
                AppleIO.fm.attributesOfItemAtPath(directory, null)?.get(NSFileType) == NSFileTypeDirectory &&
                AppleIO.regular(file) && AppleIO.size(file) == 36L &&
                NSData.dataWithContentsOfFile(file)?.bytesArray()?.decodeToString() == marker) { "sync_root_changed" }
        }
    }
}
