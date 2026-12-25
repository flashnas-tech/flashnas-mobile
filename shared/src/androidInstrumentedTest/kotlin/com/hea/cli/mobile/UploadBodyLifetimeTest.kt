package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hea.cli.mobile.task.writeUploadBody
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class UploadBodyLifetimeTest {
    @Test fun cancellationWaitsForCallbackCleanupBeforeResourceClose(): Unit = runBlocking {
        val parent = Job()
        val entered = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cleaned = AtomicBoolean()
        val thread = Executors.newSingleThreadExecutor()
        try {
            val result = thread.submit<IOException> {
                assertFailsWith<IOException> {
                    writeUploadBody(parent) {
                        try { entered.complete(Unit); awaitCancellation() }
                        finally { withContext(NonCancellable) {
                            cleaning.complete(Unit); release.await(); cleaned.set(true)
                        } }
                    }
                }
            }
            withTimeout(5000) { entered.await() }
            parent.cancel()
            withTimeout(5000) { cleaning.await() }
            assertFalse(parent.isCompleted, "resource owner must wait for HTTP callback cleanup")
            release.complete(Unit)
            withTimeout(5000) { parent.join() }
            assertTrue(cleaned.get())
            assertIs<CancellationException>(result.get(5, TimeUnit.SECONDS).cause)
        } finally { release.complete(Unit); parent.cancel(); thread.shutdownNow() }
    }

    @Test fun callbackStartingAfterCancellationCannotTouchResources() {
        val parent = Job().also { it.cancel() }
        var touched = false
        assertFailsWith<IOException> { writeUploadBody(parent) { touched = true } }
        assertFalse(touched)
    }

    @Test fun storageFailureIsDeliveredAsIoFailure() {
        val parent = Job()
        try {
            val failure = assertFailsWith<IOException> {
                writeUploadBody(parent) { error("account resources closed") }
            }
            assertIs<IllegalStateException>(failure.cause)
            assertTrue(parent.isActive, "worker must receive and classify the HTTP failure")
            assertFalse(parent.children.any(), "completed callback must not retain a child")
        } finally { parent.cancel() }
    }

    @Test fun successAndIoFailureReleaseCallbackWithoutCancellingWorker() {
        val parent = Job()
        try {
            var written = false
            writeUploadBody(parent) { written = true }
            assertTrue(written)
            val failure = IOException("socket closed")
            assertSame(failure, assertFailsWith<IOException> { writeUploadBody(parent) { throw failure } })
            assertTrue(parent.isActive)
            assertFalse(parent.children.any())
        } finally { parent.cancel() }
    }
}
