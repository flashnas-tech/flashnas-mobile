@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.backup.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import platform.Photos.*
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.CredentialRef
import kotlin.coroutines.resume
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** PhotoKit IO only. Decisions and task identity are made by the common planner. */
internal class AppleBackupPhotos(private val root:String, private val scope: AccountScope):BackupSourceReader {
    // A dedicated non-synchronizing device-only Keychain service, separate from login credentials.
    // photo() serializes materialization. A second engine may win SecItemAdd, so read its value.
    private var cachedBackupId: String? = null
    private suspend fun backupId(): String {
        cachedBackupId?.let { return it }
        val store = AppleCredentialStore(".photoBackup.v1")
        val ref = CredentialRef("source")
        var id = store.read(scope, ref)
        if (id == null) {
            try { store.put(scope, ref, "photo-v1-" + uuid()) }
            catch (error: ClientException) { if (error.code != "credential_storage_failed") throw error }
            id = store.read(scope, ref)
        }
        val confirmed = id?.takeIf { it.startsWith("photo-v1-") && it.length == 45 }
            ?: fail("device_identity_missing")
        cachedBackupId = confirmed
        return confirmed
    }

    override fun hasCompleteVisibility() = PHPhotoLibrary.authorizationStatusForAccessLevel(PHAccessLevelReadWrite) == PHAuthorizationStatusAuthorized
    private val materialization=Mutex()
    private val readers=mutableMapOf<String,Int>()
    private val published=mutableSetOf<String>()
    data class Photo(val item:BackupItem,val file:String,val album:JsonObject,val metadata:JsonObject)
    private fun parts(ref:ContentRef):List<String> = Json.parseToJsonElement(ref.id).jsonArray.map {it.jsonPrimitive.content}.also {require(it.size==2)}
    fun belongsToAlbum(ref: ContentRef, albums: Set<String>): Boolean =
        runCatching { parts(ref).first() in albums }.getOrDefault(false)
    fun source(album:String,asset:String)=ContentRef(JsonArray(listOf(JsonPrimitive(album),JsonPrimitive(asset))).toString())
    private fun asset(id:String)=PHAsset.fetchAssetsWithLocalIdentifiers(listOf(id),null).firstObject as? PHAsset ?: fail("library_changed")
    private fun collection(id:String)=PHAssetCollection.fetchAssetCollectionsWithLocalIdentifiers(listOf(id),null).firstObject as? PHAssetCollection ?: fail("library_changed")
    companion object {
        fun hasOriginal(ref: ContentRef, expected: String): Boolean {
            if (IosPhotoBrowser.access() !in setOf("full", "limited")) return false
            val ids = Json.parseToJsonElement(ref.id).jsonArray
            require(ids.size == 2)
            val item = PHAsset.fetchAssetsWithLocalIdentifiers(listOf(ids.last().jsonPrimitive.content), null).firstObject as? PHAsset
            return item != null && revision(item) == expected
        }
        private fun revision(a:PHAsset)="${a.localIdentifier}:${a.modificationDate?.timeIntervalSince1970}:${a.pixelWidth}:${a.pixelHeight}:${a.duration}"
    }
    suspend fun photo(ref:ContentRef,expected:String?=null,materialize:Boolean=false):Photo = materialization.withLock { withContext(Dispatchers.Default) {
        IosPhotoBrowser.requireAccess()
        val (albumId,assetId)=parts(ref);val album=collection(albumId);val a=asset(assetId);val version=revision(a)
        if(expected!=null && version!=expected) fail("upload_source_changed")
        // Never silently turn a Live Photo into a still image.
        val live = a.mediaSubtypes and PHAssetMediaSubtypePhotoLive != 0uL
        val resources=PHAssetResource.assetResourcesForAsset(a).filterIsInstance<PHAssetResource>()
        val resource=resources.firstOrNull {it.type==if(a.mediaType==PHAssetMediaTypeVideo) PHAssetResourceTypeVideo else PHAssetResourceTypePhoto} ?: fail("media_unavailable")
        val name=resource.originalFilename
        val key=sha256((ref.id+version).encodeToByteArray());AppleIO.mkdir(root)
        val file="$root/$key"
        val manifest="$root/$key.plist"
        val knownSize=(AppleIO.readPlist(manifest)?.get("size") as? NSNumber)?.longLongValue
        if(!AppleIO.regular(file) && (materialize || live || knownSize==null)) {
            val temporary="$file.partial-${uuid()}"
            try {
                exportResource(resource, temporary)
                if (live) {
                    val video = resources.firstOrNull { it.type == PHAssetResourceTypePairedVideo }
                        ?: fail("media_unavailable")
                    appendPairedVideo(temporary, video)
                }
                currentCoroutineContext().ensureActive()
                if(revision(asset(assetId))!=version) fail("upload_source_changed")
                AppleIO.move(temporary,file)
                AppleIO.writePlist(manifest,mapOf("size" to AppleIO.size(file)))
            } finally {runCatching {AppleIO.remove(temporary)}}
        }
        val motion = if (live) inspectAppleMotionFile(file, true) ?: fail("motion_photo_invalid") else null
        val captured=a.creationDate?.let {(it.timeIntervalSince1970*1000).toLong()}
        val modified=a.modificationDate?.let {(it.timeIntervalSince1970*1000).toLong()}
        val item=BackupItem(ref,version,name,if(AppleIO.regular(file)) AppleIO.size(file) else requireNotNull(knownSize),sourceTime=captured?.let {FileTime(it,FileTimeOrigin.CAPTURED)})
        val source=SourceAlbum(backupId(),"ios",albumId,album.localizedTitle ?: "Photos").json()
        val metadata=buildJsonObject {
            modified?.let {put("modifiedAt",it)}
            put("fileMetadata",buildJsonObject {
                put("observedAt",nowMillis());put("media",buildJsonObject {
                    motion?.let {
                        put("isMotionPhoto", true)
                        put("motionPhoto", fields("videoOffset" to it.videoOffset, "videoLength" to it.videoBytes,
                            "videoMimeType" to "video/quicktime"))
                    }
                    captured?.let {put("capturedAt",it)};put("width",a.pixelWidth.toLong());put("height",a.pixelHeight.toLong())
                })
            })
        }
        Photo(item,file,source,metadata)
    } }
    private suspend fun exportResource(resource: PHAssetResource, temporary: String) {
        val error = suspendCancellableCoroutine<NSError?> { continuation ->
            val options = PHAssetResourceRequestOptions().apply { networkAccessAllowed = true }
            PHAssetResourceManager.defaultManager().writeDataForAssetResource(
                resource, NSURL.fileURLWithPath(temporary), options
            ) { result ->
                if (continuation.isActive) continuation.resume(result)
                else runCatching { AppleIO.remove(temporary) }
            }
        }
        if (error != null) fail("media_unavailable")
    }

    private suspend fun appendPairedVideo(image: String, video: PHAssetResource) {
        val movie = "$image.mov"
        try {
            exportResource(video, movie)
            val imageBytes = AppleIO.size(image)
            val videoBytes = AppleIO.size(movie)
            val head = AppleIO.openRead(image).let { f ->
                try { AppleIO.read(f, 12) } finally { AppleIO.close(f) }
            }
            val jpeg = head.size >= 2 && head[0] == 0xff.toByte() && head[1] == 0xd8.toByte()
            val out = NSFileHandle.fileHandleForWritingAtPath(image) ?: fail("storage_write_failed")
            try {
                AppleIO.seek(out, imageBytes)
                if (!jpeg) {
                    if (head.size < 12 || head.decodeToString(4, 8) != "ftyp") fail("backup_live_photo_unsupported")
                    val extended = videoBytes > 0xffffffffL - 8
                    val header = ByteArray(if (extended) 16 else 8)
                    fun writeSize(value: Long, start: Int, length: Int) {
                        for (i in 0 until length) header[start + length - 1 - i] = (value ushr (8 * i)).toByte()
                    }
                    writeSize(if (extended) 1 else videoBytes + 8, 0, 4)
                    "mpvd".encodeToByteArray().copyInto(header, 4)
                    if (extended) writeSize(videoBytes + 16, 8, 8)
                    AppleIO.write(out, header)
                }
                val input = AppleIO.openRead(movie)
                try {
                    var remaining = videoBytes
                    while (remaining > 0) {
                        currentCoroutineContext().ensureActive()
                        val bytes = AppleIO.read(input, minOf(remaining, 65536L).toInt())
                        if (bytes.isEmpty()) fail("storage_read_failed")
                        AppleIO.write(out, bytes)
                        remaining -= bytes.size
                    }
                } finally { AppleIO.close(input) }
            } finally { AppleIO.close(out) }
            val parts = inspectAppleMotionFile(image, true) ?: fail("motion_photo_invalid")
            if (parts.videoBytes != videoBytes || parts.videoOffset != AppleIO.size(image) - videoBytes)
                fail("motion_photo_invalid")
        } finally { AppleIO.remove(movie) }
    }
    suspend fun retain(ref:ContentRef,version:String)=materialization.withLock {
        val key=sha256((ref.id+version).encodeToByteArray());readers[key]=(readers[key] ?: 0)+1
    }
    suspend fun release(ref:ContentRef,version:String,completed:Boolean)=withContext(NonCancellable+Dispatchers.Default) {materialization.withLock {
        val key=sha256((ref.id+version).encodeToByteArray())
        if(completed) published+=key
        val count=(readers[key] ?: 1)-1
        if(count>0) {readers[key]=count;return@withLock}
        readers.remove(key)
        val file="$root/$key"
        if(key in published && AppleIO.regular(file)) {
            AppleIO.writePlist("$file.plist",mapOf("size" to AppleIO.size(file)))
            AppleIO.remove(file);published.remove(key)
        }
    }}
    suspend fun searchSiblings(current: ContentRef, matches: suspend (Long, suspend () -> String) -> Boolean) {
        // A private scratch file avoids modifying a different task's materialization or reader count.
        val scratch = "$root/probe-" + uuid()
        val reader = AppleBackupPhotos(scratch, scope)
        try {
            reader.searchBackupSiblings(parts(current).first(), current) { item ->
                val photo = reader.photo(item.source, item.revision, materialize = true)
                try {
                    matches(requireNotNull(photo.item.sizeBytes)) { sha256File(photo.file) }
                } finally { AppleIO.remove(photo.file) }
            }
        } finally { AppleIO.remove(scratch) }
    }

    private val snapshots = mutableMapOf<String, PHFetchResult>()
    override suspend fun scan(source:BackupSource,page:PageRequest):Outcome<BackupScanPage> = try {
        val album=(source as? BackupSource.MediaAlbum)?.albumId ?: fail("invalid_source")
        require(page.perPage==100)
        val batch = withContext(Dispatchers.Default) {
            IosPhotoBrowser.requireAccess()
            val fetched = if(page.page == 1) PHAsset.fetchAssetsInAssetCollection(collection(album), null).also { snapshots[album]=it }
                else snapshots[album] ?: fail("backup_snapshot_missing")
            val start = minOf((page.page.toLong()-1)*page.perPage, fetched.count.toLong())
            val end = minOf(start+page.perPage, fetched.count.toLong())
            val values = (start until end).map { index ->
                currentCoroutineContext().ensureActive()
                val a = fetched.objectAtIndex(index.toULong()) as PHAsset
                val resource = PHAssetResource.assetResourcesForAsset(a).filterIsInstance<PHAssetResource>().firstOrNull {
                    it.type == if(a.mediaType == PHAssetMediaTypeVideo) PHAssetResourceTypeVideo else PHAssetResourceTypePhoto
                } ?: fail("media_unavailable")
                BackupItem(this@AppleBackupPhotos.source(album,a.localIdentifier),revision(a),resource.originalFilename,null)
            }
            if(end == fetched.count.toLong()) snapshots.remove(album)
            BackupScanPage(values, if(end < fetched.count.toLong()) PageRequest(page.page+1,page.perPage) else null)
        }
        Outcome.Success(batch)
    } catch(e:CancellationException) {throw e} catch(e:ClientException) {Outcome.Failure(ProtocolFailure.Remote(e.code))}
}
