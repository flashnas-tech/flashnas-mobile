package com.hea.cli.mobile

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.media.AndroidFileImages
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class ImagePreviewDecodeTest {
    @Test fun previewUsesSeparateVariantAndReleasesLeaseOnSuccessAndDecodeFailure() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("preview-${UUID.randomUUID()}"), "fixture")
        val locations = assertIs<Outcome.Success<AccountStorage>>(AndroidPlatformStorage(context).locate(scope)).value
        val content = AndroidContentAccess(context, locations)
        val file = File(locations.root.value, "large.jpg")
        val source = Bitmap.createBitmap(2560, 1920, Bitmap.Config.ARGB_8888)
        file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 90, it) }; source.recycle()
        val lease = FsResource(content.reference(file), FsSource.LOCAL, true)
        val requested = mutableListOf<FsContentVariant>()
        var releases = 0
        // Stub only IO: exercise the actual Android decoder and its lease cleanup.
        val fs = Proxy.newProxyInstance(FileSystem::class.java.classLoader, arrayOf(FileSystem::class.java)) { _, method, args ->
            when (method.name) {
                "resource" -> { requested += args[1] as FsContentVariant; FsResult.Success(lease) }
                "releaseResource" -> { releases++; Unit }
                "getScope" -> scope
                else -> error("Unexpected IO: ${method.name}")
            }
        } as FileSystem
        val decoder = AndroidFileImages(context)
        val node = FsNode("image",null,"large.jpg",AccessPath("/large.jpg"),FsNodeKind.FILE,mimeType="image/jpeg")
        for ((variant, edge) in listOf(FsContentVariant.THUMBNAIL to 320, FsContentVariant.PREVIEW to 720, FsContentVariant.ORIGINAL to 1920)) {
            val image = assertNotNull(decoder.decodeWithMetadata(fs, content, node, variant)).bitmap
            assertEquals(edge, image.width); assertEquals(edge * 3 / 4, image.height)
            assertEquals(variant, requested.last()); image.recycle()
        }
        assertEquals(3, releases)
        file.writeText("invalid image")
        assertFails { decoder.decodeWithMetadata(fs, content, node, FsContentVariant.PREVIEW) }
        assertEquals(4, releases)
    }
}
