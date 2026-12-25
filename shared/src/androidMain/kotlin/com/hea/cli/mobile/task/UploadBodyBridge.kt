package com.hea.cli.mobile.task

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking

/** OkHttp owns the thread; the executing task still owns the callback's lifetime. */
internal fun writeUploadBody(parent: Job, block: suspend CoroutineScope.() -> Unit) {
    // Failure is returned through OkHttp; it must not cancel the worker before
    // that worker can classify it and persist its ordinary retry/failure state.
    val lifetime = SupervisorJob(parent)
    try {
        runBlocking(lifetime) {
            ensureActive()
            block()
        }
    } catch (cancelled: CancellationException) {
        throw IOException("upload_cancelled", cancelled)
    } catch (failure: RuntimeException) {
        // OkHttp only delivers IOExceptions to onFailure. Do not let a source,
        // storage or progress callback exception terminate its dispatcher thread.
        throw IOException("upload_body_failed", failure)
    } finally {
        lifetime.complete()
    }
}
