package com.hea.cli.mobile.ui

import android.app.Notification
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.client.BrandMotion
import com.hea.cli.mobile.client.ExternalDocument
import com.hea.cli.mobile.interaction.AndroidFileExports
import com.hea.cli.mobile.interaction.AndroidDownloadDestinations
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.shared.R
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.AndroidPlatformStorage
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FlashNasPresentationDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = AccountScope(ServerIdentity("presentation-" + UUID.randomUUID()), "owner")

    @Test fun nativeCanvasRendersTheIntroAndAllThreeWaits() {
        if (!isFlashNas) return
        val clips = listOf(BrandMotion.firstOpen) + List(3) { BrandMotion.waiting(it) }
        for (id in clips) {
            val clip = FlashMotion.load(context.assets, id)
            assertEquals(id != BrandMotion.firstOpen, clip.loop)
            if (!clip.loop) assertEquals(2800L, clip.durationMs)
            val sample = IntArray(240 * 160)
            val bitmap = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val hashes = mutableSetOf<Int>()
            for (time in listOf(.21f, .61f, .92f)) {
                bitmap.eraseColor(0)
                clip.draw(canvas, 240f, 160f, time)
                bitmap.getPixels(sample, 0, 240, 0, 0, 240, 160)
                assertTrue(id, sample.any { it != 0 })
                hashes += sample.contentHashCode()
            }
            assertTrue(id, hashes.size > 1)
            bitmap.recycle()
        }
    }

    @Test fun notificationPrioritizesCurrentProgressAndHidesPrivateDetail() {
        val notifications = AndroidTaskNotifications(context,
            Logger("test", AndroidDiagnosticLogs(context)), targetName = { "Home" },
            connectionPath = { ConnectionPath.DIRECT }, accountName = { "Someone" })
        val payload = TaskPayload.Upload(LocalContentRef("fixture"), RemotePath("/test"), "private.jpg")
        val row = TaskRecord(TaskRef(scope, "example"), TaskRequest(scope, payload, "example"),
            TaskState.RUNNING, 0, progress = TransferProgress(50, 100, 1024))
        val notice = notifications.build(row)
        val route = context.getString(R.string.hea_route_direct)
        val text = notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        val expanded = notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(text.startsWith("50%"))
        assertFalse(text.contains(route))
        assertTrue(expanded.contains(route))
        assertTrue(expanded.contains("private.jpg"))
        assertEquals(context.getString(R.string.hea_upload) + " · Home · Someone",
            notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(notice.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertEquals("Home · Someone", expanded.lines()[1])
        assertTrue(expanded.indexOf("Someone") < expanded.indexOf("private.jpg"))
        val public = notice.publicVersion.extras.toString()
        listOf("Someone", "Home", "50%", "private.jpg").forEach { assertFalse(public.contains(it)) }
        assertEquals(2, notice.actions.size)
        val unknown = notifications.build(row.copy(progress = TransferProgress(50)))
        assertTrue(unknown.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertFalse(unknown.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("%"))
        val backup = TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "photos", LocalContentRef("fixture"), "1",
            RemotePath("/test"), "private.jpg")
        val batch = notifications.build(row.copy(request = TaskRequest(scope, backup, "example")))
        assertFalse(batch.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("%"))
        assertFalse(batch.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("private.jpg"))
    }

    @Test fun savedLabelsReflectProviderRenamesAndCommittedContents(): Unit = runBlocking {
        if (android.os.Build.VERSION.SDK_INT < 29) return@runBlocking
        val storage = AndroidPlatformStorage(context)
        val locations = (storage.locate(scope) as Outcome.Success).value
        val db = AccountDatabase.open(context, locations)
        val destinations = AndroidDownloadDestinations(context, db, {})
        val receipts = mutableSetOf<String>()
        val outputs = mutableListOf<android.net.Uri>()
        val folder = "FlashNAS"
        val name = "test-${UUID.randomUUID()}.html"
        try {
            repeat(2) { index ->
                val bytes = "<title>local $index</title>".toByteArray()
                val size = bytes.size.toLong()
                val item = (destinations.create(name, "text/html", folder, size) as Outcome.Success).value
                try {
                    assertTrue(destinations.resultLabel(item.id) is Outcome.Failure)
                    destinations.sink(item.id).write(0, bytes)
                    val committed = (destinations.commit(item.id, size) as Outcome.Success).value
                    outputs += android.net.Uri.parse(committed.id)
                    val label = (destinations.resultLabel(item.id) as Outcome.Success).value
                    assertTrue(label, label.contains("Download/$folder"))
                    assertTrue(label, label.endsWith(".html"))
                    assertTrue(receipts.add(label))
                    val intent = (destinations.resultIntent(item.id, false) as Outcome.Success).value
                    assertEquals("text/html", intent.type)
                    assertEquals(outputs.last(), intent.data)
                    val actual = context.contentResolver.openInputStream(outputs.last())!!.use { it.readBytes() }
                    assertArrayEquals(bytes, actual)
                    val share = (destinations.resultIntent(item.id, true) as Outcome.Success).value
                    assertTrue(label.endsWith(requireNotNull(share.getStringExtra(Intent.EXTRA_TITLE))))
                } finally {destinations.cancel(item.id)}
            }
            assertEquals(2, receipts.size)
        } finally {
            outputs.forEach { context.contentResolver.delete(it, null, null) }
            db.close()
        }
    }

    @Test fun htmlViewAndSystemShareReceiveTheOriginalThroughReadOnlyUris(): Unit = runBlocking {
        val storage = AndroidPlatformStorage(context)
        val locations = (storage.locate(scope) as Outcome.Success).value
        val content = AndroidContentAccess(context, locations)
        val exports = AndroidFileExports(context, content, "FlashNAS")
        val source = File(locations.cache.value, "index.html")
        source.parentFile!!.mkdirs()
        val html = "<!doctype html><title>FlashNAS</title>".toByteArray()
        source.writeBytes(html)
        try {
            for (open in listOf(true, false)) {
                val intent = (exports.share(content.reference(source), source.name,
                    ExternalDocument.contentType(source.name, "text/plain", null), open) as Outcome.Success).value
                assertEquals(if (open) Intent.ACTION_VIEW else Intent.ACTION_SEND, intent.action)
                assertEquals("text/html", intent.type)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
                val uri = requireNotNull(intent.clipData?.getItemAt(0)?.uri)
                assertEquals("content", uri.scheme)
                assertEquals(context.packageName + ".hea.files", uri.authority)
                assertArrayEquals(html, context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                if (open) assertEquals(uri, intent.data) else {
                    assertEquals(uri, intent.extras?.get(Intent.EXTRA_STREAM))
                    assertEquals("index.html", intent.getStringExtra(Intent.EXTRA_TITLE))
                    assertEquals(Intent.ACTION_CHOOSER, Intent.createChooser(intent, null).action)
                }
                val segments = uri.pathSegments
                assertEquals(6, segments.size)
                assertEquals("explicit_exports", segments[0])
                assertTrue(segments[1].matches(Regex("[0-9a-f]{64}")))
                assertEquals("accounts", segments[2])
                assertTrue(segments[3].matches(Regex("[0-9a-f]{64}")))
                val folder = segments[4]
                UUID.fromString(folder)
                assertEquals(source.name, segments[5])
                val staged = File(context.cacheDir, "mobile-client/share/" + segments.subList(1, 5).joinToString("/"))
                assertTrue(File(staged, source.name).delete())
                assertTrue(staged.delete())
            }
        } finally {source.delete()}
    }
}
