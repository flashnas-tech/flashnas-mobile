package com.hea.cli.mobile.media

import android.content.Context
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import com.hea.cli.fs.ContentRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/** Read original provider facts before staging. Never substitute work-file timestamps. */
class AndroidUploadMetadata(
    context: Context,
    private val motionPhotos: MotionPhotoCodec? = null,
    private val backupScope: com.hea.cli.common.scope.AccountScope,
) {
    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    data class Snapshot(val metadata: JSONObject, val album: JSONObject?,
        val captureTimeEvidence: Map<String, String> = emptyMap())

    suspend fun read(ref: ContentRef, fileName: String, observedAt: Long, knownMotion: com.hea.cli.protocol.filecenter.MotionPhotoMetadata? = null,
        includeBackupAlbum: Boolean = false): Snapshot = withContext(Dispatchers.IO) {
        val uri = com.hea.cli.mobile.storage.originalMediaUri(context, Uri.parse(ref.id))
        val columns = mutableMapOf<String, String>()
        if (uri.scheme == "content") runCatching {
            resolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) for (key in listOf("date_added", "date_modified", "datetaken", "bucket_id", "bucket_display_name", "relative_path", "volume_name", "width", "height", "orientation", "duration", "mime_type", "last_modified")) {
                    val i = c.getColumnIndex(key)
                    if (i >= 0 && !c.isNull(i)) columns[key] = c.getString(i)
                }
            }
        }
        fun millis(key: String, seconds: Boolean = false): Long? = columns[key]?.toLongOrNull()?.takeIf { it > 0 && (!seconds || it <= Long.MAX_VALUE / 1000) }?.let { if(seconds) it * 1000 else it }
        val modified = millis("date_modified", true) ?: millis("last_modified") ?: if (uri.scheme == "file") java.io.File(requireNotNull(uri.path)).lastModified().takeIf { it > 0 } else null
        var taken = millis("datetaken")
        var captureTimeEvidence: Map<String, String> = emptyMap()
        val added = millis("date_added", true)
        val mime = columns["mime_type"] ?: runCatching { resolver.getType(uri) }.getOrNull()
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase())
        val visual = mime?.startsWith("image/") == true || mime?.startsWith("video/") == true
        val media = JSONObject()
        val tags = JSONObject()
        columns.forEach { (key, value) -> tags.put("mediastore:$key", value.take(4096)) }
        if (mime?.startsWith("image/") == true) {
            runCatching {
                resolver.openInputStream(uri)?.use { input ->
                    val exif = ExifInterface(input)
                    // Documented public tags; no reflection or embedded thumbnail payloads.
                    for (key in EXIF_TAGS) exif.getAttribute(key)?.takeIf { it.length <= 4096 }?.let { tags.put("exif:$key", it) }
                    val normalized = JSONObject()
                    for ((tag, field) in mapOf("Make" to "cameraMake", "Model" to "cameraModel", "LensMake" to "lensMake", "LensModel" to "lensModel"))
                        exif.getAttribute(tag)?.let { normalized.put(field, it) }
                    for ((tag, field) in mapOf("FNumber" to "fNumber", "FocalLength" to "focalLengthMm")) {
                        val v = exif.getAttributeDouble(tag, Double.NaN)
                        if (v.isFinite() && v > 0) normalized.put(field, v)
                    }
                    exif.getAttributeInt("PhotographicSensitivity", 0).takeIf { it > 0 }?.let { normalized.put("iso", it) }
                    exif.getAttributeInt("Orientation", 0).takeIf { it in 1..8 }?.let { normalized.put("orientation", it) }
                    exif.getAttribute("ExposureTime")?.let { raw ->
                        val parts = raw.split('/')
                        if (parts.size == 2) {
                            val n = parts[0].toLongOrNull(); val d = parts[1].toLongOrNull()
                            if(n != null && d != null && n in 0..4294967295L && d in 1..4294967295L)
                                normalized.put("exposureSeconds", JSONObject().put("numerator", n).put("denominator", d))
                        }
                    }
                    val timeTags = PhotoCaptureTime.exifTags
                        .mapNotNull { key -> exif.getAttribute(key)?.takeIf { it.length <= 4096 }?.let { key to it } }.toMap()
                    val capture = PhotoCaptureTime.resolve(timeTags, taken)
                    taken = capture.epochMillis
                    captureTimeEvidence = capture.evidence
                    ExifCaptureTime.fromTags(timeTags)?.let { exifTime ->
                        normalized.put("originalDatetimeText", exifTime.rawDate)
                        exifTime.utcOffsetMinutes?.let { normalized.put("utcOffsetMinutes", it) }
                    }
                    media.put("exif", normalized)
                    val width = exif.getAttributeInt("PixelXDimension", exif.getAttributeInt("ImageWidth", 0))
                    val height = exif.getAttributeInt("PixelYDimension", exif.getAttributeInt("ImageLength", 0))
                    if (width > 0 && height > 0) media.put("image", JSONObject().put("dimensions", JSONObject().put("width", width).put("height", height)))
                    val coords = FloatArray(2)
                    if (exif.getLatLong(coords)) {
                        val c = JSONObject().put("latitude", coords[0].toDouble()).put("longitude", coords[1].toDouble())
                        exif.getAltitude(Double.NaN).takeIf { it.isFinite() }?.let { c.put("altitudeMeters", it) }
                        media.put("location", JSONObject().put("coordinates", c))
                    }
                }
            }.onFailure { tags.put("android:exifStatus", "unavailable") }
        } else if (mime?.startsWith("video/") == true) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                fun raw(key: Int) = retriever.extractMetadata(key)
                val video = JSONObject()
                val width = raw(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                val height = raw(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                if (width != null && height != null && width > 0 && height > 0) video.put("dimensions", JSONObject().put("width", width).put("height", height))
                raw(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it >= 0 }?.let { video.put("durationMs", it) }
                raw(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.takeIf { it >= 0 }?.let { video.put("bitRate", it) }
                raw(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()?.let { video.put("rotationDegrees", it) }
                raw(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it < 10000 }?.let {
                    video.put("frameRate", JSONObject().put("numerator", (it * 1000).toLong()).put("denominator", 1000))
                }
                raw(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { rawDate ->
                    tags.put("android:videoDate", rawDate.take(4096))
                    val date = runCatching { SimpleDateFormat("yyyyMMdd'T'HHmmss.SSSX", Locale.US).apply { isLenient = false }.parse(rawDate)?.time }.getOrNull()
                    if (date != null && date > 0) taken = date
                }
                for ((key, label) in mapOf(MediaMetadataRetriever.METADATA_KEY_MIMETYPE to "mime", MediaMetadataRetriever.METADATA_KEY_LOCATION to "location", MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD to "colorStandard", MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER to "colorTransfer"))
                    raw(key)?.let { tags.put("android:$label", it.take(4096)) }
                media.put("video", video)
            } catch (_: Exception) { tags.put("android:videoMetadataStatus", "unavailable") }
            finally { runCatching { retriever.release() } }
        }
        if (mime?.startsWith("image/") == true && !media.has("image")) {
            var width = columns["width"]?.toIntOrNull() ?: 0
            var height = columns["height"]?.toIntOrNull() ?: 0
            if (width <= 0 || height <= 0) runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                width = bounds.outWidth; height = bounds.outHeight
            }
            if (width > 0 && height > 0) media.put("image", JSONObject().put("dimensions", JSONObject().put("width", width).put("height", height)))
        }
        if (visual) {
            val local = modified?.let { com.hea.cli.protocol.filecenter.FileTime(it, com.hea.cli.protocol.filecenter.FileTimeOrigin.FILE_MODIFIED) }
                ?: added?.let { com.hea.cli.protocol.filecenter.FileTime(it, com.hea.cli.protocol.filecenter.FileTimeOrigin.MEDIA_ADDED) }
            if(taken != null || local != null) {
                media.put("capturedAt", MediaTime.resolve(taken, local).capturedAt)
                if (captureTimeEvidence.isNotEmpty() && taken == null) {
                    captureTimeEvidence = captureTimeEvidence + ("source" to
                        if (modified != null) "source:modifiedAt" else "android:date_added")
                }
            }
        }
        // Contract limits are UTF-8 bytes. Reject excess raw tags locally, retaining normalized facts.
        var tagBytes = 0
        val iterator = tags.keys()
        val rejected = mutableListOf<String>()
        while(iterator.hasNext()) {
            val key = iterator.next(); val value = tags.getString(key)
            val count = key.toByteArray(Charsets.UTF_8).size + value.toByteArray(Charsets.UTF_8).size
            if(value.toByteArray(Charsets.UTF_8).size > 4096 || tagBytes + count > 65536) rejected.add(key)
            else tagBytes += count
        }
        rejected.forEach(tags::remove)
        media.put("tags", tags)
        val facts = JSONObject().put("observedAt", observedAt)
        if (mime != null) facts.put("format", JSONObject().put("mimeType", mime).put("extension", fileName.substringAfterLast('.', "").lowercase())
            .put("category", if (mime.startsWith("image/")) "image" else if(mime.startsWith("video/")) "video" else "other"))
        if (visual) facts.put("media", media)
        if (knownMotion != null) {
            facts.putMotionPhoto(knownMotion)
        } else if (mime?.startsWith("image/") == true && motionPhotos != null) {
            when (val detected = motionPhotos.inspect(ref)) {
                is com.hea.cli.protocol.common.Outcome.Success -> detected.value?.let { facts.putMotionPhoto(it) }
                is com.hea.cli.protocol.common.Outcome.Failure -> Unit // unknown stays unknown; no invented flag
            }
        }
        val metadata = JSONObject().put("fileMetadata", facts)
        modified?.let { metadata.put("modifiedAt", it) }
        val album = if (!includeBackupAlbum) null else columns["bucket_id"]?.let { bucket -> sourceAlbum(
            columns["volume_name"] ?: uri.pathSegments.firstOrNull() ?: "external", bucket,
            columns["bucket_display_name"] ?: "Photos", columns["relative_path"])
        }
        Snapshot(metadata, album, captureTimeEvidence)
    }
    suspend fun album(ref: ContentRef): JSONObject? = withContext(Dispatchers.IO) {
        val uri = com.hea.cli.mobile.storage.originalMediaUri(context, Uri.parse(ref.id))
        if (uri.scheme != "content") return@withContext null
        resolver.query(uri, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            fun value(key: String): String? = c.getColumnIndex(key).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
            val bucket = value("bucket_id") ?: return@use null
            sourceAlbum(value("volume_name") ?: uri.pathSegments.firstOrNull() ?: "external", bucket,
                value("bucket_display_name") ?: "Photos", value("relative_path"))
        }
    }
    // Scope the system value before it leaves the device. Never fall back to an installation UUID.
    private val backupId by lazy {
        val raw = android.provider.Settings.Secure.getString(resolver, android.provider.Settings.Secure.ANDROID_ID)
        androidBackupId(raw, backupScope)
    }
    private fun sourceAlbum(volume: String, bucket: String, name: String, path: String?) = JSONObject(
        com.hea.cli.mobile.client.SourceAlbum.android(backupId, volume, bucket, name, path).json().toString())
    companion object {
        private val EXIF_TAGS = listOf("ExifVersion", "FlashpixVersion", "UserComment", "ComponentsConfiguration", "CompressedBitsPerPixel", "FileSource", "SceneType", "CustomRendered", "ExposureMode", "DeviceSettingDescription", "GPSVersionID", "GPSStatus", "GPSMeasureMode", "GPSDOP", "GPSTrackRef", "GPSTrack", "GPSMapDatum", "GPSDestLatitudeRef", "GPSDestLatitude", "GPSDestLongitudeRef", "GPSDestLongitude", "GPSDestBearingRef", "GPSDestBearing", "GPSDestDistanceRef", "GPSDestDistance", "GPSDifferential", "Make", "Model", "Software", "Artist", "Copyright", "ImageDescription", "DateTime", "DateTimeOriginal", "DateTimeDigitized", "OffsetTime", "OffsetTimeOriginal", "OffsetTimeDigitized", "SubSecTime", "SubSecTimeOriginal", "SubSecTimeDigitized", "Orientation", "ImageWidth", "ImageLength", "PixelXDimension", "PixelYDimension", "BitsPerSample", "Compression", "PhotometricInterpretation", "SamplesPerPixel", "XResolution", "YResolution", "ResolutionUnit", "YCbCrPositioning", "ExposureTime", "FNumber", "ExposureProgram", "PhotographicSensitivity", "SensitivityType", "StandardOutputSensitivity", "RecommendedExposureIndex", "ISOSpeed", "ShutterSpeedValue", "ApertureValue", "BrightnessValue", "ExposureBiasValue", "MaxApertureValue", "SubjectDistance", "MeteringMode", "LightSource", "Flash", "FocalLength", "ColorSpace", "WhiteBalance", "DigitalZoomRatio", "FocalLengthIn35mmFilm", "SceneCaptureType", "GainControl", "Contrast", "Saturation", "Sharpness", "SubjectDistanceRange", "LensSpecification", "LensMake", "LensModel", "LensSerialNumber", "CameraOwnerName", "BodySerialNumber", "ImageUniqueID", "GPSLatitudeRef", "GPSLatitude", "GPSLongitudeRef", "GPSLongitude", "GPSAltitudeRef", "GPSAltitude", "GPSTimeStamp", "GPSDateStamp", "GPSSpeedRef", "GPSSpeed", "GPSImgDirectionRef", "GPSImgDirection", "GPSProcessingMethod", "GPSAreaInformation", "GPSHPositioningError")
    }
}

internal fun androidBackupId(raw: String?, scope: com.hea.cli.common.scope.AccountScope): String {
    if (raw == null || !raw.matches(Regex("[0-9a-fA-F]{1,16}")) || raw.all { it == '0' } ||
        raw.equals("9774d56d682e549c", ignoreCase = true)) throw java.io.IOException("device_identity_missing")
    val input = com.hea.cli.mobile.backup.backupIdentity(
        "FlashNAS.photoBackup.v1", raw.lowercase(), scope.server.deviceId, scope.userId
    )
    return "photo-v1-" + java.security.MessageDigest.getInstance("SHA-256").digest(input.encodeToByteArray())
        .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
}
