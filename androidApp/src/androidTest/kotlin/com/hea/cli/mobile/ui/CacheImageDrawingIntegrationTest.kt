package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.media.AndroidFileImages
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Product Fs and platform decoder, real Room/files and Compose draw; controlled cold source. */
@RunWith(AndroidJUnit4::class)
class CacheImageDrawingIntegrationTest {
    @Test fun hotImagesDrawBeforeFourColdStreamsCanFinish() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val storage = AndroidPlatformStorage(context)
        val scope = AccountScope(ServerIdentity("drawing-${UUID.randomUUID()}"), "fixture")
        val locations = (storage.locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val caches = AndroidCacheManager(storage)
        val content = AndroidContentAccess(context, locations, {}, caches::protect)
        val local = AndroidFsLocalStore(locations, db, content, caches, {})
        val realSamplesDir = InstrumentationRegistry.getArguments().getString("realSamplesDir")
        val realFiles = realSamplesDir?.let { path -> File(path).listFiles()?.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "heic") }?.sortedBy { it.name }
            ?: error("Missing real fixture directory") }.orEmpty()
        if (realSamplesDir != null) check(realFiles.size >= 5) { "At least five real sample thumbnails required" }
        val generated = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(30, 180, 70)); bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            bitmap.recycle(); output.toByteArray()
        }
        val data = if (realFiles.isEmpty()) listOf(generated) else realFiles.map { it.readBytes() }
        val started = Channel<Unit>(4)
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val remote = object : FsRemoteSource {
            override val scope = scope
            override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> = error("unexpected_metadata")
            override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = error("unexpected_metadata")
            override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> = error("unexpected_mutation")
            override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> = error("unexpected_mutation")
            override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> {
                calls.incrementAndGet()
                val index = path.value.substringAfterLast('/').substringBefore('.').removePrefix("hot-").toIntOrNull() ?: 0
                val bytes = data[index]
                val source = object : BinarySource {
                    override val sizeBytes = bytes.size.toLong()
                    override suspend fun open(offset: Long) = object : BinaryReader {
                        var position = offset.toInt()
                        override suspend fun read(maxBytes: Int): ByteArray? {
                            if (position >= bytes.size) return null
                            if (position == 0 && path.value.startsWith("/cold")) { started.send(Unit); release.await() }
                            val end = minOf(position + maxBytes, bytes.size)
                            return bytes.copyOfRange(position, end).also { position = end }
                        }
                        override suspend fun close() {}
                    }
                }
                return FsResult.Success(FsRead(RemoteContent(source, bytes.size.toLong(), if (realFiles.isEmpty()) "image/png" else "image/jpeg"), FsSource.REMOTE, 0, false))
            }
        }
        val fs = DefaultFileSystem(scope, local, remote, object : FsNetworkState { override suspend fun isOnline() = true }, nativeContent = local.nativeContent(remote))
        val decoder = AndroidFileImages(context)
        val nodes = data.mapIndexed { index, bytes -> FsNode("hot-$index", null, "fixture", AccessPath("/hot-$index.image"),
            FsNodeKind.FILE, bytes.size.toLong(), if (realFiles.isEmpty()) "image/png" else "image/jpeg", "v1") }
        val hot = nodes.first()
        try {
            nodes.forEach { node ->
                val seed = (fs.resource(node.path, FsContentVariant.THUMBNAIL) as FsResult.Success).value
                fs.releaseResource(seed)
            }
            // Reopen the same account disk with the NAS unreachable. Only the grid variant was saved.
            val offlineFs = DefaultFileSystem(scope, local, remote, object : FsNetworkState {
                override suspend fun isOnline() = false
            }, nativeContent = local.nativeContent(remote))
            val beforeOffline = calls.get()
            val detail = requireNotNull(decoder.cachedImage(offlineFs, content, hot, thumbnailOnly = false))
            assertTrue(detail.width > 0)
            if (realFiles.isEmpty()) assertEquals(Color.rgb(30,180,70), detail.getPixel(0,0))
            detail.recycle()
            assertNull(decoder.cachedImage(offlineFs,content,hot.copy(path=AccessPath("/never-browsed.jpg")),false))
            assertEquals(beforeOffline,calls.get())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val visible = mutableStateOf<Pair<Bitmap, CompletableDeferred<Unit>>?>(null)
                var imageBounds: androidx.compose.ui.geometry.Rect? = null
                var cleared = CompletableDeferred<Unit>()
                scenario.onActivity { activity -> activity.setContent {
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)
                        .drawWithContent { drawContent(); if (visible.value == null) cleared.complete(Unit) }) {
                        visible.value?.let { (image, drawn) -> Image(image.asImageBitmap(), "fixture",
                            Modifier.size(160.dp).onGloballyPositioned { imageBounds = it.boundsInWindow() }
                                .drawWithContent { drawContent(); drawn.complete(Unit) }, contentScale = ContentScale.FillBounds) }
                    }
                } }
                coroutineScope {
                    val cold = (0..3).map { async { decoder.decode(fs, content, hot.copy(path = AccessPath("/cold-$it.png")), true) } }
                    withTimeout(5_000) { repeat(4) { started.receive() } }
                    val samples = mutableListOf<Long>()
                    val presented = mutableListOf<Long>()
                    repeat(20) {
                        cleared = CompletableDeferred()
                        scenario.onActivity { visible.value = null }
                        withTimeout(2_000) { cleared.await() }
                        val begin = System.nanoTime()
                        val image = withTimeout(2_000) { decoder.decode(fs, content, nodes[it % nodes.size], true) }!!
                        if (realFiles.isEmpty()) assertEquals(Color.rgb(30, 180, 70), image.getPixel(100, 100))
                        else assertTrue("Decoded real image must have pixels", image.width > 0 && image.height > 0)
                        val drawn = CompletableDeferred<Unit>()
                        scenario.onActivity { visible.value = image to drawn }
                        withTimeout(2_000) { drawn.await() }
                        samples += (System.nanoTime() - begin) / 1_000_000
                        withTimeout(2_000) {
                            while (true) {
                                val copy = CompletableDeferred<Bitmap>()
                                scenario.onActivity { activity ->
                                    val bounds = requireNotNull(imageBounds)
                                    val rect = android.graphics.Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
                                    val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
                                    android.view.PixelCopy.request(activity.window, rect, bitmap, { status ->
                                        if(status == android.view.PixelCopy.SUCCESS) copy.complete(bitmap)
                                        else { bitmap.recycle(); copy.completeExceptionally(IllegalStateException("pixel_copy_$status")) }
                                    }, android.os.Handler(android.os.Looper.getMainLooper()))
                                }
                                val screen = copy.await()
                                val matches = (1..3).all { x -> (1..3).all { y ->
                                    val actual = screen.getPixel(screen.width*x/4, screen.height*y/4)
                                    val expected = image.getPixel(image.width*x/4, image.height*y/4)
                                    kotlin.math.abs(Color.red(actual)-Color.red(expected)) <= 35 &&
                                        kotlin.math.abs(Color.green(actual)-Color.green(expected)) <= 35 &&
                                        kotlin.math.abs(Color.blue(actual)-Color.blue(expected)) <= 35
                                } }
                                screen.recycle()
                                if(matches) break
                                delay(8)
                            }
                        }
                        presented += (System.nanoTime() - begin) / 1_000_000
                    }
                    assertEquals(nodes.size + 4, calls.get()); assertTrue(cold.none { it.isCompleted })
                    cold.forEach { it.cancel() }; cold.joinAll()
                    val sorted = samples.sorted()
                    val sortedPresented = presented.sorted()
                    val report = JSONObject().put("passed", sorted[18] <= 100 && sorted.last() <= 250 && sortedPresented[18] <= 100 && sortedPresented.last() <= 250).put("samples", org.json.JSONArray(samples))
                        .put("screen_presented_samples_ms", org.json.JSONArray(presented))
                        .put("screen_presented_p50_ms", sortedPresented[9]).put("screen_presented_p95_ms", sortedPresented[18])
                        .put("screen_presented_max_ms", sortedPresented.last()).put("pixelVerification", "nine_image_patches_Window_PixelCopy_after_blank_frame")
                        .put("read_decode_draw_p50_ms", sorted[9]).put("read_decode_draw_p95_ms", sorted[18])
                        .put("read_decode_draw_max_ms", sorted.last()).put("hot_content_requests", 0)
                        .put("cold_requests_held", 4).put("sampleKind", if (realFiles.isEmpty()) "generatedPNG" else "realPhotoThumbnails").put("distinctImages", nodes.size).put("measurement", "request_to_Compose_draw_callback")
                    File(context.getExternalFilesDir(null), "cache-image-draw-${System.currentTimeMillis()}.json").writeText(report.toString(2))
                    assertTrue("Hot images must draw before cold release, p95<=100ms and maximum<=250ms", sorted[18] <= 100 && sorted.last() <= 250 && sortedPresented[18] <= 100 && sortedPresented.last() <= 250)
                }
            }
            val memoryOnly = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            val uncached = hot.copy(path=AccessPath("/memory-only.jpg"))
            val countBeforeMemory = calls.get()
            assertSame(memoryOnly, decoder.cachedImage(offlineFs,content,uncached,false,memoryOnly))
            assertEquals(countBeforeMemory,calls.get())
            for (variant in listOf(FsContentVariant.ORIGINAL, FsContentVariant.PREVIEW)) {
                val node = hot.copy(path=AccessPath("/only-${variant.name}.jpg"))
                val lease = (fs.resource(node.path,variant) as FsResult.Success).value
                fs.releaseResource(lease)
                val beforeRead = calls.get()
                val detailImage = requireNotNull(decoder.cachedImage(offlineFs,content,node,false,memoryOnly))
                assertNotSame(memoryOnly,detailImage)
                assertTrue(detailImage.width > 0)
                detailImage.recycle()
                requireNotNull(decoder.cachedImage(offlineFs,content,node,true)).recycle()
                assertEquals(beforeRead,calls.get())
            }
            memoryOnly.recycle()
        } finally {
            release.complete(Unit); db.close()
            File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
        }
    }
}
