package com.hea.cli.mobile.media

import com.hea.cli.common.logging.DiagnosticLogs
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.storage.StorageLocation
import com.hea.cli.mobile.interaction.MediaKind
import com.hea.cli.protocol.filecenter.FileTime

enum class MediaGrant { FULL, SELECTED, DENIED }

data class MediaLibraryAccess(val images: MediaGrant, val videos: MediaGrant, val legacy: Boolean = false) {
    val full: Boolean get() = images == MediaGrant.FULL && videos == MediaGrant.FULL
    val denied: Boolean get() = images == MediaGrant.DENIED && videos == MediaGrant.DENIED

    fun allows(kind: MediaKind): Boolean = when (kind) {
        MediaKind.IMAGE -> images != MediaGrant.DENIED
        MediaKind.VIDEO -> videos != MediaGrant.DENIED
        else -> false
    }
}

data class MediaVolumeState(val name: String, val version: String? = null, val generation: Long? = null)
data class MediaLibraryState(val access: MediaLibraryAccess, val volumes: List<MediaVolumeState>)
data class MediaCollection(val volume: String, val kind: MediaKind)

/** Provider metadata only. No file bytes or Android/iOS SDK objects. */
data class DeviceMedia(
    val id: Long,
    val volume: String,
    val kind: MediaKind,
    val sourceRef: String,
    val albumId: String,
    val albumName: String,
    val name: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val modifiedEpochSeconds: Long?,
    val takenAtEpochMillis: Long?,
    val addedEpochSeconds: Long? = null,
    val uploadTime: FileTime? = null,
)

interface MediaLibrarySource {
    fun state(): MediaLibraryState
    fun albumState(): MediaLibraryState = state()
    fun count(collection: MediaCollection): Long
    /** Stream every visible row in ascending id order; return the cursor's advertised count. */
    fun forEach(collection: MediaCollection, consume: (DeviceMedia) -> Unit): Long
}

data class MediaAlbumInventory(val id: String, val name: String, val images: Long, val videos: Long)
enum class InventoryValidation { GENERATION_AND_COUNTS, COUNTS_ONLY }

data class MediaScanSummary(
    val scanId: String,
    val access: MediaLibraryAccess,
    val albums: List<MediaAlbumInventory>,
    val images: Long,
    val videos: Long,
    val validation: InventoryValidation,
    val report: StorageLocation,
) {
    val records: Long get() = images + videos
}

/**
 * Shared scan business logic: stream, aggregate, check completeness, and trace.
 * Platforms implement queries and log sinks. Nothing here constructs product UI.
 */
class MediaLibraryScanner(private val source: MediaLibrarySource, private val logs: DiagnosticLogs) {
    private val logger = Logger("mobile.media", logs)

    /** A chooser enumerates visible albums; it is not a full-library consistency audit. */
    fun listAlbums(): List<MediaAlbumInventory> {
        try {
            val state=source.albumState()
            check(!state.access.denied) { "media access is not granted" }
            val albums=linkedMapOf<String,MutableAlbum>()
            for(volume in state.volumes.distinctBy { it.name }) {
                for(kind in listOf(MediaKind.IMAGE,MediaKind.VIDEO).filter { state.access.allows(it) }) {
                    val seen=mutableSetOf<Long>()
                    source.forEach(MediaCollection(volume.name,kind)) { media ->
                        check(media.volume==volume.name && media.kind==kind && media.id>=0 && media.albumId.isNotBlank()) { "invalid media identity" }
                        if(seen.add(media.id)) {
                            val album=albums.getOrPut(media.albumId) {MutableAlbum(media.albumId,media.albumName)}
                            if(kind==MediaKind.IMAGE) album.images++ else album.videos++
                        }
                    }
                }
            }
            return albums.values.map {it.freeze()}
        }catch(error:Exception){
            logger.error("media.albums.failed",mapOf("code" to "MEDIA_ALBUM_ENUMERATION_FAILED"),error)
            throw error
        }
    }

    fun scan(scanId: String): MediaScanSummary {
        val report = logs.openReport(scanId)
        val trace = Logger("mobile.media", report)
        val context = mapOf("scanId" to scanId)
        try {
            logger.info("media.scan.started", context)
            val before = source.state()
            check(!before.access.denied) { "media access is not granted" }
            if (!before.access.full) logger.warn("media.scan.partial_access", context)
            check(before.volumes.isNotEmpty()) { "no mounted media volumes" }
            check(before.volumes.map { it.name }.distinct().size == before.volumes.size) { "duplicate media volumes" }
            trace.info("media.scan.started", context + mapOf(
                "imagesGrant" to before.access.images.name,
                "videosGrant" to before.access.videos.name,
                "legacy" to before.access.legacy.toString(),
                "scope" to if (before.access.full) "ALL_VISIBLE_LOCAL_MEDIA" else "GRANTED_MEDIA_ONLY",
                "filters" to "published,not_trashed,images_and_videos",
            ))
            before.volumes.forEach { trace.info("media.volume.before", it.fields()) }
            val collections = before.volumes.flatMap { volume ->
                listOf(MediaKind.IMAGE, MediaKind.VIDEO).filter { before.access.allows(it) }
                    .map { MediaCollection(volume.name, it) }
            }
            val expected = collections.associateWith { source.count(it) }
            check(expected.values.all { it >= 0 }) { "invalid provider count" }
            val albums = linkedMapOf<String, MutableAlbum>()
            var images = 0L
            var videos = 0L
            collections.forEach { collection ->
                var visited = 0L
                var previousId: Long? = null
                val advertised = source.forEach(collection) { media ->
                    check(media.volume == collection.volume && media.kind == collection.kind) { "row outside requested collection" }
                    check(media.id >= 0 && (previousId == null || media.id > previousId!!)) { "duplicate or unordered media id" }
                    previousId = media.id
                    check(media.sourceRef.isNotBlank() && media.albumId.isNotBlank()) { "missing media identity" }
                    val album = albums.getOrPut(media.albumId) { MutableAlbum(media.albumId, media.albumName) }
                    check(album.name == media.albumName) { "album metadata changed within scan" }
                    if (media.kind == MediaKind.IMAGE) { album.images++; images++ } else { album.videos++; videos++ }
                    visited++
                    trace.trace("media.record", media.fields() + context)
                    if (visited % 1000L == 0L) {
                        logger.debug("media.scan.progress", context + collection.fields() + mapOf("visited" to visited.toString()))
                    }
                }
                trace.info("media.collection.checked", context + collection.fields() + mapOf(
                    "countBefore" to expected.getValue(collection).toString(),
                    "cursorCount" to advertised.toString(), "visited" to visited.toString(),
                ))
                check(visited == advertised && visited == expected.getValue(collection)) { "media collection count mismatch: $collection" }
            }
            // Counts use exactly the same grants, collections and filters as traversal.
            collections.forEach { collection ->
                val afterCount = source.count(collection)
                trace.info("media.collection.after", collection.fields() + mapOf("countAfter" to afterCount.toString()))
                check(afterCount == expected.getValue(collection)) { "media collection changed during scan: $collection" }
            }
            val after = source.state()
            after.volumes.forEach { trace.info("media.volume.after", it.fields()) }
            check(before == after) { "media permissions, mounted volumes, version or generation changed; rescan required" }
            val validation = if (before.volumes.all { it.version != null && it.generation != null }) {
                InventoryValidation.GENERATION_AND_COUNTS
            } else {
                InventoryValidation.COUNTS_ONLY
            }
            val inventory = albums.values.map { it.freeze() }
            check(inventory.sumOf { it.images } == images && inventory.sumOf { it.videos } == videos) { "album totals differ from media totals" }
            inventory.forEach { album ->
                trace.info("media.album", context + mapOf(
                    "albumId" to album.id, "albumName" to album.name,
                    "images" to album.images.toString(), "videos" to album.videos.toString(),
                ))
            }
            val resultFields = context + mapOf(
                "albums" to inventory.size.toString(), "images" to images.toString(),
                "videos" to videos.toString(), "records" to (images + videos).toString(),
                "fullAccess" to before.access.full.toString(), "validation" to validation.name,
                "truncated" to "false", "scope" to "VISIBLE_MEDIASTORE_INVENTORY",
            )
            trace.info("media.scan.completed", resultFields)
            report.complete()
            logger.info("media.scan.completed", resultFields + mapOf("report" to report.location.value))
            return MediaScanSummary(scanId, before.access, inventory, images, videos, validation, report.location)
        } catch (error: Exception) {
            // Preserve the original failure even if a full disk also prevents error logging.
            try { trace.error("media.scan.failed", context, error) } catch (_: Exception) { }
            try { logger.error("media.scan.failed", context, error) } catch (_: Exception) { }
            throw error
        } finally {
            report.close()
        }
    }

    private data class MutableAlbum(val id: String, val name: String, var images: Long = 0, var videos: Long = 0) {
        fun freeze() = MediaAlbumInventory(id, name, images, videos)
    }
}

private fun MediaVolumeState.fields() = mapOf(
    "volume" to name, "version" to (version ?: "unsupported"),
    "generation" to (generation?.toString() ?: "unsupported"),
)

private fun MediaCollection.fields() = mapOf("volume" to volume, "kind" to kind.name)

private fun DeviceMedia.fields() = mapOf(
    "id" to id.toString(), "volume" to volume, "kind" to kind.name,
    "sourceRef" to sourceRef, "albumId" to albumId, "albumName" to albumName,
    "name" to name, "mimeType" to (mimeType ?: "unknown"),
    "sizeBytes" to (sizeBytes?.toString() ?: "unknown"),
    "modifiedEpochSeconds" to (modifiedEpochSeconds?.toString() ?: "unknown"),
    "takenAtEpochMillis" to (takenAtEpochMillis?.toString() ?: "unknown"),
    "addedEpochSeconds" to (addedEpochSeconds?.toString() ?: "unknown"),
    "uploadTimeEpochMillis" to (uploadTime?.epochMillis?.toString() ?: "unknown"),
    "uploadTimeOrigin" to (uploadTime?.origin?.name ?: "unknown"),
)
