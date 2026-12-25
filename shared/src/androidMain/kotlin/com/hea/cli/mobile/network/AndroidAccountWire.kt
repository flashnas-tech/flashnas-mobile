package com.hea.cli.mobile.network

import com.hea.cli.mobile.client.*
import com.hea.cli.common.session.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.*
import com.hea.cli.mobile.media.AndroidStreamingMedia
import com.hea.cli.mobile.media.AndroidStreamingMediaResolver
import com.hea.cli.mobile.media.PlaybackSource
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** Route-selected JSON-RPC/HTTP adapter. The wire format is confined to this Android boundary. */
class AndroidAccountWire(
    private val scope: AccountScope,
    private val token: String,
    private val router: EndpointRouter,
    private val network: NetworkMonitor,
    private val routeHttp: AndroidRouteHttp,
    private val logger: Logger,
    private val authorization: com.hea.cli.common.session.AccountAuthorizationLease? = null,
    private val persistVerified: suspend (AuthorizationStatus, Long) -> Unit = { _, _ -> },
    private val reachability: NasReachability? = null,
) {
    suspend fun requireAuthorization(passwordOperation: Boolean = false) {
        try { authorization?.requireAccess(passwordOperation) }
        catch (_: com.hea.cli.common.session.AuthorizationRequired) { throw AuthRequiredException(rejectedByGate = true) }
        catch (_: AuthorizationVerificationPending) { throw IOException("session_verification_pending") }
    }
    private suspend fun admitRequest(passwordOperation: Boolean = false) {
        requireAuthorization(passwordOperation)
        if (reachability?.permitsRequest() == false) throw ClientException("online_required")
        com.hea.cli.mobile.miniapp.DeferredMiniBackend.checkRequest()
    }
    suspend fun rejectAuthorization(passwordChange: Boolean = false) { authorization?.reject(passwordChange) }

    suspend fun call(
        method: String,
        params: JSONObject,
        replaySafety: ReplaySafety = ReplaySafety.READ_ONLY,
        mayHaveReachedServer: Boolean = true,
        beforeDispatch: (suspend () -> Unit)? = null,
    ): JSONObject {
        try { admitRequest(method == ServerContract.CHANGE_PASSWORD || method == ServerContract.PRE_AUTH) }
        catch(error:Exception) {
            val trace=RequestDiagnostics(logger,UUID.randomUUID().toString(),method,"nas")
            trace.started(); trace.failed(error, (error as? ClientException)?.code ?: "authorization_gate"); throw error
        }
        val lease = routeHttp.rpcPriority.beginRpc()
        try {
            var last: IOException? = null
            repeat(if (replaySafety == ReplaySafety.READ_ONLY) 2 else 1) {
                if (it > 0) admitRequest(method == ServerContract.CHANGE_PASSWORD || method == ServerContract.PRE_AUTH)
                try { return callOnce(method, params, replaySafety, mayHaveReachedServer, beforeDispatch = beforeDispatch,attempt=it+1) }
                catch (error: DispatchAdmissionRejected) { throw error.failure }
                catch (error: AuthRequiredException) { throw error }
                catch (error: RemoteRpcException) { throw error }
                catch (error: HttpStatusException) {
                    if (!error.canRetryRpc(replaySafety)) throw error
                    last = error
                }
                catch (error: IOException) {
                    if (error.message != "session_verification_pending") reachability?.requestCheck()
                    last = error
                }
            }
            throw last ?: IOException("rpc_route_unavailable")
        } finally { lease.close() }
    }

    private suspend fun callOnce(
        method: String,
        params: JSONObject,
        replaySafety: ReplaySafety,
        mayHaveReachedServer: Boolean,
        verifying: Boolean = false,
        attempt: Int = 1,
        beforeDispatch: (suspend () -> Unit)? = null,
    ): JSONObject {
        val requestId=UUID.randomUUID().toString()
        kotlinx.coroutines.currentCoroutineContext()[com.hea.cli.mobile.miniapp.SyncSelectionTrace]
            ?.request(method, requestId, params.has("enrollmentId"))
        val trace=RequestDiagnostics(logger,requestId,method,"nas",mapOf("attempt" to attempt.toString()))
        trace.started()
        try {return callAttempt(method,params,replaySafety,mayHaveReachedServer,verifying,beforeDispatch,requestId,trace).also { result -> trace.completed(result.optJSONArray("items")?.let {mapOf("count" to it.length().toString())} ?: emptyMap()) }}
        catch(error:Exception) {
            val code=when(error) {
                is RemoteRpcException -> error.reason ?: error.code
                is HttpStatusException -> "http_${error.statusCode}"
                is AuthRequiredException -> "unauthenticated"
                is DispatchAdmissionRejected -> "dispatch_rejected"
                else -> null
            }
            trace.failed(error,code);throw error
        }
    }

    private suspend fun callAttempt(
        method:String,params:JSONObject,replaySafety:ReplaySafety,mayHaveReachedServer:Boolean,
        verifying:Boolean,beforeDispatch:(suspend () -> Unit)?,requestId:String,trace:RequestDiagnostics,
    ):JSONObject {
        val state = network.current()
        val request = RouteRequest(scope.server, replaySafety)
        val decision = router.select(request, state)
        val selected = (decision as? Outcome.Success)?.value
        if (selected is RouteDecision.WaitForRetry) throw ClientException("rate_limited")
        if (selected == RouteDecision.WaitForNetwork &&
            (router as? RouteStatus)?.active?.value?.observation == RequestObservation.IDENTITY_MISMATCH)
            throw ClientException("identity_mismatch")
        val route = (selected as? RouteDecision.Use)?.route
            ?: throw IOException("no_verified_endpoint")
        if (method == "remoteAccessor.clientConnection" &&
            !com.hea.cli.mobile.client.permitsP2pEnrollment(route, network.current()))
            throw DispatchAdmissionRejected(ClientException("p2p_local_login_required"))
        val client = try { routeHttp.open(route) } catch (e: IOException) {
            router.report(request, RouteFeedback(route, RequestObservation.CONNECTION_FAILED, mayHaveReachedServer = false), network.current())
            throw e
        }
        try {
            if (verifying) authorization?.requireVerificationAccess()
            else requireAuthorization(method == ServerContract.CHANGE_PASSWORD || method == ServerContract.PRE_AUTH)
            val body = JSONObject().put("jsonrpc", "2.0").put("method", method)
                .put("params", params).put("id", requestId)
            val response = withContext(Dispatchers.IO) {
                val req = Request.Builder().url(client.resolve(ServerContract.RPC))
                    .header("Authorization", "Bearer $token")
                    .post(RequestBody.create("application/json; charset=utf-8".toMediaTypeOrNull(), body.toString()))
                    .build()
                // Route selection, authorization and the IO dispatcher may all have waited.
                // Local admission failures are not evidence of a failed network route.
                try {
                    beforeDispatch?.invoke()
                    if (method == "remoteAccessor.clientConnection" &&
                        !com.hea.cli.mobile.client.permitsP2pEnrollment(route, network.current()))
                        throw ClientException("p2p_local_login_required")
                }
                catch (error: Exception) { throw DispatchAdmissionRejected(error) }
                // Count attempts as well as successes: NotFound and failed RPCs still cost a request.
                logger.info("mobile.wire.rpc_started", mapOf("method" to method,"requestId" to requestId,"entryKind" to route.endpoint.entry.kind.name,"endpointTransport" to route.endpoint.entry.transport.name))
                val call = client.native.newCall(req)
                call.awaitResponse().use { result ->
                    trace.received(result.code)
                    if (!result.isSuccessful || isHtmlResponse(result.header("Content-Type")))
                        throw HttpStatusException(result.code, result.header("Retry-After"), isHtmlResponse(result.header("Content-Type")))
                    val text = interruptibleHttpRead(call::cancel) { result.body?.string() ?: throw IOException("empty_rpc_response") }
                    JSONObject(text)
                }
            }
            val envelope = Json.parseToJsonElement(response.toString()) as JsonObject
            validateNasRpcEnvelope(envelope, requestId)
            response.optJSONObject("error")?.let { error ->
                val code = error.opt("code")?.toString() ?: "remote_error"
                val reason = error.optJSONObject("data")?.optString("reason")?.takeIf {
                    it in setOf("ENTITLEMENT_REQUIRED", "ENTITLEMENT_VERIFICATION_REQUIRED")
                }
                logger.warn("mobile.wire.rpc_rejected", mapOf("method" to method,"requestId" to requestId, "code" to diagnosticCode(code), "reason" to reason.orEmpty()))
                throw RemoteRpcException(code, error.optString("message"), reason,
                    canReselectPersonalSpace = allowsPersonalSpaceReselection(method, envelope))
            }
            if (verifying) authorization?.requireVerificationAccess()
            else requireAuthorization(method == ServerContract.CHANGE_PASSWORD || method == ServerContract.PRE_AUTH)
            val result = response.optJSONObject("result") ?: JSONObject()
            logger.info("mobile.wire.rpc_succeeded", mapOf("method" to method,"requestId" to requestId, "entryKind" to route.endpoint.entry.kind.name,"endpointTransport" to route.endpoint.entry.transport.name))
            router.report(request, RouteFeedback(route, RequestObservation.SUCCEEDED), network.current())
            return result
        } catch (error: DispatchAdmissionRejected) {
            throw error
        } catch (error: AuthRequiredException) {
            if (!verifying && !error.rejectedByGate) {
                if (method == ServerContract.CHANGE_PASSWORD) verifyCredentialRejection() else rejectAuthorization()
            }
            router.report(request, RouteFeedback(route, RequestObservation.AUTHENTICATION_FAILED), network.current())
            throw error
        } catch (error: RemoteRpcException) {
            if (!verifying) {
                if (error.code == "1001" && method == ServerContract.CHANGE_PASSWORD) verifyCredentialRejection()
                else if (error.code == "1001" || error.code == "1012") rejectAuthorization(error.code == "1012")
            }
            router.report(request, RouteFeedback(route, RequestObservation.BUSINESS_REJECTED), network.current())
            throw error
        } catch (error: HttpStatusException) {
            error.reportRpc(router, request, route, mayHaveReachedServer, network.current())
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            router.report(request, RouteFeedback(route, RequestObservation.CONNECTION_FAILED, mayHaveReachedServer), network.current())
            logger.warn("mobile.wire.rpc_transport_failed", mapOf("method" to method, "type" to error.javaClass.simpleName))
            throw error
        } finally {
            client.close()
        }
    }

    private class DispatchAdmissionRejected(val failure: Exception) : Exception(failure)

    private suspend fun verifyCredentialRejection() {
        val lease = authorization ?: return
        try {
            lease.verifySession {
                try {
                    val result = callOnce(ServerContract.REFRESH_SESSION, JSONObject(), ReplaySafety.READ_ONLY, true, verifying = true)
                    val verified = decodeAuthorizationVerification(Json.parseToJsonElement(result.toString()) as JsonObject, scope)
                    persistVerified(lease.status, verified.expiresAt!!)
                    verified
                } catch (_: AuthRequiredException) { AuthorizationVerification(AuthorizationState.LOGIN_REQUIRED) }
                catch (error: RemoteRpcException) {
                    when (error.code) {
                        "1001" -> AuthorizationVerification(AuthorizationState.LOGIN_REQUIRED)
                        "1012" -> AuthorizationVerification(AuthorizationState.PASSWORD_CHANGE_REQUIRED)
                        else -> throw error
                    }
                }
            }
        } catch (_: AuthorizationRequired) { throw AuthRequiredException(rejectedByGate = true) }
        catch (_: AuthorizationVerificationPending) { throw IOException("session_verification_pending") }
    }

    /** Probe committed metadata. Upload session offsets are queried separately by the task executor. */
    suspend fun probeUpload(destination: RemotePath, fileName: String): Outcome<UploadProbe> = try {
        val stat = call(ServerContract.STAT, JSONObject().put("target", targetJson(destination.value.trimEnd('/') + "/" + fileName)))
        Outcome.Success(UploadProbe(exists = true, complete = true, remoteFileId = stat.getString("itemId"),
            remoteRevision = stat.optString("revision"), remoteSizeBytes = stat.optLong("size")))
    } catch (e: CancellationException) { throw e }
    catch (e: RemoteRpcException) {
        if (e.code == "1003") Outcome.Success(UploadProbe(exists = false))
        else Outcome.Failure(ProtocolFailure.Remote(e.code))
    } catch (e: AuthRequiredException) { Outcome.Failure(ProtocolFailure.Unauthenticated) }
    catch (e: Exception) { Outcome.Failure(ProtocolFailure.Unavailable) }

    /** Bounded metadata upload; regular media uses the durable task executor. */
    suspend fun uploadSmallFile(directory: RemotePath, fileName: String, bytes: ByteArray, replaceExisting: Boolean = false): String {
        val trace=RequestDiagnostics(logger,UUID.randomUUID().toString(),"transfer.uploadSmallFile","nas",mapOf("bytes" to bytes.size.toString()))
        trace.started()
        try {return uploadSmallFileOnce(directory,fileName,bytes,replaceExisting,trace).also {trace.completed()}}
        catch(error:Exception) {trace.failed(error,when(error) {is HttpStatusException -> "http_${error.statusCode}";is AuthRequiredException -> "unauthenticated";else -> null});throw error}
    }
    private suspend fun uploadSmallFileOnce(directory:RemotePath,fileName:String,bytes:ByteArray,replaceExisting:Boolean,trace:RequestDiagnostics):String {
        admitRequest()
        require(bytes.size in 1..16_384)
        val metadata = JSONObject().put("target", JSONObject().put("kind", "path")
            .put("target", targetJson(directory.value.trimEnd('/') + "/" + fileName)))
            .put("totalBytes", bytes.size).put("chunkBytes", bytes.size)
            .put("conflict", if (replaceExisting) "replace" else "fail")
        val header = metadata.toString().toByteArray(Charsets.UTF_8)
        val payload = java.nio.ByteBuffer.allocate(4 + header.size + bytes.size).putInt(header.size).put(header).put(bytes).array()
        val request = RouteRequest(scope.server, ReplaySafety.NON_REPLAYABLE)
        val route = ((router.select(request, network.current()) as? Outcome.Success)?.value as? RouteDecision.Use)?.route
            ?: throw IOException("no_verified_endpoint")
        routeHttp.open(route).use { client ->
            val result = withContext(Dispatchers.IO) {
                requireAuthorization()
                logger.debug("mobile.wire.upload_started", mapOf("payloadBytes" to bytes.size.toString()))
                val call = client.native.newCall(Request.Builder().url(client.resolve(ServerContract.UPLOADS))
                    .header("Authorization", "Bearer $token")
                    .post(RequestBody.create("application/octet-stream".toMediaTypeOrNull(), payload)).build())
                call.awaitResponse().use { response ->
                    trace.received(response.code)
                    response.checkUploadPermission()
                    if (!response.isSuccessful || isHtmlResponse(response.header("Content-Type"))) throw HttpStatusException(response.code, response.header("Retry-After"), isHtmlResponse(response.header("Content-Type")))
                    JSONObject(interruptibleHttpRead(call::cancel) { response.body?.string() ?: throw IOException("empty_upload_response") })
                }
            }
            requireAuthorization()
            if (result.optString("state") != "completed") throw IOException("upload_not_completed")
            return serverPath(result.getJSONObject("result").getJSONObject("file").getJSONObject("location"))
        }
    }

    suspend fun get(path: String, variant: FsContentVariant): RemoteContent {
        val trace=RequestDiagnostics(logger,UUID.randomUUID().toString(),"content.read","nas",mapOf("variant" to variant.name))
        trace.started()
        try {return getOnce(path,variant,trace)}
        catch(error:Exception) {trace.failed(error,when(error) {is HttpStatusException -> "http_${error.statusCode}";is AuthRequiredException -> "unauthenticated";else -> null});throw error}
    }

    /** Foreground document/attachment upload, using the same chunked gateway protocol.
     * The caller owns an immutable staged file and a durable idempotency key. */
    internal suspend fun uploadDocumentFile(path: String, source: java.io.File, expectedRevision: String?, operationId: String): JSONObject {
        require(operationId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val total = source.length()
        val trace = RequestDiagnostics(logger, UUID.randomUUID().toString(), "transfer.document", "nas", mapOf("bytes" to total.toString()))
        trace.started()
        try {
            admitRequest()
            val request = RouteRequest(scope.server, ReplaySafety.NON_REPLAYABLE)
            val route = ((router.select(request, network.current()) as? Outcome.Success)?.value as? RouteDecision.Use)?.route
                ?: throw IOException("no_verified_endpoint")
            routeHttp.open(route).use { client ->
                var uploadId: String? = null
                var offset = 0L
                do {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    requireAuthorization()
                    val count = minOf(4L * 1024 * 1024, total - offset)
                    val metadata = if (uploadId == null) JSONObject()
                        .put("target", JSONObject().put("kind", "path").put("target", targetJson(path)))
                        .put("totalBytes", total).put("chunkBytes", count)
                        .put("conflict", if (expectedRevision == null) "fail" else "replace")
                        .also { if (expectedRevision != null) it.put("expectedRevision", expectedRevision) }
                    else JSONObject().put("uploadId",uploadId).put("offsetBytes",offset).put("chunkBytes",count)
                    val header = metadata.toString().toByteArray(Charsets.UTF_8)
                    val start = offset
                    val body = object : RequestBody() {
                        override fun contentType() = "application/octet-stream".toMediaTypeOrNull()
                        override fun contentLength() = 4L + header.size + count
                        override fun isOneShot() = true
                        override fun writeTo(sink: okio.BufferedSink) {
                            sink.writeInt(header.size); sink.write(header)
                            java.io.RandomAccessFile(source,"r").use { input ->
                                input.seek(start); var remaining = count; val bytes = ByteArray(65536)
                                while (remaining > 0) {
                                    val read = input.read(bytes,0,minOf(bytes.size.toLong(),remaining).toInt())
                                    if (read <= 0) throw IOException("upload_source_truncated")
                                    sink.write(bytes,0,read); remaining -= read
                                }
                            }
                        }
                    }
                    val value = withContext(Dispatchers.IO) {
                        val builder = Request.Builder().url(client.resolve(ServerContract.UPLOADS))
                            .header("Authorization","Bearer $token").post(body)
                        if(uploadId == null) builder.header("Idempotency-Key",operationId)
                        val call = client.native.newCall(builder.build())
                        call.awaitResponse().use { response ->
                            trace.received(response.code)
                            if(response.code==409) error("revision_conflict")
                            if(!response.isSuccessful || isHtmlResponse(response.header("Content-Type"))) throw HttpStatusException(response.code, response.header("Retry-After"), isHtmlResponse(response.header("Content-Type")))
                            JSONObject(interruptibleHttpRead(call::cancel) { response.body?.string() ?: throw IOException("empty_upload_response") })
                        }
                    }
                    if(value.optString("state")=="completed") {
                        trace.completed(); return value.getJSONObject("result").getJSONObject("file")
                    }
                    check(value.optString("state")=="receiving") { "note_save_unconfirmed" }
                    val progress=value.getJSONObject("progress")
                    uploadId=progress.getString("uploadId")
                    val next=progress.getLong("offsetBytes")
                    check(next > offset && next <= total) { "note_save_unconfirmed" }
                    offset=next
                } while(offset < total)
                error("note_save_unconfirmed")
            }
        } catch(error:Exception) { trace.failed(error); throw error }
    }
    private suspend fun getOnce(path:String,variant:FsContentVariant,trace:RequestDiagnostics):RemoteContent {
        routeHttp.rpcPriority.awaitTransfer()
        admitRequest()
        val state = network.current()
        val request = RouteRequest(scope.server, ReplaySafety.READ_ONLY)
        val decision = router.select(request, state)
        val route = (decision as? Outcome.Success)?.value.let { it as? RouteDecision.Use }?.route
            ?: throw IOException("no_verified_endpoint")
        val client = routeHttp.open(route)
        var contentCall: okhttp3.Call? = null
        val query = when (variant) {
            FsContentVariant.THUMBNAIL -> "?type=thumbnail"
            FsContentVariant.PREVIEW -> "?type=thumbnail&scale=2"
            FsContentVariant.ORIGINAL -> ""
        }
        try {
            val response = run {
                routeHttp.rpcPriority.awaitTransfer()
                requireAuthorization()
                val req = Request.Builder().url(client.resolve(encodeAccessPath(path) + query))
                    .apply { if (variant == FsContentVariant.PREVIEW) header(ServerContract.PREVIEW_EDGE_HEADER, ServerContract.PREVIEW_EDGE.toString()) }
                    .header("Authorization", "Bearer $token").get().build()
                client.native.newCall(req).also { contentCall = it }.awaitResponse()
            }
            trace.received(response.code)
            if (!response.isSuccessful) { val error = HttpStatusException(response.code, response.header("Retry-After")); response.closeOnIo(); throw error }
            val responseBody = response.body ?: run { response.closeOnIo(); throw IOException("empty_download") }
            val length = responseBody.contentLength().takeIf { it >= 0L }
                ?: run { response.closeOnIo(); throw IOException("download_length_required_for_atomic_cache") }
            val reader = responseBody.byteStream()
            val source = object : BinarySource {
                override val sizeBytes: Long = length
                override suspend fun open(offset: Long): BinaryReader {
                    require(offset == 0L) { "streaming response cannot seek; use HTTP Range adapter" }
                    return object : BinaryReader {
                        private var closed = false
                        private var finished = false
                        private var readBytes = 0L
                        override suspend fun read(maxBytes: Int): ByteArray? = withContext(Dispatchers.IO) {
                            try {
                            routeHttp.rpcPriority.awaitTransfer()
                            requireAuthorization()
                            check(!closed); require(maxBytes in 1..1024 * 1024)
                            val buffer = ByteArray(maxBytes)
                            val count = interruptibleHttpRead({ contentCall?.cancel() }) { reader.read(buffer) }
                            if (count < 0) {
                                if(!finished) {finished=true;if(readBytes==length) trace.completed(mapOf("bytes" to readBytes.toString())) else trace.failed(IOException(),"content_incomplete")}
                                null
                            } else {readBytes+=count;buffer.copyOf(count)}
                            } catch(error:Exception) {if(!finished) {finished=true;trace.failed(error)};throw error}
                        }
                        override suspend fun close() {
                            if (!closed) {
                                closed = true
                                if(!finished) {
                                    finished=true
                                    if(readBytes==length) trace.completed(mapOf("bytes" to readBytes.toString()))
                                    else trace.failed(CancellationException("content closed before completion"),"content_closed")
                                }
                                response.closeOnIo(); client.close()
                            }
                        }
                    }
                }
            }
            router.report(request, RouteFeedback(route, RequestObservation.SUCCEEDED), network.current())
            return RemoteContent(source, length, responseBody.contentType()?.toString(), response.header("ETag"))
        } catch (error: AuthRequiredException) {
            if (!error.rejectedByGate) rejectAuthorization()
            client.close()
            router.report(request, RouteFeedback(route, RequestObservation.AUTHENTICATION_FAILED), network.current())
            throw error
        } catch (error: HttpStatusException) {
            client.close()
            router.report(request, RouteFeedback(route, RequestObservation.BUSINESS_REJECTED), network.current())
            throw error
        } catch (error: CancellationException) {
            client.close()
            throw error
        } catch (error: Exception) {
            logger.warn("mobile.wire.content_transport_failed", mapOf("variant" to variant.name, "type" to error.javaClass.simpleName))
            client.close()
            router.report(request, RouteFeedback(route, RequestObservation.CONNECTION_FAILED, mayHaveReachedServer = false), network.current())
            throw error
        }
    }

    /** Resolves an authenticated media URL only after the route identity has been verified. */
    fun streamingMediaResolver(nvrSession: String? = null): AndroidStreamingMediaResolver = AndroidStreamingMediaResolver { source, failedRoute ->
        try {
            admitRequest()
            val state = network.current()
            val request = RouteRequest(scope.server, ReplaySafety.READ_ONLY)
            if (failedRoute != null) {
                router.report(request, RouteFeedback(failedRoute, RequestObservation.CONNECTION_FAILED, mayHaveReachedServer = true), state)
            }
            val selected = router.select(request, network.current())
            val route = (selected as? Outcome.Success)?.value.let { it as? RouteDecision.Use }?.route
                ?: return@AndroidStreamingMediaResolver Outcome.Failure(ProtocolFailure.Unavailable)
            val path = source.path.value
            val node = if (nvrSession != null) null else when (val result = AndroidFileCenterFsRemote(scope, this).stat(AccessPath(path))) {
                is FsResult.Failure -> return@AndroidStreamingMediaResolver Outcome.Failure(ProtocolFailure.Unavailable)
                is FsResult.Success -> result.value.value
            }
            val client = routeHttp.open(route)
            try {
                require(nvrSession == null || nvrSession.matches(Regex("[a-f0-9]{32}")))
                if(nvrSession != null) com.hea.cli.mobile.miniapp.requireNvrLivePath(path)
                val url = client.resolve(encodeAccessPath(path) + when { nvrSession != null -> ""; source.compatible -> "?type=compatible"; source.motionVideo -> "?type=motion-video"; else -> "" })
                if (source.compatible) {
                    val probe = Request.Builder().url(url).head().header("Prefer", "respond-async")
                        .header("Authorization", "Bearer $token").build()
                    com.hea.cli.mobile.media.awaitCompatibleVideo {
                        requireAuthorization()
                        client.native.newCall(probe).awaitResponse().use { response ->
                            when (response.code) {
                                202 -> null
                                200 -> Unit
                                else -> throw IOException("compatible_playback_http_${response.code}")
                            }
                        }
                    }
                }
                val revision = nvrSession ?: node?.revision ?: throw IOException("missing_media_revision")
                router.report(request, RouteFeedback(route, RequestObservation.SUCCEEDED), network.current())
                requireAuthorization()
                Outcome.Success(AndroidStreamingMedia(
                    url = url,
                    headers = mapOf("Authorization" to "Bearer $token"),
                    revision = revision,
                    route = route,
                    http = client.native,
                    mimeType = if(nvrSession != null) "application/x-mpegURL" else if(source.motionVideo || source.compatible) "video/mp4" else node?.mimeType,
                    release = client::close,
                    authenticationFailed = {
                        // Media HTTP status alone cannot identify a NAS session rejection.
                        try { call(ServerContract.REFRESH_SESSION, JSONObject()) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { /* The RPC gate handles only a verified NAS rejection. */ }
                    },
                ))
            } catch (error: Exception) {
                client.close()
                throw error
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            logger.warn("mobile.playback.resolve_failed", mapOf("type" to error.javaClass.simpleName))
            Outcome.Failure(ProtocolFailure.Unavailable)
        }
    }

    companion object {
        fun identityProbe(routeHttp: AndroidRouteHttp, logger: Logger): EndpointIdentityProbe {
            val probe = summaryProbe(routeHttp, logger)
            return EndpointIdentityProbe { endpoint, state ->
                when (val result = probe.verify(endpoint, state)) {
                    is Outcome.Success -> Outcome.Success(ServerIdentity(result.value.deviceId))
                    is Outcome.Failure -> result
                }
            }
        }

        fun summaryProbe(routeHttp: AndroidRouteHttp, logger: Logger): ServerSummaryProbe = ServerSummaryProbe { endpoint, state ->
            // Include lease disposal: closing a non-pooled HTTPS probe also performs TLS I/O.
            withContext(Dispatchers.IO) {
                try {
                    val route = VerifiedRoute(endpoint, state.generation)
                    routeHttp.open(route).use { client ->
                        val request = Request.Builder().url(client.resolve(ServerContract.RPC))
                            .post(RequestBody.create("application/json; charset=utf-8".toMediaTypeOrNull(),
                                JSONObject().put("jsonrpc", "2.0").put("method", ServerContract.BOOTSTRAP).put("params", JSONObject()).put("id", 1).toString()))
                            .build()
                        val call = client.native.newCall(request)
                        val identity = kotlinx.coroutines.suspendCancellableCoroutine<ClientServerInfo?> { continuation ->
                            continuation.invokeOnCancellation { call.cancel() }
                            call.enqueue(object : okhttp3.Callback {
                                override fun onFailure(call: okhttp3.Call, error: java.io.IOException) {
                                    if(continuation.isActive) continuation.resumeWith(Result.failure(error))
                                }
                                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                                    val result = runCatching { response.use {
                                        if(!it.isSuccessful) return@use null
                                        val source = it.body?.source() ?: return@use null
                                        source.request(1_048_577)
                                        if(source.buffer.size > 1_048_576) return@use null
                                        val envelope = JSONObject(source.readUtf8())
                                        if(envelope.optInt("id", -1) != 1 || envelope.has("error")) return@use null
                                        envelope.optJSONObject("result")?.optJSONObject("server")?.let { server ->
                                            decodeClientServerInfo(Json.parseToJsonElement(server.toString()) as JsonObject)
                                        }
                                    } }
                                    if(continuation.isActive) continuation.resumeWith(result)
                                }
                            })
                        }
                        val summary = identity ?: return@withContext Outcome.Failure(ProtocolFailure.InvalidResponse("missing_device_id"))
                        Outcome.Success(summary)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (error: Exception) {
                    logger.debug("mobile.wire.identity_probe_failed", mapOf("type" to error.javaClass.simpleName,
                        "frames" to error.stackTrace.take(16).joinToString(";") { "${it.className}.${it.methodName}:${it.lineNumber}" }))
                    Outcome.Failure(ProtocolFailure.Unavailable)
                }
            }
        }
    }
}

/** Logical paths are encoded once, at the HTTP boundary. */
internal fun encodeAccessPath(path: String): String {
    targetJson(path)
    val encoded = path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    return if (path.split('/').size == 4) "$encoded/" else encoded
}
internal fun targetJson(path: String) = JSONObject(ServerContract.target(path).toString())
internal fun serverPath(location: JSONObject) = ServerContract.path(Json.parseToJsonElement(location.toString()) as JsonObject)
internal fun serverNode(value: JSONObject) = decodeServerNode(Json.parseToJsonElement(value.toString()) as JsonObject)

internal class UploadRefused(val code: String) : Exception()

internal fun okhttp3.Response.checkUploadPermission() {
    val refusal = try {
        uploadEntitlementFailure(code, header("Content-Type")) { peekBody(4097).bytes() }
    } catch (_: IOException) { null }
    if (refusal != null) throw UploadRefused(refusal)
}

class AuthRequiredException(val rejectedByGate: Boolean = false) : IOException("authentication_required")
class RemoteRpcException(val code: String, message: String?, val reason: String? = null,
    val canReselectPersonalSpace: Boolean = false) : IOException(message ?: code)
class HttpStatusException(val statusCode: Int, retryAfter: String? = null, expectedJsonButReceivedHtml: Boolean = false) : IOException("download_http_$statusCode") {
    val remoteAccessFailure = remoteHttpFailure(statusCode, retryAfter, System.currentTimeMillis(), expectedJsonButReceivedHtml = expectedJsonButReceivedHtml)
    private var verifiedAlternative = false

    internal suspend fun reportRpc(
        router: EndpointRouter, request: RouteRequest, route: VerifiedRoute,
        mayHaveReachedServer: Boolean, network: NetworkState,
    ) {
        val delay = remoteAccessFailure?.retryAfterMillis
        val observation = when {
            remoteAccessFailure?.kind == RemoteFailureKind.RATE_LIMITED -> RequestObservation.RATE_LIMITED
            remoteAccessFailure?.kind == RemoteFailureKind.TEMPORARY ->
                if (delay != null) RequestObservation.RATE_LIMITED else RequestObservation.CONNECTION_FAILED
            statusCode == 404 && route.endpoint.entry.kind == AccessKind.PUBLIC_NETWORK &&
                route.endpoint.entry.transport == EndpointTransport.HTTP && delay == null -> RequestObservation.RPC_NOT_FOUND
            else -> RequestObservation.BUSINESS_REJECTED
        }
        val decision = router.report(request, RouteFeedback(route, observation, mayHaveReachedServer, delay), network)
        val alternative = ((decision as? Outcome.Success)?.value as? RouteDecision.Use)?.route
        verifiedAlternative = observation == RequestObservation.RPC_NOT_FOUND && alternative != null &&
            alternative.networkGeneration == network.generation && alternative.endpoint.server == request.server &&
            alternative.endpoint != route.endpoint
    }

    internal fun canRetryRpc(safety: ReplaySafety): Boolean =
        safety == ReplaySafety.READ_ONLY && remoteAccessFailure?.retryAfterMillis == null &&
            (verifiedAlternative || remoteAccessFailure?.kind == RemoteFailureKind.TEMPORARY)
}

/** Storage adapter; cache and account lifecycle stay in common FS. */
class AndroidFileCenterFsRemote(
    override val scope: AccountScope,
    private val wire: AndroidAccountWire,
    private val clock: () -> Long = System::currentTimeMillis,
) : FsRemoteSource {
    override suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>> = attempt {
        val params = JSONObject(ServerContract.directory(path.value, options).toString())
        val result = wire.call(ServerContract.READDIR, params)
        val rows = result.getJSONArray("files")
        FsRead(FsDirectory(path, (0 until rows.length()).map { serverNode(rows.getJSONObject(it)) },
            options.page, result.getJSONObject("pagination").getBoolean("hasMore")), FsSource.REMOTE, clock(), false)
    }
    override suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>> = attempt {
        FsRead(serverNode(wire.call(ServerContract.STAT, JSONObject().put("target", targetJson(path.value)))), FsSource.REMOTE, clock(), false)
    }
    override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> = attempt {
        FsRead(wire.get(path.value, variant), FsSource.REMOTE, clock(), false)
    }
    override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> {
        val change = FsInvalidation(paths.toSet(), paths.map { AccessPath(it.value.substringBeforeLast('/')) }.toSet())
        return try {
            for (path in paths) wire.call("storage.remove", JSONObject(com.hea.cli.mobile.client.FileMutationContract.remove(path.value, permanent).toString()), ReplaySafety.NON_REPLAYABLE)
            FsResult.Success(FsMutationReceipt(change))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { FsResult.Failure(FsError.MutationUncertain(change)) }
    }
    override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean) = FsResult.Failure(FsError.RemoteFailure("trash_id_required"))
    private suspend fun <T> attempt(block: suspend () -> T): FsResult<T> = try { FsResult.Success(block()) }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { FsResult.Failure(FsError.RemoteFailure(when(e) {
        is AuthRequiredException -> "unauthenticated"; is RemoteRpcException -> e.code
        is HttpStatusException -> "http_${e.statusCode}"; else -> "network_failed"
    })) }
}

/** One shared contract mapper for product pages and background backup. */
internal fun AndroidAccountWire.accountApi() = com.hea.cli.mobile.client.ServerAccountApi { method, params, replay ->
    Json.parseToJsonElement(call(method, JSONObject(params.toString()), replay).toString()) as JsonObject
}
