package com.hea.cli.mobile.app

import com.hea.cli.common.logging.LogSink
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.*
import com.hea.cli.protocol.common.*
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout

data class IosDirectoryPage(val directory: FsDirectory?, val local: Boolean, val stale: Boolean,
                            val refreshing: Boolean, val errorCode: String?, val cacheSaved: Boolean,
                            val observedAtEpochMillis: Long)

/** Preserve typed UI error codes across NSError; never parse an exception's localized description. */
class IosFsException(val code: String) : Exception(code)

private fun FsError.code(): String = when (this) {
    FsError.OfflineNotCached -> "offline_not_cached"
    FsError.LocalContentMissing -> "local_content_missing"
    FsError.OnlineRequired -> "online_required"
    is FsError.RemoteFailure -> reason
    is FsError.InvalidPath -> "invalid_path"
    is FsError.MutationUncertain -> "mutation_uncertain"
}

/** Typed Swift facade over the same Fs orchestration used by Android. No wire/cache policy here. */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
class IosFileSystem(local: FsLocalStore, private val remote: FsRemoteSource, network: FsNetworkState,
                    nativeContent: FsNativeContentAccess, logs: LogSink) {
    private val fs = DefaultFileSystem(local.scope, local, remote, network,
        clock = { NSDate().timeIntervalSince1970.let { (it * 1000).toLong() } },
        logger = Logger("mobile.fs", logs), nativeContent = nativeContent)

    fun directory(path: String, page: Int, sortBy: String = "name", descending: Boolean = false,
                  includeHidden: Boolean = false, foldersFirst: Boolean = true,
                  localOnly: Boolean = false): Flow<IosDirectoryPage> {
        require(sortBy in setOf("name", "modifiedAt", "size", "extension"))
        val directory = AccessPath(path)
        val options = FsListOptions(page = page, pageSize = 100, sortBy = sortBy,
            descending = descending, includeHidden = includeHidden, foldersFirst = foldersFirst)
        val updates = if (localOnly) flow {
            when (val saved = fs.list(directory, options, ReadPolicy.LOCAL_ONLY)) {
                is FsResult.Success -> emit(FsDirectoryUpdate(saved.value, refreshing = false))
                is FsResult.Failure -> emit(FsDirectoryUpdate(null, refreshing = false, error = saved.error))
            }
        } else fs.directoryUpdates(directory, options)
        return updates.map {
            IosDirectoryPage(it.snapshot?.value, it.snapshot?.source == FsSource.LOCAL,
                it.snapshot?.stale ?: false, it.refreshing, it.error?.code(), it.cacheError == null,
                it.snapshot?.cachedAtEpochMillis ?: 0)
        }
    }

    @Throws(Exception::class)
    suspend fun resource(path: String, thumbnail: Boolean, refresh: Boolean): FsResource =
        fs.resource(AccessPath(path), variant(thumbnail), policy(refresh)).get()
    @Throws(Exception::class)
    suspend fun cachedResource(path: String, thumbnail: Boolean): FsResource =
        fs.resource(AccessPath(path), variant(thumbnail), ReadPolicy.LOCAL_ONLY).get()
    internal suspend fun thumbnail(node: FsNode, localOnly: Boolean): FsResource =
        fs.thumbnail(node, if (localOnly) ReadPolicy.LOCAL_ONLY else policy(false)).get()
    internal suspend fun previewOriginal(path: String, version: PreviewVersion, localOnly: Boolean, refresh: Boolean): FsResource =
        fs.previewOriginal(AccessPath(path), version, if (localOnly) ReadPolicy.LOCAL_ONLY else policy(refresh)).get()
    internal suspend fun previewResource(path: String, localOnly: Boolean): FsResource =
        fs.resource(AccessPath(path), FsContentVariant.PREVIEW, if (localOnly) ReadPolicy.LOCAL_ONLY else policy(false)).get()

    @Throws(Exception::class)
    suspend fun release(resource: FsResource) = fs.releaseResource(resource)

    @Throws(Exception::class)
    suspend fun list(path: String, page: Int, refresh: Boolean): FsDirectory =
        fs.list(AccessPath(path), FsListOptions(page = page, pageSize = 100), policy(refresh)).get().value
    @Throws(Exception::class)
    suspend fun stat(path: String, refresh: Boolean): FsNode = fs.stat(AccessPath(path), policy(refresh)).get().value
    @Throws(Exception::class)
    suspend fun read(path: String, thumbnail: Boolean, refresh: Boolean): ContentRef =
        fs.read(AccessPath(path), variant(thumbnail), policy(refresh)).get().value
    @Throws(Exception::class)
    suspend fun open(path: String, refresh: Boolean): RemoteContent =
        fs.open(AccessPath(path), FsContentVariant.ORIGINAL, policy(refresh)).get().value
    internal suspend fun openTransfer(path: String, taskId: String): RemoteContent =
        remote.readDownload(AccessPath(path), taskId).get().value

    @Throws(Exception::class)
    suspend fun upload(destination: String, fileName: String, source: BinarySource) {
        fs.write(AccessPath(destination), fileName, source).get()
    }
    @Throws(Exception::class)
    suspend fun delete(path: String, permanent: Boolean = false) { fs.delete(AccessPath(path), permanent).get() }
    internal suspend fun mutateMetadata(change: FsInvalidation, block: suspend () -> Unit) {
        fs.mutateMetadata(change, block).get()
    }
    private fun policy(refresh: Boolean) = if (refresh) ReadPolicy.ONLINE_ONLY else ReadPolicy.LOCAL_THEN_ONLINE
    private fun variant(thumbnail: Boolean) = if (thumbnail) FsContentVariant.THUMBNAIL else FsContentVariant.ORIGINAL
    private fun <T> FsResult<T>.get(): T = when (this) {
        is FsResult.Success -> value
        is FsResult.Failure -> throw IosFsException(error.code())
    }
}

interface IosRouteProbe {
    @Throws(Exception::class)
    suspend fun identity(address: String): String
    suspend fun identity(entry: ServiceEntry): String {
        require(entry.transport == EndpointTransport.HTTP)
        return identity(entry.address)
    }
}

/** Platform supplies network facts and identity IO; common router chooses/rejects endpoints. */
class IosRoutes(deviceId: String, private val probe: IosRouteProbe, logs: LogSink) {
    private val server = ServerIdentity(deviceId)
    private var entries = emptyList<Endpoint>()
    private val networkState = MutableStateFlow(NetworkState("initial", NetworkTransport.OTHER, false, false, false))
    private val network get() = networkState.value
    private val router = DefaultEndpointRouter(object : EndpointCatalog {
        override suspend fun list(server: ServerIdentity) = Outcome.Success(entries)
        override suspend fun replace(server: ServerIdentity, entries: List<Endpoint>): Outcome<Unit> {
            require(entries.all { it.server == server })
            this@IosRoutes.entries = entries
            return Outcome.Success(Unit)
        }
    }, object : EndpointIdentityProbe {
        override suspend fun verify(endpoint: Endpoint, network: NetworkState): Outcome<ServerIdentity> = try {
            Outcome.Success(ServerIdentity(probe.identity(endpoint.entry)))
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { Outcome.Failure(ProtocolFailure.Unavailable) }
    }, Logger("mobile.route", logs))

    fun changes(): Flow<VerifiedRoute?> = combine(router.active, networkState) { active, current ->
        active.route?.takeIf { it.networkGeneration == current.generation && (current.internetAvailable || current.localNetworkAvailable) }
    }.distinctUntilChanged()

    private var nextEntry = 0
    fun add(address: String, lan: Boolean, path: ConnectionPath = ConnectionPath.DIRECT,
        transport: EndpointTransport = EndpointTransport.HTTP) {
        if (entries.none { it.entry.address == address && it.entry.transport == transport }) entries = entries + Endpoint(
            "entry-${nextEntry++}", server, ServiceEntry(address,
                if (transport == EndpointTransport.TAILCAT) AccessKind.CUSTOM else if (lan) AccessKind.LOCAL_NETWORK else AccessKind.PUBLIC_NETWORK,
                if (transport == EndpointTransport.TAILCAT) ConnectionPath.UNKNOWN else path, transport))
    }
    internal val generation: String get() = network.generation
    internal fun replaceNasCandidates(candidates: List<com.hea.cli.mobile.client.ClientEndpoint>) {
        val fresh = candidates.mapIndexed { index, candidate -> Endpoint("nas-$index", server, ServiceEntry(
            candidate.address, if (candidate.lan) AccessKind.LOCAL_NETWORK else AccessKind.PUBLIC_NETWORK, candidate.connectionPath)) }
        entries = com.hea.cli.common.routing.mergeNasEndpoints(server, entries, fresh)
    }
    internal fun mergeHttp(candidates: List<com.hea.cli.mobile.client.ClientEndpoint>) {
        val fresh = candidates.filter { it.expectedDeviceId == server.deviceId && it.transport == EndpointTransport.HTTP }.take(16)
        fresh.forEach { add(it.address, it.lan, it.connectionPath) }
        // Bound obsolete candidates while preserving native transport and newest observations.
        entries = entries.filter { it.entry.transport == EndpointTransport.TAILCAT } +
            entries.filter { it.entry.transport == EndpointTransport.HTTP }.takeLast(16)
    }
    internal fun removeTailcat() { entries = entries.filter { it.entry.transport != EndpointTransport.TAILCAT } }
    fun updateNetwork(generation: String, online: Boolean, lan: Boolean, metered: Boolean) {
        networkState.value = NetworkState(generation, if (lan) NetworkTransport.WIFI else NetworkTransport.OTHER, online, metered, online && lan)
    }
    @Throws(Exception::class)
    suspend fun select(): VerifiedRoute {
        val current = withTimeout(5_000) { networkState.first { it.generation != "initial" } }
        val result = router.select(RouteRequest(server, ReplaySafety.READ_ONLY), current)
        check(current.generation == network.generation) { "network_changed" }
        val selected = ((result as? Outcome.Success)?.value as? RouteDecision.Use)?.route
        if (selected == null && router.active.value.observation == RequestObservation.IDENTITY_MISMATCH) {
            throw com.hea.cli.mobile.client.ClientException("identity_mismatch")
        }
        return selected ?: throw IllegalStateException("no_verified_endpoint")
    }
    @Throws(Exception::class)
    suspend fun failed(route: VerifiedRoute, authentication: Boolean, business: Boolean, replay: ReplaySafety) {
        router.report(RouteRequest(server, replay), RouteFeedback(route, when {
            authentication -> RequestObservation.AUTHENTICATION_FAILED
            business -> RequestObservation.BUSINESS_REJECTED
            else -> RequestObservation.CONNECTION_FAILED
        }), network)
    }

    internal suspend fun rateLimited(route: VerifiedRoute, replay: ReplaySafety, retryAfterMillis: Long?) {
        router.report(RouteRequest(server, replay), RouteFeedback(route, RequestObservation.RATE_LIMITED,
            mayHaveReachedServer = true, retryAfterMillis = retryAfterMillis), network)
    }
}

/** Kotlin Unit stays on the Kotlin side of the generic result ABI. */
object IosFsValues {
    fun success(): FsResult<Unit> = FsResult.Success(Unit)
}
