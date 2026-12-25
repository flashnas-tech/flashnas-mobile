package com.hea.cli.mobile.media

import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.*
import java.util.UUID

/** JPEG APP1 XMP + MP4 trailer; HEIC UUID XMP + top-level mpvd. Buffers stay <=64KiB. */
class AndroidMotionPhotoCodec(private val content: AndroidContentAccess, private val checkOpen: () -> Unit) : MotionPhotoCodec {
    private data class Range(val format: MotionPhotoImageFormat, val imageEnd: Long, val videoStart: Long, val videoEnd: Long)
    override suspend fun inspect(merged: ContentRef): Outcome<MotionPhotoMetadata?> = androidIo {
        checkOpen()
        staged(merged) { file -> inspectFile(file)?.let { metadata(it, file.length()) } }
    }
    override suspend fun prepareUpload(source: MotionPhotoSource, outputFileName: String): Outcome<MotionPhotoArtifact> = androidIo {
        checkOpen(); require(outputFileName.isNotBlank() && '/' !in outputFileName && '\\' !in outputFileName)
        val destination = work("merged")
        try {
            staged(source.image.content) { image ->
                if (source.video == null) {
                    val range = inspectFile(image) ?: throw IOException("embedded motion metadata unavailable")
                    copyRange(image, destination, 0, image.length())
                    MotionPhotoArtifact(content.reference(destination), outputFileName, metadata(range, image.length()), source.image.sourceRevision)
                } else staged(source.video.content) { video ->
                    validateVideo(video, 0, video.length())
                    val format = detectImage(image) ?: throw IOException("unsupported motion image")
                    when (format) {
                        MotionPhotoImageFormat.JPEG -> mergeJpeg(image, video, destination)
                        MotionPhotoImageFormat.HEIC -> mergeHeic(image, video, destination)
                    }
                    val range = inspectFile(destination) ?: throw IOException("merged artifact validation failed")
                    MotionPhotoArtifact(content.reference(destination), outputFileName, metadata(range, destination.length()), source.image.sourceRevision, source.video.sourceRevision)
                }
            }
        } catch (error: Exception) { destination.delete(); throw error }
    }
    override suspend fun split(artifact: MotionPhotoArtifact): Outcome<MotionPhotoParts> = androidIo {
        checkOpen()
        staged(artifact.merged) { source ->
            val range = inspectFile(source) ?: throw IOException("motion payload invalid")
            val image = work(if (range.format == MotionPhotoImageFormat.JPEG) "jpg" else "heic")
            val video = work("mp4")
            try {
                if (range.format == MotionPhotoImageFormat.JPEG) stripJpeg(source, image, range.imageEnd)
                else { copyRange(source, image, 0, range.imageEnd); removeHeicMotionXmp(image) }
                copyRange(source, video, range.videoStart, range.videoEnd - range.videoStart)
                MotionPhotoParts(MotionPhotoPartRef(MotionPhotoPart.PRIMARY_IMAGE, content.reference(image), if (range.format == MotionPhotoImageFormat.JPEG) "image/jpeg" else "image/heic", image.length()),
                    MotionPhotoPartRef(MotionPhotoPart.MOTION_VIDEO, content.reference(video), "video/mp4", video.length()))
            } catch (error: Exception) { image.delete(); video.delete(); throw error }
        }
    }
    private fun work(extension: String) = File(content.locations.mediaWork.value, UUID.randomUUID().toString() + "." + extension)
    private suspend fun <T> staged(ref: ContentRef, block: suspend (File) -> T): T {
        content.privateFile(ref)?.let { if (!it.isFile) throw FileNotFoundException(); return content.lease(ref).use { _ -> block(it) } }
        val file = work("source")
        try {
            content.openStream(ref, requireOriginal = true).use { input -> FileOutputStream(file).use { output -> stream(input, output); output.fd.sync() } }
            return block(file)
        } finally { file.delete() }
    }
    private fun detectImage(file: File): MotionPhotoImageFormat? = RandomAccessFile(file, "r").use {
        if (it.length() < 12) return@use null
        if (it.readUnsignedShort() == 0xffd8) MotionPhotoImageFormat.JPEG else {
            val header = box(it, 0)
            if (header.type != "ftyp" || header.end - header.payload < 8) return@use null
            it.seek(header.payload)
            val brand = ByteArray(4); it.readFully(brand)
            val accepted = setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1")
            var recognized = brand.toString(Charsets.US_ASCII) in accepted
            it.skipBytes(4)
            while (it.filePointer + 4 <= header.end) {
                it.readFully(brand); recognized = recognized || brand.toString(Charsets.US_ASCII) in accepted
            }
            if (recognized) MotionPhotoImageFormat.HEIC else null
        }
    }
    private suspend fun inspectFile(file: File): Range? {
        return when (detectImage(file)) {
            null -> null
            MotionPhotoImageFormat.JPEG -> RandomAccessFile(file, "r").use { input ->
                input.seek(2)
                var length: Long? = null
                var metadataBytes = 0
                var imageEnd: Long? = null
                while (input.filePointer < input.length()) {
                    currentCoroutineContext().ensureActive()
                    require(input.readUnsignedByte() == 0xff)
                    var marker = input.readUnsignedByte(); while (marker == 0xff) marker = input.readUnsignedByte()
                    if (marker == 0xd9) {
                        imageEnd = input.filePointer
                        break
                    }
                    require(marker !in setOf(0x00, 0xd8))
                    if (marker in 0xd0..0xd7 || marker == 0x01) continue
                    val segmentSize = input.readUnsignedShort()
                    require(segmentSize >= 2 && input.filePointer + segmentSize - 2 <= input.length())
                    val size = segmentSize - 2
                    if (marker == 0xda) {
                        // The JPEG image ends at the first real EOI in the
                        // entropy-coded scan. A legal Motion Photo may place
                        // padding between that EOI and the MP4 trailer, so
                        // do not derive imageEnd from MicroVideoOffset.
                        input.seek(input.filePointer + size)
                        imageEnd = scanJpegImageEnd(input)
                        break
                    }
                    if (marker == 0xe1) {
                        metadataBytes += size; require(metadataBytes <= 4 * 1024 * 1024)
                        val data = ByteArray(size); input.readFully(data)
                        val text = data.toString(Charsets.UTF_8)
                        val found = motionLength(text)
                        if (found != null) { if (length != null && found != length) throw IOException("conflicting motion offsets"); length = found }
                    } else input.seek(input.filePointer + size)
                }
                val end = imageEnd ?: return@use null
                val count = length
                if (count != null) {
                    require(count > 0 && count < file.length())
                    val start = file.length() - count
                    require(end <= start) { "motion video overlaps JPEG image" }
                    val videoEnd = movieEnd(input, start, file.length()) ?: return@use null
                    Range(MotionPhotoImageFormat.JPEG, end, start, videoEnd)
                } else findEmbeddedVideo(file, end)
            }
            MotionPhotoImageFormat.HEIC -> RandomAccessFile(file, "r").use { input ->
                var offset = 0L
                var result: Range? = null
                while (offset < input.length()) {
                    currentCoroutineContext().ensureActive()
                    val box = box(input, offset)
                    if (box.type == "mpvd") {
                        require(result == null && box.end == input.length()) { "ambiguous motion container" }
                        validateVideo(file, box.payload, box.end - box.payload)
                        result = Range(MotionPhotoImageFormat.HEIC, offset, box.payload, box.end)
                    }
                    offset = box.end
                }
                result
            }
        }
    }
    /** Find the actual JPEG EOI while respecting byte stuffing and restart markers. */
    private suspend fun scanJpegImageEnd(input: RandomAccessFile): Long {
        // The source is a leased private snapshot. Read its bound once, not via
        // a native length()/fstat call for every entropy-coded byte.
        val limit = input.length()
        val context = currentCoroutineContext()
        val buffer = ByteArray(IO_BUFFER_BYTES)
        var next = 0; var count = 0; var position = input.filePointer
        fun byte(): Int {
            if (position >= limit) throw EOFException("JPEG EOI not found")
            if (next == count) {
                context.ensureActive(); checkOpen()
                count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - position).toInt()); next = 0
                if (count < 0) throw EOFException("JPEG EOI not found")
            }
            position++; return buffer[next++].toInt() and 255
        }
        while (position < limit) {
            if (byte() != 0xff) continue
            var marker = byte(); while (marker == 0xff) marker = byte()
            when (marker) {
                0x00 -> Unit
                0xd9 -> return position
                in 0xd0..0xd7 -> Unit
                else -> if (marker != 0xd8 && marker != 0x01) {
                    val size = (byte() shl 8) or byte()
                    require(size >= 2 && size - 2 <= limit - position)
                    repeat(size - 2) { byte() }
                }
            }
        }
        throw EOFException("JPEG EOI not found")
    }
    /** Match the server's bounded MP4 box walk, excluding OEM trailers after a complete movie. */
    private fun movieEnd(input: RandomAccessFile, start: Long, limit: Long): Long? {
        var offset = start; var moov = false; var mdat = false; var boxes = 0
        while (offset < limit) {
            if (++boxes > MAX_VIDEO_BOXES) return null
            if (limit - offset < 8) return if (moov && mdat) offset else null
            input.seek(offset)
            val short = input.readInt().toLong() and 0xffffffffL
            val tagBytes = ByteArray(4); input.readFully(tagBytes)
            val tag = tagBytes.toString(Charsets.US_ASCII)
            val known = tag in VIDEO_BOXES
            if (offset == start && tag != "ftyp") return null
            if (!known) return if (moov && mdat) offset else null
            val header = if (short == 1L) 16L else 8L
            if (limit - offset < header) return null
            val size = when(short) { 0L -> limit - offset; 1L -> input.readLong(); else -> short }
            if (size < header || size > limit - offset) return null
            if (offset == start && size < header + 8) return null
            moov = moov || tag == "moov"; mdat = mdat || tag == "mdat"
            offset += size
        }
        return if (moov && mdat) offset else null
    }
    private suspend fun findEmbeddedVideo(file: File, imageEnd: Long): Range? = RandomAccessFile(file,"r").use { input ->
        var offset = maxOf(imageEnd, file.length() - EMBEDDED_SCAN_BYTES)
        val bytes = ByteArray(IO_BUFFER_BYTES + 7)
        var candidates = 0
        while (offset + 8 <= file.length()) {
            currentCoroutineContext().ensureActive(); checkOpen()
            input.seek(offset)
            val count = input.read(bytes)
            if (count < 8) break
            for (i in 4 until count - 3) {
                if (bytes[i] != 0x66.toByte() || bytes[i+1] != 0x74.toByte() || bytes[i+2] != 0x79.toByte() || bytes[i+3] != 0x70.toByte()) continue
                if (++candidates > MAX_VIDEO_CANDIDATES) return@use null
                val start = offset + i - 4
                val end = movieEnd(input,start,file.length()) ?: continue
                return@use Range(MotionPhotoImageFormat.JPEG,imageEnd,start,end)
            }
            offset += count - 7
        }
        null
    }
    private companion object {
        const val IO_BUFFER_BYTES = 64 * 1024
        const val EMBEDDED_SCAN_BYTES = 32L * 1024 * 1024
        const val MAX_VIDEO_BOXES = 4096
        const val MAX_VIDEO_CANDIDATES = 64
        val VIDEO_BOXES = setOf("ftyp","moov","mdat","free","skip","wide","uuid","meta","moof","mfra","sidx","styp","pdin","emsg","prft")
    }
    /** Namespace-aware attribute lookup is independent of XML attribute order/prefix. */
    private fun motionLength(packet: String): Long? {
        val prefix = "http://ns.adobe.com/xap/1.0/\u0000"
        if (!packet.startsWith(prefix)) return null
        val parser = android.util.Xml.newPullParser()
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(java.io.StringReader(packet.removePrefix(prefix)))
        var found: Long? = null
        while (true) {
            when (parser.nextToken()) {
                org.xmlpull.v1.XmlPullParser.END_DOCUMENT -> return found
                org.xmlpull.v1.XmlPullParser.DOCDECL -> throw IOException("XMP declarations are unsupported")
                org.xmlpull.v1.XmlPullParser.START_TAG -> {
                    var semantic: String? = null; var length: Long? = null
                    for (i in 0 until parser.attributeCount) {
                        val namespace = parser.getAttributeNamespace(i)
                        val name = parser.getAttributeName(i)
                        val value = parser.getAttributeValue(i)
                        val candidate = if (namespace == "http://ns.google.com/photos/1.0/camera/" && name == "MicroVideoOffset") value.toLongOrNull() else null
                        if (candidate != null) {
                            if (found != null && found != candidate) throw IOException("conflicting motion offsets")
                            found = candidate
                        }
                        if (namespace == "http://ns.google.com/photos/1.0/container/item/") {
                            if (name == "Semantic") semantic = value
                            if (name == "Length") length = value.toLongOrNull()
                        }
                    }
                    if (semantic == "MotionPhoto" && length != null) {
                        if (found != null && found != length) throw IOException("conflicting motion offsets")
                        found = length
                    }
                }
            }
        }
    }
    /** Turn the motion XMP UUID into a same-length free box; original iloc offsets stay valid. */
    private suspend fun removeHeicMotionXmp(image: File) {
        RandomAccessFile(image, "rw").use { input ->
            var offset = 0L
            val expected = byteArrayOf(0xbe.toByte(), 0x7a, 0xcf.toByte(), 0xcb.toByte(), 0x97.toByte(), 0xa9.toByte(), 0x42, 0xe8.toByte(), 0x9c.toByte(), 0x71, 0x99.toByte(), 0x94.toByte(), 0x91.toByte(), 0xe3.toByte(), 0xaf.toByte(), 0xac.toByte())
            while (offset < input.length()) {
                currentCoroutineContext().ensureActive()
                val box = box(input, offset)
                if (box.type == "uuid" && box.end - box.payload >= 16) {
                    val uuid = ByteArray(16); input.seek(box.payload); input.readFully(uuid)
                    if (uuid.contentEquals(expected)) {
                        input.seek(offset + 4); input.writeBytes("free")
                        input.seek(box.payload)
                        val zeroes = ByteArray(64 * 1024); var remaining = box.end - box.payload
                        while (remaining > 0) { currentCoroutineContext().ensureActive(); val count = minOf(remaining, zeroes.size.toLong()).toInt(); input.write(zeroes, 0, count); remaining -= count }
                    }
                }
                offset = box.end
            }
            input.fd.sync()
        }
    }
    private data class Box(val type: String, val payload: Long, val end: Long, val unbounded: Boolean)
    private fun box(input: RandomAccessFile, offset: Long): Box {
        require(offset + 8 <= input.length()); input.seek(offset)
        val size = input.readInt().toLong() and 0xffffffffL
        val bytes = ByteArray(4); input.readFully(bytes)
        val header = if (size == 1L) 16 else 8
        val actual = when (size) { 0L -> input.length() - offset; 1L -> input.readLong(); else -> size }
        require(actual >= header && actual <= input.length() - offset)
        return Box(bytes.toString(Charsets.US_ASCII), offset + header, offset + actual, size == 0L)
    }
    private fun validateVideo(file: File, start: Long, size: Long) {
        require(size >= 16 && start >= 0 && start <= file.length() - size)
        RandomAccessFile(file, "r").use { input ->
            require(movieEnd(input,start,start+size) == start+size) { "motion video is incomplete" }
        }
    }
    private suspend fun mergeJpeg(image: File, video: File, output: File) {
        // Re-merging an already embedded image must explicitly split first.
        RandomAccessFile(image, "r").use { it.seek(image.length() - 2); require(it.readUnsignedShort() == 0xffd9) { "embedded image must be split before merging" } }
        val xmp = ("http://ns.adobe.com/xap/1.0/\u0000" + xmp(video.length(), "image/jpeg", true)).toByteArray(Charsets.UTF_8)
        require(xmp.size + 2 <= 65535)
        val clean = work("jpg")
        try {
        stripJpeg(image, clean, image.length())
        RandomAccessFile(clean, "r").use { input ->
            require(input.readUnsignedShort() == 0xffd8)
            FileOutputStream(output).use { stream ->
                val data = DataOutputStream(stream)
                data.writeShort(0xffd8); data.writeShort(0xffe1); data.writeShort(xmp.size + 2); data.write(xmp)
                copyRandom(input, stream, clean.length() - 2)
                video.inputStream().use { this.stream(it, stream) }; stream.fd.sync()
            }
        }
        } finally { clean.delete() }
    }
    /** Remove only APP1 XMP packets containing old motion metadata; preserve EXIF/other packets. */
    private suspend fun stripJpeg(image: File, output: File, imageEnd: Long) {
        RandomAccessFile(image, "r").use { input -> FileOutputStream(output).use { stream ->
            val data = DataOutputStream(stream)
            require(input.readUnsignedShort() == 0xffd8); data.writeShort(0xffd8)
            while (input.filePointer < imageEnd) {
                currentCoroutineContext().ensureActive()
                val start = input.filePointer
                require(input.readUnsignedByte() == 0xff)
                var marker = input.readUnsignedByte(); while (marker == 0xff) marker = input.readUnsignedByte()
                if (marker == 0xda || marker == 0xd9) {
                    input.seek(start); copyRandom(input, stream, imageEnd - start); break
                }
                if (marker in 0xd0..0xd7 || marker == 0x01) { val end = input.filePointer; input.seek(start); copyRandom(input, stream, end - start); continue }
                val size = input.readUnsignedShort() - 2
                require(size >= 0 && input.filePointer + size <= imageEnd)
                val payload = ByteArray(size); input.readFully(payload)
                val end = input.filePointer
                val text = if (marker == 0xe1) payload.toString(Charsets.UTF_8) else ""
                val motion = text.startsWith("http://ns.adobe.com/xap/1.0/") &&
                    (text.contains("MotionPhoto") || text.contains("MicroVideo"))
                if (!motion) { input.seek(start); copyRandom(input, stream, end - start) }
                input.seek(end)
            }
            stream.fd.sync()
        } }
    }
    private suspend fun mergeHeic(image: File, video: File, output: File) {
        require(inspectFile(image) == null)
        val xml = xmp(video.length(), "image/heic", false).toByteArray(Charsets.UTF_8)
        // Append UUID instead of inserting before mdat: all original iloc offsets stay valid.
        RandomAccessFile(image, "r").use { input -> FileOutputStream(output).use { stream ->
            var offset = 0L
            while (offset < image.length()) {
                currentCoroutineContext().ensureActive()
                val box = box(input, offset)
                input.seek(offset)
                if (box.unbounded) {
                    val size = box.end - offset; require(size <= 0xffffffffL) { "unbounded HEIC box too large" }
                    DataOutputStream(stream).writeInt(size.toInt()); input.seek(offset + 4)
                    copyRandom(input, stream, size - 4)
                } else copyRandom(input, stream, box.end - offset)
                offset = box.end
            }
            val data = DataOutputStream(stream)
            data.writeInt(24 + xml.size); data.writeBytes("uuid"); data.write(byteArrayOf(0xbe.toByte(), 0x7a, 0xcf.toByte(), 0xcb.toByte(), 0x97.toByte(), 0xa9.toByte(), 0x42, 0xe8.toByte(), 0x9c.toByte(), 0x71, 0x99.toByte(), 0x94.toByte(), 0x91.toByte(), 0xe3.toByte(), 0xaf.toByte(), 0xac.toByte())); data.write(xml)
            if (video.length() + 8 <= 0xffffffffL) { data.writeInt((video.length() + 8).toInt()); data.writeBytes("mpvd") }
            else { data.writeInt(1); data.writeBytes("mpvd"); data.writeLong(video.length() + 16) }
            video.inputStream().use { this.stream(it, stream) }; stream.fd.sync()
        } }
    }
    private fun xmp(length: Long, mime: String, jpeg: Boolean): String = """
        <x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:Camera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" Camera:MotionPhoto="1" Camera:MotionPhotoVersion="1" Camera:MotionPhotoPresentationTimestampUs="0" ${if (jpeg) "Camera:MicroVideo=\"1\" Camera:MicroVideoOffset=\"$length\"" else ""}><Container:Directory><rdf:Seq><rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="$mime" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li><rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$length" Item:Padding="0"/></rdf:li></rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>
    """.trimIndent()
    private fun metadata(range: Range, merged: Long) = MotionPhotoMetadata(range.format, if (range.format == MotionPhotoImageFormat.JPEG) "image/jpeg" else "image/heic", "video/mp4", range.imageEnd, range.videoEnd - range.videoStart, merged, videoOffsetBytes = range.videoStart)
    private suspend fun copyRange(source: File, destination: File, offset: Long, length: Long) {
        RandomAccessFile(source, "r").use { input -> input.seek(offset); FileOutputStream(destination).use { output -> copyRandom(input, output, length); output.fd.sync() } }
    }
    private suspend fun copyRandom(input: RandomAccessFile, output: OutputStream, length: Long) {
        var remaining = length; val buffer = ByteArray(64 * 1024)
        while (remaining > 0) { currentCoroutineContext().ensureActive(); checkOpen(); val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt()); if (count < 0) throw EOFException(); output.write(buffer, 0, count); remaining -= count }
    }
    private suspend fun stream(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) { currentCoroutineContext().ensureActive(); checkOpen(); val count = input.read(buffer); if (count < 0) break; output.write(buffer, 0, count) }
    }
}
