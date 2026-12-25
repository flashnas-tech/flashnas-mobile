package com.hea.cli.mobile.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

/** Close the response if cancellation wins the delivery race; never leave a blocking call detached. */
internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { continuation.resumeWith(Result.failure(e)) }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, value, _ ->
                // Delivery cancellation can run on Main. Closing may drain unread bytes.
                call.cancel()
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { value.close() })
            }
        }
    })
}

/** Cancel the Call (thread-safe), then join the blocking read before its owner closes the body.
 * Response.close() concurrently with a read would enter Okio's timeout twice. */
internal suspend fun <T> interruptibleHttpRead(cancelCall: () -> Unit, read: () -> T): T {
    val finished = kotlinx.coroutines.CompletableDeferred<Unit>()
    try {
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancelCall() }
            Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
                try {
                    if (continuation.isActive) continuation.resumeWith(runCatching(read))
                } finally { finished.complete(Unit) }
            })
        }
    } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { finished.await() } }
}

/** Cleanup survives caller cancellation and never drains an HTTP body on the UI thread. */
internal suspend fun Response.closeOnIo() = kotlinx.coroutines.withContext(
    kotlinx.coroutines.NonCancellable + Dispatchers.IO
) { close() }

/** Closing an idle TLS connection can write its final frame, including during Activity teardown. */
internal fun OkHttpClient.closeOwnedPoolOnIo() {
    Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
        dispatcher.cancelAll()
        try { connectionPool.evictAll() } finally { dispatcher.executorService.shutdown() }
    })
}
