@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.IosPlatformStorage
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.*
import platform.Foundation.*
import platform.Photos.*
import platform.darwin.NSObject

/** PhotoKit identity, permission and metadata IO belong to iosMain, never to a UI screen. */
object IosPhotoBrowser {
    fun access(): String =
        when (PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite)) {
            PHAuthorizationStatusAuthorized -> "full"
            PHAuthorizationStatusLimited -> "limited"
            PHAuthorizationStatusRestricted -> "restricted"
            PHAuthorizationStatusNotDetermined -> "not_determined"
            PHAuthorizationStatusDenied -> "denied"
            else -> "unknown"
        }

    @Throws(Exception::class)
    fun requireAccess() {
        if (access() !in listOf("full", "limited")) fail("permission_denied")
    }

    suspend fun requestAccess(): String = suspendCoroutine { continuation ->
        PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelReadWrite) {
            continuation.resume(access())
        }
    }

    internal fun options() =
        PHFetchOptions().apply {
            predicate =
                NSPredicate.predicateWithFormat(
                    "mediaType == 1 OR mediaType == 2",
                    argumentArray = emptyList<Any>(),
                )
        }

    @Throws(Exception::class)
    suspend fun albums(): List<IosDeviceAlbum> =
        withContext(Dispatchers.Default) {
            requireAccess()
            val seen = mutableSetOf<String>()
            buildList {
                for (type in listOf(PHAssetCollectionTypeAlbum, PHAssetCollectionTypeSmartAlbum)) {
                    val result =
                        PHAssetCollection.fetchAssetCollectionsWithType(
                            type,
                            PHAssetCollectionSubtypeAny,
                            null,
                        )
                    for (index in 0uL until result.count) {
                        currentCoroutineContext().ensureActive()
                        val album = result.objectAtIndex(index) as PHAssetCollection
                        if (seen.add(album.localIdentifier))
                            add(
                                IosDeviceAlbum(
                                    album.localIdentifier,
                                    album.localizedTitle ?: album.localIdentifier,
                                )
                            )
                    }
                }
            }
        }

    @Throws(Exception::class)
    suspend fun assets(album: String?, page: Int): IosDeviceAssets =
        withContext(Dispatchers.Default) {
            requireAccess()
            if (page < 1) fail("invalid_page")
            val options =
                options().apply {
                    sortDescriptors =
                        listOf(NSSortDescriptor(key = "creationDate", ascending = false))
                }
            val fetched =
                if (album == null) PHAsset.fetchAssetsWithOptions(options)
                else {
                    val collection =
                        PHAssetCollection.fetchAssetCollectionsWithLocalIdentifiers(
                                listOf(album),
                                null,
                            )
                            .firstObject as? PHAssetCollection ?: fail("library_changed")
                    PHAsset.fetchAssetsInAssetCollection(collection, options)
                }
            val start = minOf((page.toLong() - 1) * 100, fetched.count.toLong()).toULong()
            val end = minOf(start + 100u, fetched.count)
            val rows =
                (start until end).map {
                    currentCoroutineContext().ensureActive()
                    val asset = fetched.objectAtIndex(it) as PHAsset
                    IosDeviceAsset(asset.localIdentifier, asset.mediaType == PHAssetMediaTypeVideo)
                }
            IosDeviceAssets(rows, end < fetched.count)
        }
}

data class IosDeviceAlbum(val id: String, val name: String)

data class IosDeviceAsset(val id: String, val video: Boolean)

data class IosDeviceAssets(val items: List<IosDeviceAsset>, val hasMore: Boolean)

data class IosPhotoInventory(
    val images: Int,
    val videos: Int,
    val albums: Int,
    val access: String,
    val report: String,
)

/** Public Kotlin facade; PhotoKit's Objective-C observer is an implementation detail. */
class IosPhotoLibrary(storage: IosPlatformStorage, logs: IosDiagnosticLogs) {
    private val observer = ApplePhotoLibraryObserver(storage, logs)

    @Throws(Exception::class) suspend fun scan(): IosPhotoInventory = observer.scan()
}

private class ApplePhotoLibraryObserver(
    private val storage: IosPlatformStorage,
    private val logs: IosDiagnosticLogs,
) : NSObject(), PHPhotoLibraryChangeObserverProtocol {
    private val lock = NSLock()
    private var generation = 0L
    private var scanning = false

    override fun photoLibraryDidChange(changeInstance: PHChange) {
        lock.lock()
        try {
            generation++
        } finally {
            lock.unlock()
        }
    }

    private fun currentGeneration(): Long {
        lock.lock()
        try {
            return generation
        } finally {
            lock.unlock()
        }
    }

    @Throws(Exception::class)
    suspend fun scan(): IosPhotoInventory =
        withContext(Dispatchers.Default) {
            IosPhotoBrowser.requireAccess()
            lock.lock()
            try {
                if (scanning) fail("library_changed")
                scanning = true
            } finally {
                lock.unlock()
            }
            val library = PHPhotoLibrary.sharedPhotoLibrary()
            library.registerChangeObserver(this@ApplePhotoLibraryObserver)
            try {
                scanMetadata()
            } finally {
                library.unregisterChangeObserver(this@ApplePhotoLibraryObserver)
                lock.lock()
                try {
                    scanning = false
                } finally {
                    lock.unlock()
                }
            }
        }

    private suspend fun scanMetadata(): IosPhotoInventory {
        storage.prepare()
        val access = IosPhotoBrowser.access()
        if (access !in listOf("full", "limited")) fail("permission_denied")
        val initial = currentGeneration()
        val scanId = uuid()
        val incomplete = "${storage.reports}/scan-$scanId.incomplete.jsonl"
        val complete = "${storage.reports}/scan-$scanId.complete.jsonl"
        val writer = AppleIO.openWrite(incomplete)
        var closed = false
        fun write(row: Map<String, Any>) {
            AppleIO.write(writer, AppleIO.json(row).bytesArray() + byteArrayOf(10))
        }
        suspend fun check() {
            currentCoroutineContext().ensureActive()
            if (IosPhotoBrowser.access() != access || currentGeneration() != initial)
                fail("library_changed")
        }
        logs.event("media.scan.started", "INFO", mapOf("scanId" to scanId, "scope" to access))
        try {
            write(
                mapOf(
                    "event" to "media.scan.started",
                    "scanId" to scanId,
                    "scope" to access,
                    "validation" to "observed_changes_and_identity_recheck",
                    "provider" to "PhotoKit",
                )
            )
            val options = IosPhotoBrowser.options()
            val assets = PHAsset.fetchAssetsWithOptions(options)
            val ids = mutableSetOf<String>()
            var images = 0
            var videos = 0
            for (index in 0uL until assets.count) {
                check()
                val asset = assets.objectAtIndex(index) as PHAsset
                if (!ids.add(asset.localIdentifier)) fail("library_changed")
                val image = asset.mediaType == PHAssetMediaTypeImage
                if (image) images++ else videos++
                val row =
                    mutableMapOf<String, Any>(
                        "event" to "media.asset",
                        "assetId" to asset.localIdentifier,
                        "kind" to if (image) "image" else "video",
                        "livePhoto" to
                            (asset.mediaSubtypes and PHAssetMediaSubtypePhotoLive != 0uL),
                        "sizeBytes" to NSNull(),
                    )
                asset.creationDate?.let {
                    row["createdAtEpochMillis"] = (it.timeIntervalSince1970 * 1000).toLong()
                }
                asset.modificationDate?.let {
                    row["modifiedAtEpochMillis"] = (it.timeIntervalSince1970 * 1000).toLong()
                }
                write(row)
            }
            val albums = mutableSetOf<String>()
            for (type in listOf(PHAssetCollectionTypeAlbum, PHAssetCollectionTypeSmartAlbum)) {
                val collections =
                    PHAssetCollection.fetchAssetCollectionsWithType(
                        type,
                        PHAssetCollectionSubtypeAny,
                        null,
                    )
                for (index in 0uL until collections.count) {
                    check()
                    val album = collections.objectAtIndex(index) as PHAssetCollection
                    if (!albums.add(album.localIdentifier)) continue
                    val members = PHAsset.fetchAssetsInAssetCollection(album, options)
                    var visible = 0
                    for (memberIndex in 0uL until members.count) {
                        check()
                        val member = members.objectAtIndex(memberIndex) as PHAsset
                        if (member.localIdentifier !in ids) continue
                        visible++
                        write(
                            mapOf(
                                "event" to "media.album_member",
                                "albumId" to album.localIdentifier,
                                "assetId" to member.localIdentifier,
                            )
                        )
                    }
                    write(
                        mapOf(
                            "event" to "media.album",
                            "albumId" to album.localIdentifier,
                            "members" to visible,
                        )
                    )
                }
            }
            val after = PHAsset.fetchAssetsWithOptions(options)
            if (after.count != ids.size.toULong()) fail("library_changed")
            for (index in 0uL until after.count) {
                check()
                if ((after.objectAtIndex(index) as PHAsset).localIdentifier !in ids)
                    fail("library_changed")
            }
            check()
            write(
                mapOf(
                    "event" to "media.scan.completed",
                    "images" to images,
                    "videos" to videos,
                    "albums" to albums.size,
                    "scope" to access,
                )
            )
            AppleIO.sync(writer)
            AppleIO.close(writer)
            closed = true
            check()
            AppleIO.move(incomplete, complete)
            logs.event(
                "media.scan.completed",
                "INFO",
                mapOf(
                    "scanId" to scanId,
                    "images" to images.toString(),
                    "videos" to videos.toString(),
                ),
            )
            return IosPhotoInventory(images, videos, albums.size, access, complete)
        } catch (e: Exception) {
            if (!closed)
                runCatching {
                    write(
                        mapOf(
                            "event" to "media.scan.failed",
                            "code" to
                                if (e is CancellationException) "operation_cancelled"
                                else (e as? ClientException)?.code.orEmpty(),
                        )
                    )
                }
            logs.event("media.scan.failed", "WARN", mapOf("scanId" to scanId))
            throw e
        } finally {
            if (!closed) AppleIO.close(writer)
        }
    }
}
