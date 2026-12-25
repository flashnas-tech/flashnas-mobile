@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.session.*
import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.routing.RemoteFailureKind
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.common.scope.*
import com.hea.cli.fs.*
import com.hea.cli.mobile.app.*
import com.hea.cli.protocol.common.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import platform.Foundation.*

internal class AppleFsRemote(
    private val session: ClientSession,
    private val token: String,
    private val wire: AppleNetwork,
    private val store: AppleFsStore,
    private val logs: IosDiagnosticLogs,
    private val gate: RpcPriorityGate,
    candidates: List<ClientEndpoint>,
    private val temporary: String,
    private val authorization: AuthorizedRequests?,
    private val valid: () -> Boolean,
    private val persistVerified: suspend (JsonObject) -> Unit = {},
    private val routeChanged: (ClientEndpoint?, TailcatPath) -> Unit = { _, _ -> },
    private var tailcat: AppleTailcatAccount? = null,
    private val networkChanged: () -> Unit = {},
    private val persistEndpoint: suspend (ClientEndpoint) -> Unit = {},
    private val connectionFailed: () -> Unit = {},
    private val foreground: StateFlow<Boolean> = MutableStateFlow(true),
) : FsUploadRemote, FsNetworkState, FsNativeContentAccess, IosRouteProbe {
    override val scope = AccountScope(ServerIdentity(session.deviceId), session.userId)
    private val routes = IosRoutes(session.deviceId, this, logs)
    private val routeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var routeRefresh: Job? = null
    private var pathSample: TailcatPathSnapshot? = null
    private var online = false
    private val monitor = ApplePathMonitor { state ->
        online = !session.offline && state.online
        routes.updateNetwork(uuid(), online, state.lan, state.metered)
        publishRoute(null)
        routeRefresh?.cancel()
        networkChanged()
        if (online) routeRefresh = routeScope.launch { refreshConnection() }
    }

    init {
        (listOf(session.candidate) + candidates)
            .filter { it.expectedDeviceId == null || it.expectedDeviceId == session.deviceId }
            .filter { it.transport == EndpointTransport.HTTP }
            .forEach { routes.add(it.address, it.lan, it.connectionPath) }
        if (tailcat != null) routes.add(session.candidate.address, false, transport = EndpointTransport.TAILCAT)
        val probeSelection = combine(routes.changes(), foreground) { route, active -> route.takeIf { active } }
        val samples = observeTailcatPaths(scope, probeSelection) {
            check()
            tailcat?.probePath() ?: TailcatPath.UNKNOWN
        }
        routeScope.launch {
            combine(routes.changes(), samples) { route, sample -> route to sample }
                .distinctUntilChanged().collect { (route, sample) ->
                    if (valid() && (route == null || route.networkGeneration == routes.generation)) {
                        pathSample = sample
                        publishRoute(route)
                    }
                }
        }
        if (!session.offline) monitor.start()
    }

    private var closed = false
    private var closing: Job? = null
    fun close(): Job {
        closing?.let { return it }
        closed = true
        monitor.close(); routeScope.cancel()
        val old = tailcat; tailcat = null
        return CoroutineScope(Dispatchers.Main.immediate).launch {
            try { old?.close() }
            catch (_: Exception) { logs.event("ios.connection.close_failed", "ERROR", emptyMap()) }
        }.also { closing = it }
    }

    val hasTailcat: Boolean get() = tailcat != null
    internal fun syncTransport(): AppleTailcatAccount? { check(); return tailcat }

    suspend fun replaceTailcat(next: AppleTailcatAccount?) {
        check()
        routes.removeTailcat(); publishRoute(null)
        val old = tailcat; tailcat = null
        try { old?.close(); currentCoroutineContext().ensureActive(); check(); tailcat = next }
        catch (error: Throwable) { withContext(NonCancellable) { next?.close() }; throw error }
        if (next != null) routes.add(session.candidate.address, false, transport = EndpointTransport.TAILCAT)
        refreshConnection()
    }

    internal val networkGeneration get() = routes.generation
    internal fun replaceNasCandidates(candidates: List<ClientEndpoint>) { check(); routes.replaceNasCandidates(candidates) }
    internal fun mergeCandidates(candidates: List<ClientEndpoint>) { check(); routes.mergeHttp(candidates) }
    private val endpointPersistence = Mutex()
    private var persistedEndpoint: Pair<String, ClientEndpoint>? = null
    private suspend fun rememberRoute(route: VerifiedRoute) = endpointPersistence.withLock {
        fun current() {
            check()
            if (route.networkGeneration != routes.generation) throw CancellationException("network_changed")
        }
        current()
        if (route.endpoint.entry.transport == EndpointTransport.HTTP) {
            val endpoint = ClientEndpoint(route.endpoint.entry.address,
                route.endpoint.entry.kind == AccessKind.LOCAL_NETWORK, session.deviceId, route.endpoint.entry.connectionPath)
            val key = route.networkGeneration to endpoint
            if (persistedEndpoint != key) {
                try { persistEndpoint(endpoint); current(); persistedEndpoint = key }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { logs.event("ios.discovery.persist_failed", "WARN", emptyMap()) }
            }
        }
        current()
    }
    suspend fun refreshConnection() {
        check()
        if (!online) { publishRoute(null); return }
        try {
            (authorization ?: return).check()
            val route = routes.select()
            rememberRoute(route)
            check()
            publishRoute(route)
        }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { /* Route owner publishes unavailable; no candidate-address fallback. */ }
    }

    private fun publishRoute(route: VerifiedRoute?) {
        val endpoint = route?.let {
            ClientEndpoint(it.endpoint.entry.address, it.endpoint.entry.kind == AccessKind.LOCAL_NETWORK,
                session.deviceId, it.endpoint.entry.connectionPath, it.endpoint.entry.transport)
        }
        routeChanged(endpoint, currentTailcatPath(scope, route, pathSample.takeIf { foreground.value }))
    }

    private fun check() {
        if (closed || !valid()) throw CancellationException("session_closed")
    }

    suspend fun hasVerifiedRoute() = withContext(Dispatchers.Main) { routes.changes().first() != null }

    override suspend fun isOnline() = withContext(Dispatchers.Main) { online }

    override suspend fun identity(address: String): String {
        check()
        return wire
            .rpc(address.trimEnd('/') + ServerContract.RPC, ServerContract.BOOTSTRAP, fields())
            .obj("server").text("deviceId")
            .ifEmpty { fail("invalid_response") }
    }

    override suspend fun identity(entry: ServiceEntry): String = withWire(entry) { selected ->
        selected.rpc(entry.address.trimEnd('/') + ServerContract.RPC, ServerContract.BOOTSTRAP, fields())
            .obj("server").text("deviceId").ifEmpty { fail("invalid_response") }
    }

    private suspend fun <T : Any> withWire(entry: ServiceEntry, block: suspend (AppleNetwork) -> T): T {
        check()
        return when (entry.transport) {
            EndpointTransport.HTTP -> block(wire)
            EndpointTransport.TAILCAT -> (tailcat ?: fail("connection_unavailable")).use(block)
                ?: fail("connection_unavailable")
        }.also { check() }
    }

    private suspend fun <T : Any> routed(replay: ReplaySafety = ReplaySafety.READ_ONLY, passwordOperation: Boolean = false, block: suspend (VerifiedRoute, AppleNetwork) -> T): T =
        withContext(Dispatchers.Main) {
            check()
            if (token.isEmpty()) fail("online_required")
            protected(passwordOperation) {
                repeat(2) { attempt ->
                    val route = try { routes.select() } catch (error: Exception) {
                        if (error !is CancellationException) connectionFailed()
                        throw error
                    }
                    rememberRoute(route)
                    try {
                        authorization?.check(passwordOperation)
                        return@protected withWire(route.endpoint.entry) { selected -> block(route, selected) }.also { check() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: PasswordProofRejected) {
                        // A rejected form proof says nothing about route reachability.
                        throw e
                    } catch (e: AuthorizationVerificationPending) {
                        throw e
                    } catch (e: AuthorizationRequired) {
                        throw e
                    } catch (e: Exception) {
                        val remoteFailure = (e as? ClientException)?.remoteAccessFailure
                        if (remoteFailure?.kind == RemoteFailureKind.RATE_LIMITED ||
                            (remoteFailure?.kind == RemoteFailureKind.TEMPORARY && remoteFailure.retryAfterMillis != null)) {
                            routes.rateLimited(route, replay, remoteFailure.retryAfterMillis)
                            // Do not replay here; the shared route cooldown also gates subsequent calls.
                            throw e
                        }
                        val transportError = e !is ClientException || e.code in setOf("network_failed", "connection_unavailable") ||
                            remoteFailure?.kind == RemoteFailureKind.TEMPORARY
                        if (transportError) connectionFailed()
                        routes.failed(
                            route,
                            (e as? ClientException)?.code == "unauthenticated",
                            !transportError,
                            replay,
                        )
                        if (replay != ReplaySafety.READ_ONLY || !transportError || attempt == 1) throw e
                    }
                }
                fail("network_failed")
            }
        }

    private class PasswordProofRejected(val failure: ClientException) : Exception(failure)

    private suspend fun <T> protected(passwordOperation: Boolean = false, block: suspend () -> T): T =
        try { (authorization ?: fail("online_required")).run(passwordOperation, block) }
        catch (error: PasswordProofRejected) { throw error.failure }
        catch (_: AuthorizationVerificationPending) { fail("network_failed") }
        catch (error: AuthorizationRequired) {
            fail(if (error.state == AuthorizationState.PASSWORD_CHANGE_REQUIRED) "password_change_required" else "unauthenticated")
        }

    suspend fun authenticated(method: String, params: JsonObject, replay: ReplaySafety = ReplaySafety.READ_ONLY): JsonObject {
        com.hea.cli.mobile.miniapp.DeferredMiniBackend.checkRequest()
        // Cover route verification as well as the RPC itself, including a read-only retry.
        val lease = gate.beginRpc()
        try {
            return routed(replay, method in setOf(ServerContract.PRE_AUTH, ServerContract.CHANGE_PASSWORD)) { route, wire ->
                try {
                    check()
                    wire.rpc(route.endpoint.entry.address.trimEnd('/') + ServerContract.RPC, method, params, token)
                } catch (error: ClientException) {
                    // The password proof endpoint uses 1001 for a wrong old password too.
                    // Do not turn a form rejection into account revocation by numeric code alone.
                    if (method == ServerContract.CHANGE_PASSWORD && error.code == "unauthenticated") {
                        authorization?.verifySession {
                            check()
                            val verifiedRoute = routes.select()
                            try {
                                check(); authorization?.requireVerificationAccess()
                                val result = withWire(verifiedRoute.endpoint.entry) { selected ->
                                    selected.rpc(verifiedRoute.endpoint.entry.address.trimEnd('/') + ServerContract.RPC,
                                        ServerContract.REFRESH_SESSION, fields(), token)
                                }
                                check(); authorization?.requireVerificationAccess()
                                val verified = decodeAuthorizationVerification(result, scope)
                                persistVerified(result)
                                verified
                            } catch (failure: ClientException) {
                                when (clientAuthorizationFailure(failure, true)) {
                                    AuthorizationFailure.LOGIN_REQUIRED -> AuthorizationVerification(AuthorizationState.LOGIN_REQUIRED)
                                    AuthorizationFailure.PASSWORD_CHANGE_REQUIRED -> AuthorizationVerification(AuthorizationState.PASSWORD_CHANGE_REQUIRED)
                                    else -> throw failure
                                }
                            }
                        }
                        throw PasswordProofRejected(ClientException("invalid_password"))
                    }
                    throw error
                }
            }
        } finally {
            lease.close()
        }
    }

    override suspend fun directory(path: AccessPath, options: FsListOptions) = fsAttempt {
        val result =
            authenticated(
                ServerContract.READDIR,
                ServerContract.directory(path.value, options),
            )
        val nodes = result.rows("files").map(::decodeServerNode)
        FsRead(
            FsDirectory(
                path,
                nodes,
                options.page,
                ServerContract.more(result),
            ),
            FsSource.REMOTE,
            nowMillis(),
            false,
        )
    }

    override suspend fun stat(path: AccessPath) = fsAttempt {
        FsRead(
            decodeServerNode(authenticated(ServerContract.STAT, fields("target" to ServerContract.target(path.value)))),
            FsSource.REMOTE,
            nowMillis(),
            false,
        )
    }

    private fun request(route: VerifiedRoute, path: String, contentType: String? = null): String {
        check()
        val decoded = decodePath(path)
        val url =
            NSURLComponents.componentsWithString(route.endpoint.entry.address)
                ?: fail("invalid_address")
        url.percentEncodedPath = decoded.split('/').joinToString("/") { it.encodeURLPathPart() }
        if (contentType == "preview") url.queryItems = listOf(NSURLQueryItem(name="type",value="thumbnail"),NSURLQueryItem(name="scale",value="2"))
        else if (contentType != null) url.queryItems = listOf(NSURLQueryItem(name = "type", value = contentType))
        return url.URL?.absoluteString ?: fail("invalid_path")
    }

    override suspend fun read(path: AccessPath, variant: FsContentVariant) = fsAttempt {
        val type = when (variant) { FsContentVariant.THUMBNAIL -> "thumbnail"; FsContentVariant.PREVIEW -> "preview"; FsContentVariant.ORIGINAL -> null }
        FsRead(stream(path, type), FsSource.REMOTE, nowMillis(), false)
    }

    suspend fun livePart(manifest: String, name: String): NSData {
        com.hea.cli.mobile.miniapp.requireNvrLivePath(manifest)
        require(name == "index.m3u8" || name.matches(Regex("index[0-9]{1,16}[.]ts"))) { "invalid_live_target" }
        val path = manifest.substringBeforeLast('/') + "/" + name
        val limit = if (name == "index.m3u8") 65536 else 16 * 1024 * 1024
        return routed { route, wire -> wire.livePart(request(route, path), token, limit).data() }
    }

    suspend fun compatibleVideo(path: AccessPath): RemoteContent = stream(path, "compatible")

    suspend fun motionVideo(path: AccessPath): RemoteContent = stream(path, "motion-video")

    override suspend fun readDownload(path: AccessPath, taskId: String) = fsAttempt {
        FsRead(stream(path, null, taskId), FsSource.REMOTE, nowMillis(), false)
    }

    private suspend fun stream(path: AccessPath, contentType: String?, taskId: String = uuid()): RemoteContent {
        val meta = routed { route, wire ->
            wire.inspect(request(route, path.value, contentType), token, taskId, compatible = contentType == "compatible", preview = contentType == "preview")
        }
        val source =
            object : BinarySource {
                override val sizeBytes = meta.size

                override suspend fun open(offset: Long): BinaryReader {
                    if (offset !in 0..sizeBytes) fail("invalid_range")
                    return object : BinaryReader {
                        var position = offset
                        var closed = false

                        override suspend fun read(maxBytes: Int): ByteArray? {
                            if (closed || maxBytes <= 0) fail("invalid_range")
                            if (position == sizeBytes) return null
                            val count =
                                minOf(maxBytes.toLong(), 1024 * 1024, sizeBytes - position).toInt()
                            val bytes = routed { route, wire ->
                                wire.chunk(
                                    request(route, path.value, contentType),
                                    token,
                                    position,
                                    count,
                                    sizeBytes,
                                    meta.revision,
                                    taskId, preview = contentType == "preview",
                                )
                            }
                            currentCoroutineContext().ensureActive()
                            position += bytes.size
                            return bytes
                        }

                        override suspend fun close() {
                            closed = true
                        }
                    }
                }
            }
        return RemoteContent(source, meta.size, meta.mime, meta.revision)
    }

    suspend fun downloadArchive(source: com.hea.cli.protocol.filecenter.DownloadSource, destination: String, taskId: String) = protected {
        gate.awaitTransfer()
        routed { route, wire ->
            val url = when (source) {
                is com.hea.cli.protocol.filecenter.DownloadSource.Directory -> request(route, source.path.value, "archive")
                is com.hea.cli.protocol.filecenter.DownloadSource.Album -> {
                    val components = NSURLComponents.componentsWithString(route.endpoint.entry.address) ?: fail("invalid_address")
                    components.percentEncodedPath = albumArchivePath(source)
                    components.URL?.absoluteString ?: fail("invalid_address")
                }
                is com.hea.cli.protocol.filecenter.DownloadSource.File -> fail("invalid_path")
            }
            val meta = wire.download(url, token, destination, taskId)
            check(); authorization?.check(); meta.size
        }
    }

    override suspend fun fetchNative(path: AccessPath, variant: FsContentVariant) = fsAttempt {
        var acquired: FsNativeContent? = null
        try {
            gate.awaitTransfer()
            val result = routed { route, wire ->
                val reservation = store.reserveStage()
                val destination = reservation.file
                try {
                    val start = nowMillis()
                    val meta = wire.download(request(route, path.value, when (variant) { FsContentVariant.THUMBNAIL -> "thumbnail"; FsContentVariant.PREVIEW -> "preview"; FsContentVariant.ORIGINAL -> null }), token, destination, preview = variant == FsContentVariant.PREVIEW)
                    check()
                    authorization?.check()
                    // Capture ownership even if cancellation happens while the store hands back its ref.
                    withContext(NonCancellable) { acquired = store.stage(reservation, meta) }
                    currentCoroutineContext().ensureActive()
                    logs.event("fs.native_download.completed", "INFO", mapOf(
                        "bytes" to meta.size.toString(), "durationMs" to (nowMillis() - start).toString(), "variant" to variant.name))
                    acquired!!
                } finally {
                    if (acquired == null) withContext(NonCancellable) { store.release(reservation.ref) }
                }
            }
            acquired = null
            result
        } finally {
            acquired?.let { content -> withContext(NonCancellable) { store.release(content.ref) } }
        }
    }

    override suspend fun retainNative(
        path: AccessPath,
        variant: FsContentVariant,
        content: FsNativeContent,
    ): FsResult<Unit> {
        check()
        return protected { store.retain(path, variant, content) }
    }

    override suspend fun acquireRetained(ref:ContentRef):Boolean = store.acquireRetained(ref)
    override suspend fun releaseNative(ref: ContentRef) = store.release(ref)

    override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> {
        val change = FsInvalidation(paths.toSet(), paths.map { AccessPath(it.value.substringBeforeLast('/')) }.toSet())
        return try {
            for (path in paths) authenticated("storage.remove", FileMutationContract.remove(path.value, permanent), ReplaySafety.NON_REPLAYABLE)
            FsResult.Success(FsMutationReceipt(change))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { FsResult.Failure(FsError.MutationUncertain(change)) }
    }

    override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean) =
        FsResult.Failure(FsError.RemoteFailure("mutation_unavailable"))

    internal fun backupRootRemote() = object: com.hea.cli.mobile.backup.BackupRootRemote {
        override val scope=this@AppleFsRemote.scope
        private val directory=SpacePaths.personalRoot(scope.userId)
        private val name=".phone_backup_config.json"
        override suspend fun read(): Outcome<com.hea.cli.mobile.backup.BackupRootDocument?> {
            check()
            try {
                try {authenticated(ServerContract.STAT,fields("target" to ServerContract.target("$directory/$name")))}
                catch(e:ClientException) {if(e.detail=="1003") return Outcome.Success(null);throw e}
                val content=when(val result=this@AppleFsRemote.read(AccessPath("$directory/$name"),FsContentVariant.ORIGINAL)) {
                    is FsResult.Success->result.value.value
                    is FsResult.Failure->return Outcome.Failure(ProtocolFailure.Unavailable)
                }
                require(content.sizeBytes in 1..16384)
                val reader=content.source.open();val chunks=mutableListOf<ByteArray>();var size=0
                try {while(true) {val chunk=reader.read(4096) ?: break;require(chunk.isNotEmpty());size+=chunk.size;require(size<=16384);chunks+=chunk}}
                finally {withContext(NonCancellable) {reader.close()}}
                require(size.toLong()==content.sizeBytes)
                val bytes=ByteArray(size);var at=0;chunks.forEach {it.copyInto(bytes,at);at+=it.size}
                return Outcome.Success(com.hea.cli.mobile.backup.BackupRootDocument(Json.parseToJsonElement(bytes.decodeToString()).jsonObject))
            } catch(e:CancellationException) {throw e} catch(_:Exception) {return Outcome.Failure(ProtocolFailure.Unavailable)}
        }
        override suspend fun write(roots:com.hea.cli.mobile.backup.BackupRootDocument,replaceExisting:Boolean):Outcome<Unit> {
            val bytes=roots.json.toString().encodeToByteArray();require(bytes.size in 1..16384)
            val source=object:BinarySource {
                override val sizeBytes=bytes.size.toLong()
                override suspend fun open(offset:Long):BinaryReader {
                    require(offset in 0..sizeBytes)
                    return object:BinaryReader {
                        var at=offset.toInt()
                        override suspend fun read(maxBytes:Int):ByteArray? {require(maxBytes>0);if(at==bytes.size)return null;val end=minOf(bytes.size,at+maxBytes);return bytes.copyOfRange(at,end).also {at=end}}
                        override suspend fun close() {}
                    }
                }
            }
            return when(uploadFile(AccessPath(directory),name,source,replaceExisting)) {
                is FsResult.Success->Outcome.Success(Unit)
                is FsResult.Failure->Outcome.Failure(ProtocolFailure.Unavailable)
            }
        }
    }

    internal suspend fun backupUploadQuery(id:String):JsonObject = routed { route, wire ->
        Json.parseToJsonElement(wire.message(route.endpoint.entry.address.trimEnd('/')+ServerContract.UPLOADS+"?uploadId="+id.encodeURLParameter(),HttpMethod.Get,65536,token)).jsonObject
    }
    internal suspend fun backupUploadChunk(source:BinarySource,metadata:JsonObject,offset:Long,count:Long,key:String?):JsonObject = routed(ReplaySafety.NON_REPLAYABLE) { route, wire ->
        Json.parseToJsonElement(wire.upload(route.endpoint.entry.address.trimEnd('/')+ServerContract.UPLOADS,token,source,metadata,offset,count,key)).jsonObject.also {
            logs.event("backup.upload.chunk", "INFO",mapOf("bytes" to count.toString(),"offset" to offset.toString(),"state" to it.text("state")))
        }
    }

    override suspend fun upload(destination: AccessPath, fileName: String, source: BinarySource) = uploadFile(destination,fileName,source,false)
    private suspend fun uploadFile(destination: AccessPath, fileName: String, source: BinarySource, replace: Boolean) = fsAttempt {
        uploadContent(destination, fileName, source, replace)
        Unit
    }

    private suspend fun uploadContent(destination: AccessPath, fileName: String, source: BinarySource, replace: Boolean): JsonObject = protected {
        check()
        if (token.isEmpty()) fail("online_required")
        val target = ServerContract.target(destination.value + "/" + fileName)
        // Keep every chunk on one route.
        val route = routes.select()
        withWire(route.endpoint.entry) { wire ->
            var offset = 0L
            var uploadId: String? = null
            var result: JsonObject
            do {
                authorization?.check()
                // Match the current Android transfer framing and bounded chunk size.
                val count = minOf(4L * 1024 * 1024, source.sizeBytes - offset)
                val metadata = if (uploadId == null) buildJsonObject {
                    put("target", fields("kind" to "path", "target" to target))
                    put("totalBytes", source.sizeBytes)
                    put("chunkBytes", count)
                    put("conflict", if (replace) "replace" else "fail")
                } else fields("uploadId" to uploadId, "offsetBytes" to offset, "chunkBytes" to count)
                val response = try {
                    wire.upload(route.endpoint.entry.address.trimEnd('/') + ServerContract.UPLOADS,
                        token, source, metadata, offset, count, null)
                } catch (e: CancellationException) { throw e }
                catch (error: ClientException) {
                    if (error.code == "unauthenticated" || error.detail == "1012") throw error
                    fail("upload_result_uncertain")
                }
                catch (_: Exception) { fail("upload_result_uncertain") }
                check()
                result = Json.parseToJsonElement(response) as? JsonObject ?: fail("invalid_response")
                if (result.text("state") == "completed") break
                if (result.text("state") != "receiving") fail("upload_result_uncertain")
                val progress = result.obj("progress")
                if (progress.number("offsetBytes") != offset + count || progress.number("totalBytes") != source.sizeBytes)
                    fail("invalid_response")
                val nextId = progress.text("uploadId").ifEmpty { fail("invalid_response") }
                if (uploadId != null && nextId != uploadId) fail("invalid_response")
                uploadId = nextId
                offset += count
                if (offset >= source.sizeBytes) fail("upload_result_uncertain")
            } while (true)
            val file = result.obj("result").obj("file")
            val node = decodeServerNode(file)
            if (node.path.value != destination.value + "/" + fileName || node.sizeBytes != source.sizeBytes)
                fail("upload_result_uncertain")
            logs.event("fs.upload.completed", "INFO", mapOf("bytes" to source.sizeBytes.toString()))
            file
        }
    }
}

/** Paths are decoded logical names; a literal percent sequence must not be URL-decoded. */
internal fun decodePath(path: String): String {
    ServerContract.target(path)
    return path
}
