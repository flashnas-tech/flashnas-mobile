package com.hea.cli.mobile

import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.media.AndroidMotionPhotoCodec
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.AndroidPlatformStorage
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID

/** Structural parser regressions, not codec/playback acceptance fixtures. */
class MotionPhotoJpegScanTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val locations = runBlocking { (AndroidPlatformStorage(context).locate(
        AccountScope(ServerIdentity("motion-scan-boundaries"), "fixture")) as Outcome.Success).value }
    private val content = AndroidContentAccess(context, locations)
    private val codec = AndroidMotionPhotoCodec(content) {}

    private suspend fun fixture(bytes: ByteArray, block: suspend (File) -> Unit) {
        val file = File(locations.mediaWork.value, "${UUID.randomUUID()}.jpg")
        try { file.writeBytes(bytes); block(file) } finally { file.delete() }
    }
    private fun jpeg(entropy: ByteArray, suffix: ByteArray = byteArrayOf()): ByteArray =
        byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xda.toByte(), 0, 2) +
            entropy + byteArrayOf(0xff.toByte(), 0xd9.toByte()) + suffix
    private fun movie(): ByteArray = ByteArrayOutputStream().also { out ->
        DataOutputStream(out).apply {
            writeInt(16); writeBytes("ftyp"); writeBytes("isom"); writeInt(0)
            writeInt(8); writeBytes("moov")
            writeInt(12); writeBytes("mdat"); writeInt(0)
        }
    }.toByteArray()

    @Test fun eoiAcrossBufferBoundaryKeepsExactVideoRange(): Unit = runBlocking {
        val video = movie()
        for (length in listOf(BUFFER - 2, BUFFER - 1, BUFFER, BUFFER + 1)) {
            val image = jpeg(ByteArray(length) { 0x21 })
            val padding = ByteArray(128)
            fixture(image + padding + video) { file ->
                val result = codec.inspect(content.reference(file))
                assertTrue(result is Outcome.Success)
                val found = requireNotNull((result as Outcome.Success).value)
                assertEquals(image.size.toLong(), found.imageSizeBytes)
                assertEquals((image.size + padding.size).toLong(), found.videoOffsetBytes)
                assertEquals(video.size.toLong(), found.videoSizeBytes)
            }
        }
    }

    @Test fun stuffingRestartAndAdditionalScanDoNotTerminateImage(): Unit = runBlocking {
        val bytes = ByteArrayOutputStream().apply {
            write(ByteArray(BUFFER - 1) { 0x21 })
            write(byteArrayOf(0xff.toByte(), 0, 0xd9.toByte())) // Stuffed FF, not EOI.
            write(byteArrayOf(0xff.toByte(), 0xd0.toByte())) // Restart.
            // A segment payload may contain EOI-looking bytes; skip it by length.
            write(byteArrayOf(0xff.toByte(), 0xc4.toByte(), 0, 4, 0xff.toByte(), 0xd9.toByte()))
            write(byteArrayOf(0xff.toByte(), 0xda.toByte(), 0, 2))
            write(ByteArray(17) { 0x22 })
        }.toByteArray()
        val image = jpeg(bytes)
        fixture(image + movie()) { file ->
            val found = requireNotNull((codec.inspect(content.reference(file)) as Outcome.Success).value)
            assertEquals(image.size.toLong(), found.videoOffsetBytes)
        }
    }

    @Test fun ordinaryImageDoesNotBecomeMotion(): Unit = runBlocking {
        fixture(jpeg(ByteArray(BUFFER * 2) { 0x21 })) { file ->
            val result = codec.inspect(content.reference(file))
            assertTrue(result is Outcome.Success)
            assertNull((result as Outcome.Success).value)
        }
    }

    @Test fun truncatedMarkerAndSegmentFailClosed(): Unit = runBlocking {
        val header = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xda.toByte(), 0, 2)
        for (tail in listOf(byteArrayOf(0xff.toByte()),
            byteArrayOf(0xff.toByte(), 0xc4.toByte(), 0, 8, 1))) {
            fixture(header + ByteArray(BUFFER - 1) { 0x21 } + tail) { file ->
                assertTrue(codec.inspect(content.reference(file)) is Outcome.Failure)
            }
        }
    }

    @Test fun incompleteMovieDoesNotProduceRange(): Unit = runBlocking {
        fixture(jpeg(ByteArray(20) { 0x21 }, movie().dropLast(1).toByteArray())) { file ->
            val result = codec.inspect(content.reference(file))
            assertTrue(result is Outcome.Success)
            assertNull((result as Outcome.Success).value)
        }
    }

    @Test fun cancellationIsCheckedBetweenBuffers(): Unit = runBlocking {
        var checks = 0
        val cancelled = AndroidMotionPhotoCodec(content) {
            if (++checks == 3) throw CancellationException("test account closed")
        }
        fixture(jpeg(ByteArray(BUFFER * 4) { 0x21 })) { file ->
            try { cancelled.inspect(content.reference(file)); fail("cancellation was swallowed") }
            catch (_: CancellationException) { assertEquals(3, checks) }
        }
    }

    companion object { private const val BUFFER = 64 * 1024 }
}
