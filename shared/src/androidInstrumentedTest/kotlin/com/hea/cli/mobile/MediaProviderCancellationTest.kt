package com.hea.cli.mobile

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class MediaProviderCancellationTest {
    @Test fun cancellationReachesProviderAndWaitsForCursorOwnerWithoutCancellingAnotherRead() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val entered = CountDownLatch(1)
        val signalled = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = AtomicBoolean()
        val otherCancelled = AtomicBoolean()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/jpeg"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("read only")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = error("read only")
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
                error("Production must pass CancellationSignal")
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?, cancellationSignal: CancellationSignal?): Cursor {
                val signal = requireNotNull(cancellationSignal)
                if (uri.lastPathSegment == "2") {
                    signal.setOnCancelListener { otherCancelled.set(true) }
                    signal.throwIfCanceled()
                    return MatrixCursor(arrayOf("_id"))
                }
                signal.setOnCancelListener { signalled.countDown() }
                entered.countDown()
                check(signalled.await(5, TimeUnit.SECONDS)) { "Provider did not receive cancellation" }
                check(release.await(5, TimeUnit.SECONDS)) { "Test did not release provider cleanup" }
                // Late provider success must still be closed and must not be published.
                return object : MatrixCursor(arrayOf("_id")) {
                    override fun close() { closed.set(true); super.close() }
                }
            }
        }
        val resolver = ContentResolver.wrap(provider)
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver() = resolver
        }
        val photos = AndroidPhotoLibrary(context, AndroidDiagnosticLogs(base))
        val job = launch { photos.read { selectedMedia(Uri.parse("content://media/external_primary/images/media/1")) } }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            val started = System.nanoTime()
            job.cancel()
            assertTrue(withContext(Dispatchers.IO) { signalled.await(2, TimeUnit.SECONDS) })
            assertFalse(job.isCompleted, "Cancellation must not leave the cursor owner detached")
            assertNull(withTimeout(2_000) { photos.read { selectedMedia(Uri.parse("content://media/external_primary/images/media/2")) } })
            assertFalse(otherCancelled.get())
            release.countDown()
            withTimeout(2_000) { job.join() }
            assertTrue(job.isCancelled)
            assertTrue(closed.get(), "A cursor returned after cancellation must be closed by its owner")
            assertFalse(otherCancelled.get())
            println("MEDIA_PROVIDER_CANCEL signal_to_owner_exit_ms=${(System.nanoTime() - started) / 1_000_000}")
        } finally { release.countDown(); job.cancelAndJoin() }
    }
}
