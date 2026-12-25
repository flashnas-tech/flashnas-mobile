package com.hea.cli.mobile.fs

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.hea.cli.common.logging.DiagnosticLogs
import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.interaction.AndroidPermissions
import com.hea.cli.mobile.interaction.LocalAlbum
import com.hea.cli.mobile.interaction.LocalMedia
import com.hea.cli.mobile.interaction.LocalMediaInteractions
import com.hea.cli.mobile.interaction.MediaAccessState
import com.hea.cli.mobile.interaction.MediaKind
import com.hea.cli.mobile.media.DeviceMedia
import com.hea.cli.mobile.media.MediaCollection
import com.hea.cli.mobile.media.MediaLibraryAccess
import com.hea.cli.mobile.media.MediaLibraryScanner
import com.hea.cli.mobile.media.MediaLibrarySource
import com.hea.cli.mobile.media.MediaLibraryState
import com.hea.cli.mobile.media.MediaScanSummary
import com.hea.cli.mobile.media.MediaVolumeState
import com.hea.cli.mobile.media.selectMediaUploadTime
import com.hea.cli.mobile.media.*
import com.hea.cli.fs.ContentRef
import java.util.concurrent.CancellationException

private const val MOTION_QUERY_PAGE_SIZE = 100
private const val MILLIS_PER_SECOND = 1000L
private val MOTION_IMAGE_MIMES = setOf("image/jpeg", "image/jpg", "image/heic", "image/heif")
private val MOTION_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "heic", "heif")
private val MOTION_VIDEO_MIMES = setOf("video/mp4", "video/quicktime")
private val MOTION_VIDEO_EXTENSIONS = setOf("mp4", "mov")

enum class PhotoAccessState { FULL, SELECTED, LEGACY, DENIED }

/** Android SDK queries only; traversal/aggregation/validation/log events live in commonMain. */
class AndroidPhotoLibrary(context: Context, logs: DiagnosticLogs) : MediaLibrarySource {
    private val context = context.applicationContext
    private val logger = Logger("mobile.media.android", logs)
    private val scanner = MediaLibraryScanner(this, logs)
    // The common synchronous scanner stays platform-neutral. Each platform read owns its signal.
    private val readCancellation = ThreadLocal<android.os.CancellationSignal>()
    internal suspend fun <T> read(block: AndroidPhotoLibrary.() -> T): T = androidProviderRead { signal ->
        val previous = readCancellation.get()
        readCancellation.set(signal)
        try { signal.throwIfCanceled(); block() }
        finally { if (previous == null) readCancellation.remove() else readCancellation.set(previous) }
    }

    fun permissionState(): PhotoAccessState {
        val access = access()
        return when {
            access.denied -> PhotoAccessState.DENIED
            access.full && access.legacy -> PhotoAccessState.LEGACY
            access.full -> PhotoAccessState.FULL
            else -> PhotoAccessState.SELECTED
        }
    }

    fun logPermissionState() {
        val access = access()
        logger.info("media.permission.state", mapOf(
            "images" to access.images.name, "videos" to access.videos.name,
            "legacy" to access.legacy.toString(), "androidApi" to Build.VERSION.SDK_INT.toString(),
        ))
    }

    fun permissionsToRequest(): Array<String> {
        logger.info("media.permission.requested", mapOf("androidApi" to Build.VERSION.SDK_INT.toString()))
        return when {
            Build.VERSION.SDK_INT <= 32 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            Build.VERSION.SDK_INT >= 34 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            else -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        }
    }

    fun scan(scanId: String): MediaScanSummary = scanner.scan(scanId)
    fun albums(): List<MediaAlbumInventory> = scanner.listAlbums()

    override fun albumState(): MediaLibraryState {
        val volumes=if(Build.VERSION.SDK_INT>=29) MediaStore.getExternalVolumeNames(context).sorted() else listOf("external")
        return MediaLibraryState(access(),volumes.map {MediaVolumeState(it)})
    }

    override fun state(): MediaLibraryState {
        val volumes = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.getExternalVolumeNames(context).sorted()
        } else listOf("external")
        return MediaLibraryState(access(), volumes.map { volume ->
            when {
                Build.VERSION.SDK_INT >= 30 -> MediaVolumeState(
                    volume, MediaStore.getVersion(context, volume), MediaStore.getGeneration(context, volume),
                )
                Build.VERSION.SDK_INT >= 29 -> MediaVolumeState(volume, MediaStore.getVersion(context))
                else -> MediaVolumeState(volume)
            }
        })
    }

    override fun count(collection: MediaCollection): Long {
        val (selection, args) = selection()
        return query(collectionUri(collection), arrayOf(MediaStore.MediaColumns._ID), selection, args).use {
            it.count.toLong()
        }
    }

    override fun forEach(collection: MediaCollection, consume: (DeviceMedia) -> Unit): Long {
        val uri = collectionUri(collection)
        val (selection, args) = selection()
        return query(uri, projection(), selection, args).use { cursor ->
            val advertised = cursor.count.toLong()
            while (cursor.moveToNext()) {
                checkCancellation()
                consume(cursor.media(collection.volume, collection.kind, uri))
            }
            advertised
        }
    }

    /** Filter the album in MediaStore before paging. Never truncate the whole library first. */
    fun listMedia(albumId: String, page: Int, pageSize: Int, afterId: Long? = null): List<LocalMedia> {
        require(page >= 1 && pageSize in 1..1000) { "invalid media page" }
        val separator = albumId.indexOf(':')
        require(separator > 0) { "invalid album id" }
        val volume = albumId.substring(0, separator)
        val bucket = albumId.substring(separator + 1)
        val before = state()
        check(!before.access.denied && before.volumes.any { it.name == volume }) { "album is not accessible" }
        val kinds = listOf(MediaKind.IMAGE, MediaKind.VIDEO).filter { before.access.allows(it) }
        val types = kinds.map {
            if (it == MediaKind.IMAGE) MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString()
            else MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        }
        if (types.isEmpty()) return emptyList()
        val (base, baseArgs) = selection()
        val bucketSelection = if (bucket == "unknown") "${MediaStore.Images.ImageColumns.BUCKET_ID} IS NULL" else "${MediaStore.Images.ImageColumns.BUCKET_ID}=?"
        val clauses = base + listOf("${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${types.joinToString(",") { "?" }})", bucketSelection) + if(afterId != null) listOf("${MediaStore.MediaColumns._ID}>?") else emptyList()
        val args = baseArgs + types + (if (bucket == "unknown") emptyList() else listOf(bucket)) + (afterId?.let { listOf(it.toString()) } ?: emptyList())
        val offset = if(afterId != null) 0L else (page.toLong() - 1L) * pageSize
        val result = ArrayList<LocalMedia>(pageSize)
        val directories = AndroidMediaBackupDirectory(context, ::checkCancellation)
        // Backup inventory reads provider identity and times only. Media details
        // are extracted by core, not by opening/decoding every local asset.
        query(filesUri(volume), projection(includeMediaType = true), clauses, args).use { cursor ->
            var skipped = 0L
            while (cursor.moveToNext()) {
                checkCancellation()
                if (skipped++ < offset) continue
                val kind = when (cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE))) {
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaKind.IMAGE
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaKind.VIDEO
                    else -> error("provider returned a non-visual row")
                }
                val collection = MediaCollection(volume, kind)
                val record = cursor.media(volume, kind, collectionUri(collection))
                check(record.albumId == albumId) { "provider ignored album filter" }
                result.add(cursor.localMedia(record, directories))
                if (result.size == pageSize) break
            }
        }
        logger.debug("media.album.page", mapOf("albumId" to albumId, "page" to page.toString(), "returned" to result.size.toString()))
        return result
    }

    /** Bounded-page neighborhood lookup; candidate identity is independent of page boundaries. */
    fun motionNeighbors(albumId: String, page: List<LocalMedia>): List<MotionPhotoCandidate> {
        if (page.size > MOTION_QUERY_PAGE_SIZE) return page.chunked(MOTION_QUERY_PAGE_SIZE)
            .flatMap { motionNeighbors(albumId, it) }.distinctBy { it.id }
        val seeds = page.mapNotNull { it.motionCandidate }.filter { it.capturedAtEpochSeconds != null }
        if (seeds.isEmpty()) return emptyList()
        val volume = albumId.substringBefore(':')
        val bucket = albumId.substringAfter(':')
        val access = access()
        if (!access.allows(MediaKind.IMAGE) || !access.allows(MediaKind.VIDEO)) return emptyList()
        // Two hops include competitors of the counterpart too. SQL bounds the
        // neighborhood before transfer; only same-key metadata is retained.
        val radius = MOTION_PAIR_MAX_TIME_DELTA_SECONDS * 2
        val windows = mutableListOf<LongRange>()
        for (time in seeds.map { requireNotNull(it.capturedAtEpochSeconds) }.distinct().sorted()) {
            val next = (time - radius)..(time + radius)
            val previous = windows.lastOrNull()
            if (previous != null && next.first <= previous.last + 1) windows[windows.lastIndex] = previous.first..maxOf(previous.last, next.last)
            else windows += next
        }
        val (base, baseArgs) = selection()
        val args = baseArgs.toMutableList()
        val clauses = base.toMutableList()
        clauses += "${MediaStore.Images.ImageColumns.BUCKET_ID}=?"; args += bucket
        clauses += "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?,?)"
        args += MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString()
        args += MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        val dates = windows.map { window ->
            val terms = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= 29) {
                terms += "${MediaStore.MediaColumns.DATE_TAKEN} BETWEEN ? AND ?"
                args += (window.first * MILLIS_PER_SECOND).toString()
                args += (window.last * MILLIS_PER_SECOND + MILLIS_PER_SECOND - 1).toString()
            }
            for (column in listOf(MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_MODIFIED)) {
                terms += "$column BETWEEN ? AND ?"; args += window.first.toString(); args += window.last.toString()
            }
            "(" + terms.joinToString(" OR ") + ")"
        }
        clauses += "(" + dates.joinToString(" OR ") + ")"
        val keys = seeds.map { it.matchingKey }.toSet()
        val directories = AndroidMediaBackupDirectory(context, ::checkCancellation)
        return query(filesUri(volume), projection(true), clauses, args).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    checkCancellation()
                    val kind = cursor.visualKind() ?: continue
                    val candidate = cursor.localMedia(cursor.media(volume, kind, collectionUri(MediaCollection(volume, kind))), directories).motionCandidate ?: continue
                    if (candidate.matchingKey in keys) add(candidate)
                }
            }
        }
    }

    /** Empty successful MediaStore query is deletion only with full access and a mounted volume. */
    fun confirmedRemoved(uri: Uri): Boolean {
        if (uri.authority != MediaStore.AUTHORITY || uri.pathSegments.size != 4 ||
            uri.pathSegments[1] !in setOf("images", "video") || uri.pathSegments[2] != "media" ||
            uri.lastPathSegment?.toLongOrNull() == null) return false
        if (!access().full) return false
        val volume = uri.pathSegments.first()
        fun mounted() = if (Build.VERSION.SDK_INT >= 29) volume in MediaStore.getExternalVolumeNames(context)
            else volume == "external" && android.os.Environment.getExternalStorageState() == android.os.Environment.MEDIA_MOUNTED
        if (!mounted()) return false
        val absent = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null,
            readCancellation.get())?.use { checkCancellation(); !it.moveToFirst() } ?: return false
        return absent && access().full && mounted()
    }

    data class SelectedMedia(val albumId: String, val media: LocalMedia)

    /** Resolve only public MediaStore identity. Unknown document providers stay standalone. */
    fun selectedMedia(input: Uri): SelectedMedia? {
        val uri = if (input.authority == MediaStore.AUTHORITY && input.pathSegments.size >= 3 &&
            input.pathSegments[1] in setOf("images", "video", "file")) input
        else if (Build.VERSION.SDK_INT >= 29) runCatching { MediaStore.getMediaUri(context, input) }.getOrNull() ?: return null
        else return null
        if (uri.authority != MediaStore.AUTHORITY) return null
        val mediaId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0 } ?: return null
        val selectedUri = ContentUris.withAppendedId(filesUri(uri.pathSegments.first()), mediaId)
        return context.contentResolver.query(selectedUri, projection(true), null, null, null, readCancellation.get())?.use { cursor ->
            checkCancellation()
            if (!cursor.moveToFirst()) return@use null
            val kind = cursor.visualKind() ?: return@use null
            val volume = if (Build.VERSION.SDK_INT >= 29) cursor.stringValue(MediaStore.MediaColumns.VOLUME_NAME)
                ?: uri.pathSegments.first() else "external"
            val record = cursor.media(volume, kind, collectionUri(MediaCollection(volume, kind)))
            SelectedMedia(record.albumId, cursor.localMedia(record, AndroidMediaBackupDirectory(context, ::checkCancellation)))
        }
    }

    private fun Cursor.visualKind(): MediaKind? = when (getInt(getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE))) {
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaKind.IMAGE
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaKind.VIDEO
        else -> null
    }
    private fun Cursor.stringValue(column: String): String? = getColumnIndex(column).let { if (it >= 0 && !isNull(it)) getString(it) else null }
    private fun Cursor.longValue(column: String): Long? = getColumnIndex(column).let { if (it >= 0 && !isNull(it)) getLong(it) else null }
    private fun Cursor.localMedia(record: DeviceMedia, directories: AndroidMediaBackupDirectory): LocalMedia {
        val revision = "${record.modifiedEpochSeconds}:${record.sizeBytes}"
        val mime = record.mimeType?.lowercase()
        val extension = record.name.substringAfterLast('.', "").lowercase()
        val part = when {
            record.kind == MediaKind.IMAGE && mime in MOTION_IMAGE_MIMES && extension in MOTION_IMAGE_EXTENSIONS -> MotionPhotoPart.PRIMARY_IMAGE
            record.kind == MediaKind.VIDEO && mime in MOTION_VIDEO_MIMES && extension in MOTION_VIDEO_EXTENSIONS -> MotionPhotoPart.MOTION_VIDEO
            else -> null
        }
        val directory = if (Build.VERSION.SDK_INT >= 29) stringValue(MediaStore.MediaColumns.RELATIVE_PATH)
            else stringValue(MediaStore.MediaColumns.DATA)?.substringBeforeLast('/', "")
        val key = motionPhotoMatchingKey(record.volume, directory, record.name)
        val durationMillis = longValue(MediaStore.Video.VideoColumns.DURATION)?.takeIf { it > 0 }
        val seconds = durationMillis?.let { (it + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND }?.takeIf { it <= Int.MAX_VALUE }?.toInt()
        val candidate = if (part != null && key != null && record.modifiedEpochSeconds != null && (record.sizeBytes ?: 0) > 0 &&
            (part != MotionPhotoPart.MOTION_VIDEO || seconds != null && seconds <= MOTION_PAIR_MAX_VIDEO_SECONDS)) {
            MotionPhotoCandidate(record.sourceRef, key,
                MotionPhotoPartRef(part, ContentRef(record.sourceRef), requireNotNull(mime), record.sizeBytes,
                    motionPhotoCandidateRevision(
                        revision + if (Build.VERSION.SDK_INT >= 30) ":${longValue(MediaStore.MediaColumns.GENERATION_MODIFIED)}" else "",
                        key, record.uploadTime?.epochMillis?.div(MILLIS_PER_SECOND), seconds)),
                record.uploadTime?.epochMillis?.div(MILLIS_PER_SECOND), seconds)
        } else null
        return LocalMedia(contentId = "${record.volume}:${record.id}", kind = record.kind, name = record.name,
            sizeBytes = record.sizeBytes, takenAt = record.takenAtEpochMillis?.toString(), sourceRef = record.sourceRef,
            sourceRevision = revision, uploadTime = record.uploadTime,
            sourceFileTimes = SourceFileTimes(modifiedAt = record.modifiedEpochSeconds?.takeIf { it <= Long.MAX_VALUE / MILLIS_PER_SECOND }?.times(MILLIS_PER_SECOND)),
            motionCandidate = candidate, backupDirectory = backupDirectory(record.volume, directories))
    }

    private fun Cursor.backupDirectory(volume: String, directories: AndroidMediaBackupDirectory): List<String>? {
        var backupVolume = volume
        val relative = if (Build.VERSION.SDK_INT >= 29) stringValue(MediaStore.MediaColumns.RELATIVE_PATH)
        else {
            val absolute = stringValue(MediaStore.MediaColumns.DATA)?.substringBeforeLast('/', "") ?: return null
            // Only strip a root reported by Android; never infer it from a folder label.
            val roots = context.getExternalFilesDirs(null).filterNotNull().mapNotNull {
                it.absolutePath.substringBefore("/Android/", "").takeIf(String::isNotEmpty)
            } + android.os.Environment.getExternalStorageDirectory().absolutePath
            val root = roots.distinct().sortedByDescending(String::length).firstOrNull { absolute == it || absolute.startsWith("$it/") } ?: return null
            val storage = context.getSystemService(android.os.storage.StorageManager::class.java).getStorageVolume(java.io.File(root)) ?: return null
            backupVolume = if (storage.isPrimary) "external_primary" else storage.uuid ?: return null
            absolute.removePrefix(root).removePrefix("/")
        }
        return relative?.let { directories.resolve(backupVolume, it) }
    }

    private fun access(): MediaLibraryAccess = AndroidPermissions(context).mediaAccess()

    /** Volume-specific collection URIs were added in API 29. The legacy external
     * provider is the only valid target on API 26-28; keep the logical volume
     * in our IDs while querying the single legacy external collection. */
    private fun collectionUri(collection: MediaCollection): Uri = when (collection.kind) {
        MediaKind.IMAGE -> if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.Images.Media.getContentUri(collection.volume)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        MediaKind.VIDEO -> if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.Video.Media.getContentUri(collection.volume)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        else -> error("unsupported media collection")
    }

    private fun filesUri(volume: String): Uri = if (Build.VERSION.SDK_INT >= 29) {
        MediaStore.Files.getContentUri(volume)
    } else {
        require(volume == "external") { "legacy MediaStore has no named volumes" }
        MediaStore.Files.getContentUri("external")
    }

    private fun selection(): Pair<List<String>, List<String>> {
        val clauses = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 29) clauses.add("${MediaStore.MediaColumns.IS_PENDING}=0")
        if (Build.VERSION.SDK_INT >= 30) clauses.add("${MediaStore.MediaColumns.IS_TRASHED}=0")
        return clauses to emptyList()
    }

    private fun query(uri: Uri, projection: Array<String>, clauses: List<String>, args: List<String>): Cursor =
        context.contentResolver.query(
            uri, projection, clauses.takeIf { it.isNotEmpty() }?.joinToString(" AND "),
            args.takeIf { it.isNotEmpty() }?.toTypedArray(), "${MediaStore.MediaColumns._ID} ASC",
            readCancellation.get(),
        ) ?: error("MediaStore returned a null cursor: $uri")

    private fun projection(includeMediaType: Boolean = false): Array<String> = buildList {
        add(MediaStore.MediaColumns._ID)
        add(MediaStore.MediaColumns.MIME_TYPE)
        add(MediaStore.MediaColumns.SIZE)
        add(MediaStore.MediaColumns.DATE_MODIFIED)
        add(MediaStore.MediaColumns.DATE_ADDED)
        add(MediaStore.MediaColumns.DISPLAY_NAME)
        add(MediaStore.Images.ImageColumns.BUCKET_ID)
        add(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)
        // Android 10+ exposes DATE_TAKEN for both images and videos. Flutter's
        // photo_manager uses DATE_ADDED as creation time on older Android.
        if (Build.VERSION.SDK_INT >= 29) {
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.RELATIVE_PATH)
        }
        if (includeMediaType) {
            add(MediaStore.Files.FileColumns.MEDIA_TYPE)
            add(MediaStore.Video.VideoColumns.DURATION)
            if (Build.VERSION.SDK_INT < 29) add(MediaStore.MediaColumns.DATA)
            else add(MediaStore.MediaColumns.VOLUME_NAME)
            if (Build.VERSION.SDK_INT >= 30) add(MediaStore.MediaColumns.GENERATION_MODIFIED)
        }
    }.toTypedArray()

    private fun Cursor.media(volume: String, kind: MediaKind, collectionUri: Uri): DeviceMedia {
        fun string(column: String): String? = getColumnIndex(column).let { if (it >= 0 && !isNull(it)) getString(it) else null }
        fun number(column: String): Long? = getColumnIndex(column).let { if (it >= 0 && !isNull(it)) getLong(it) else null }
        val id = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
        val bucket = string(MediaStore.Images.ImageColumns.BUCKET_ID) ?: "unknown"
        val modified = number(MediaStore.MediaColumns.DATE_MODIFIED)?.takeIf { it > 0 }
        val added = number(MediaStore.MediaColumns.DATE_ADDED)?.takeIf { it > 0 }
        val taken = number(MediaStore.Images.ImageColumns.DATE_TAKEN)?.takeIf { it > 0 }
        return DeviceMedia(
            id = id, volume = volume, kind = kind, sourceRef = ContentUris.withAppendedId(collectionUri, id).toString(),
            albumId = "$volume:$bucket", albumName = string(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME)?.takeIf { it.isNotBlank() }
                ?: string(MediaStore.MediaColumns.RELATIVE_PATH)?.trim('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: context.getString(com.hea.cli.mobile.shared.R.string.hea_media_root_album),
            name = string(MediaStore.MediaColumns.DISPLAY_NAME) ?: "media-$id",
            mimeType = string(MediaStore.MediaColumns.MIME_TYPE), sizeBytes = number(MediaStore.MediaColumns.SIZE),
            modifiedEpochSeconds = modified, takenAtEpochMillis = taken, addedEpochSeconds = added,
            uploadTime = selectMediaUploadTime(taken, added, modified, useTakenAt = Build.VERSION.SDK_INT >= 29),
        )
    }

    private fun checkCancellation() {
        readCancellation.get()?.throwIfCanceled()
        if (Thread.currentThread().isInterrupted) throw CancellationException("media operation interrupted")
    }
}

class AndroidLocalMediaInteractions(
    private val library: AndroidPhotoLibrary,
    private val requestPermission: suspend () -> Unit,
    private val checkOpen: () -> Unit = {},
) : LocalMediaInteractions {
    override suspend fun accessState(): MediaAccessState {
        checkOpen()
        return when (library.permissionState()) {
        PhotoAccessState.FULL -> MediaAccessState.FULL
        PhotoAccessState.SELECTED -> MediaAccessState.SELECTED
        PhotoAccessState.LEGACY -> MediaAccessState.LEGACY
        PhotoAccessState.DENIED -> MediaAccessState.DENIED
        }
    }

    override suspend fun requestAccess(): MediaAccessState {
        checkOpen()
        requestPermission()
        library.logPermissionState()
        return accessState()
    }

    override suspend fun listAlbums(): List<LocalAlbum> = library.read {
        checkOpen()
        library.albums().map {
        LocalAlbum(it.id, it.name, Math.toIntExact(it.images), Math.toIntExact(it.videos))
        }
    }

    override suspend fun listMedia(albumId: String, page: Int, pageSize: Int): List<LocalMedia> =
        library.read { checkOpen(); listMedia(albumId, page, pageSize) }
}

data class AndroidStorageRoots(val files: String, val noBackup: String, val cache: String, val temporary: String)

fun Context.mobileClientStorageRoots(): AndroidStorageRoots = AndroidStorageRoots(
    files = "${filesDir.absolutePath}/mobile-client",
    noBackup = "${noBackupFilesDir.absolutePath}/mobile-client",
    cache = "${cacheDir.absolutePath}/mobile-client",
    temporary = "${cacheDir.absolutePath}/mobile-client/tmp",
)
