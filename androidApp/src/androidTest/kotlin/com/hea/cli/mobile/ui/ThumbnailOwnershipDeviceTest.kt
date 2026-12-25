package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run exclusively in a fresh disposable host. No login, network, app data reset or real photos. */
@RunWith(AndroidJUnit4::class)
class ThumbnailOwnershipDeviceTest {
    @Test fun memoryAndDurableImagesStayInsideTheOwningAccount() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val id = UUID.randomUUID().toString()
        check(runtime.currentAccount() == null && runtime.registry.selected().valueOrThrow() == null)
        val node = FsNode("image", null, "image.png", AccessPath("/spaces/sp_local/files/image.png"),
            FsNodeKind.FILE, mimeType = "image/png", revision = "1")
        val a = AccountScope(ServerIdentity("thumbnail-$id"), "user-a")
        val scopes = listOf(a, a.copy(userId = "user-b"), a.copy(server = ServerIdentity("other-$id")))
        val bytes = ByteArrayOutputStream().use { out ->
            val bitmap = Bitmap.createBitmap(120, 96, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(53, 124, 202))
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            bitmap.recycle()
            out.toByteArray()
        }
        val input = object : BinarySource {
            override val sizeBytes = bytes.size.toLong()
            override suspend fun open(offset: Long) = object : BinaryReader {
                var position = offset.toInt()
                override suspend fun read(maxBytes: Int): ByteArray? {
                    if (position == bytes.size) return null
                    val end = minOf(position + maxBytes, bytes.size)
                    return bytes.copyOfRange(position, end).also { position = end }
                }
                override suspend fun close() {}
            }
        }
        try {
            for (scope in scopes) {
                val identity = AccountRecord(scope, UserIdentity(scope.userId, "Fixture"))
                runtime.registry.saveServer(ServerRecord(scope.server, null, "Fixture")).valueOrThrow()
                runtime.registry.saveAccount(identity).valueOrThrow()
                runtime.sessions.save(SavedSession(identity, null, 0, AuthorizationState.LOGIN_REQUIRED)).valueOrThrow()
            }
            var previous: AccountSession? = null
            for ((index, scope) in (scopes + a).withIndex()) {
                runtime.openOffline(scope).valueOrThrow()
                val owner = checkNotNull(runtime.currentAccount())
                val cache = owner.thumbnailCache
                previous?.let { assertNull(runtime.cachedThumbnail(it, node, false)) }
                assertNull(cache.peek(node, false))
                if (index == 0) {
                    val remote = RemoteContent(input, bytes.size.toLong(), "image/png", "1")
                    assertTrue(owner.localFiles.saveContent(node.path, FsContentVariant.THUMBNAIL, remote, offline = false) is FsResult.Success)
                }
                val bitmap = cache.image(node, localOnly = true, tiny = false).bitmap
                if (scope == a) {
                    assertNotNull(bitmap)
                    assertEquals(Color.rgb(53, 124, 202), bitmap!!.getPixel(10,10))
                    assertSame(bitmap, runtime.cachedThumbnail(owner.session, node, false))
                    assertNull(cache.peek(node.copy(revision = "2"), false))
                    val small = checkNotNull(cache.image(node, localOnly = true, tiny = true).bitmap)
                    assertEquals(40, small.width)
                    assertEquals(40, small.height)
                    assertSame(small, cache.peek(node, true))
                    cache.trim(true)
                    assertNull(cache.peek(node, true))
                    assertNotNull(cache.image(node, localOnly = true, tiny = false).bitmap)
                    cache.invalidate()
                    assertNull(cache.peek(node, false))
                } else assertNull(bitmap)
                previous = owner.session
                runtime.close(owner.session).valueOrThrow()
            }
        } finally {
            runtime.currentAccount()?.takeIf { it.session.account.scope in scopes }?.let { runtime.close(it.session) }
            for (scope in scopes) {
                runtime.sessions.remove(scope)
                runtime.registry.removeAccount(scope)
            }
            runtime.registry.select(null)
        }
    }
}
