@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.fs.RpcPriorityGate
import kotlinx.coroutines.*
import platform.Foundation.*
import platform.darwin.NSObject

/**
 * NSURLSession writes a continuous response to disk without a Kotlin byte queue. Progress callbacks
 * suspend/resume the native task while JSON-RPC requests are pending.
 */
internal class AppleNativeDownload(
    private val gate: RpcPriorityGate,
    private val logs: IosDiagnosticLogs,
    private val destination: String,
) : NSObject(), NSURLSessionDownloadDelegateProtocol {
    private val lock = NSRecursiveLock()
    private val result = CompletableDeferred<AppleNetwork.Metadata>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var task: NSURLSessionDownloadTask? = null
    private var waiter: Job? = null
    private var cancelled = false
    private var finished = false
    private var metadata: AppleNetwork.Metadata? = null
    private var failure: Exception? = null
    private val session =
        NSURLSession.sessionWithConfiguration(
            NSURLSessionConfiguration.ephemeralSessionConfiguration().apply {
                HTTPCookieStorage = null
                URLCredentialStorage = null
                URLCache = null
                timeoutIntervalForRequest = 30.0
                timeoutIntervalForResource = 3600.0
            },
            this,
            NSOperationQueue().apply { maxConcurrentOperationCount = 1 },
        )

    suspend fun fetch(url: String, token: String, taskId: String? = null, preview: Boolean = false): AppleNetwork.Metadata {
        try {
            gate.awaitTransfer()
            val request =
                NSMutableURLRequest.requestWithURL(
                        NSURL.URLWithString(url) ?: fail("invalid_address")
                    )
                    .apply {
                        setValue("Bearer $token", forHTTPHeaderField = "Authorization")
                        setValue("identity", forHTTPHeaderField = "Accept-Encoding")
                        setValue(ServerContract.REQUESTED_WITH_VALUE, forHTTPHeaderField = ServerContract.REQUESTED_WITH_HEADER)
                        if (preview) setValue(ServerContract.PREVIEW_EDGE.toString(), forHTTPHeaderField = ServerContract.PREVIEW_EDGE_HEADER)
                        if (taskId != null) setValue(taskId, forHTTPHeaderField = ServerContract.DOWNLOAD_TASK_HEADER)
                        setCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
                    }
            lock.lock()
            try {
                task = session.downloadTaskWithRequest(request)
                task?.resume()
            } finally {
                lock.unlock()
            }
            return result.await()
        } catch (e: Exception) {
            lock.lock()
            try {
                cancelled = true
                task?.cancel()
                runCatching { AppleIO.remove(destination) }
            } finally {
                lock.unlock()
            }
            session.invalidateAndCancel()
            throw e
        } finally {
            scope.cancel()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) {
        completionHandler(null)
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didWriteData: Long,
        totalBytesWritten: Long,
        totalBytesExpectedToWrite: Long,
    ) {
        lock.lock()
        try {
            if (cancelled || finished || waiter != null || gate.pending == 0) return
            downloadTask.suspend()
            logs.event("fs.transfer.yield_rpc", "INFO", mapOf("count" to gate.pending.toString()))
            waiter =
                scope
                    .launch(start = CoroutineStart.LAZY) {
                        try {
                            gate.awaitTransfer()
                            currentCoroutineContext().ensureActive()
                            lock.lock()
                            try {
                                if (!cancelled && !finished) downloadTask.resume()
                                waiter = null
                            } finally {
                                lock.unlock()
                            }
                        } catch (_: CancellationException) {
                            downloadTask.cancel()
                        }
                    }
                    .also { it.start() }
        } finally {
            lock.unlock()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        downloadTask: NSURLSessionDownloadTask,
        didFinishDownloadingToURL: NSURL,
    ) {
        lock.lock()
        try {
            if (cancelled) return
            val response = downloadTask.response as? NSHTTPURLResponse ?: fail("invalid_response")
            if (response.statusCode != 200L)
                throw ClientException(
                    "http_failed",
                    response.statusCode.toString(),
                    remoteAccessFailure = com.hea.cli.common.routing.remoteHttpFailure(
                        response.statusCode.toInt(), response.valueForHTTPHeaderField("Retry-After"),
                        (NSDate().timeIntervalSince1970 * 1000).toLong()),
                )
            val path = didFinishDownloadingToURL.path ?: fail("invalid_response")
            val size = AppleIO.size(path)
            if (response.expectedContentLength >= 0 && size != response.expectedContentLength)
                fail("content_truncated")
            AppleIO.move(path, destination)
            metadata =
                AppleNetwork.Metadata(
                    size,
                    response.MIMEType,
                    response.valueForHTTPHeaderField("ETag"),
                )
        } catch (e: Exception) {
            failure = e
        } finally {
            lock.unlock()
        }
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        lock.lock()
        try {
            finished = true
            waiter?.cancel()
            waiter = null
            val error =
                when {
                    cancelled -> CancellationException("operation_cancelled")
                    didCompleteWithError != null ->
                        AppleTransportException(didCompleteWithError.code)
                    else -> failure
                }
            if (error != null || metadata == null) {
                logs.event(
                    "fs.native_download.failed",
                    "WARN",
                    mapOf(
                        "code" to
                            if (error is CancellationException) "operation_cancelled"
                            else
                                (error as? ClientException)?.code.orEmpty().ifEmpty {
                                    "network_failed"
                                },
                        "detail" to
                            ((error as? ClientException)?.detail
                                    ?: (error as? AppleTransportException)?.nativeCode?.toString())
                                .orEmpty(),
                    ),
                )
                runCatching { AppleIO.remove(destination) }
                result.completeExceptionally(error ?: ClientException("invalid_response"))
            } else {
                result.complete(metadata!!)
            }
        } finally {
            lock.unlock()
            session.finishTasksAndInvalidate()
        }
    }
}

internal class AppleTransportException(val nativeCode: Long) : Exception("network_failed")
