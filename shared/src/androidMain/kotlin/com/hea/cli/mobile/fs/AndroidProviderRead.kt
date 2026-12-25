package com.hea.cli.mobile.fs

import android.os.CancellationSignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

/** The IO owner closes cursors. Cancellation signals the provider, then waits for that owner. */
internal suspend fun <T> androidProviderRead(read: (CancellationSignal) -> T): T {
    val signal = CancellationSignal()
    val finished = CompletableDeferred<Unit>()
    try {
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { signal.cancel() }
            Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
                try {
                    if (continuation.isActive) continuation.resumeWith(runCatching { read(signal) })
                } finally { finished.complete(Unit) }
            })
        }
    } finally { withContext(NonCancellable) { finished.await() } }
}
