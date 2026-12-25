package com.hea.cli.fs

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.BinarySource
import com.hea.cli.common.logging.Logger
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Account-scoped local index and content store. Implementations use the account's
 * database and offline/cache roots; they must atomically publish complete content.
 */
interface FsLocalStore {
    val retainOrdinaryReads: Boolean get() = true
    val scope: AccountScope

    suspend fun directory(path: AccessPath, options: FsListOptions): FsRead<FsDirectory>?
    suspend fun stat(path: AccessPath): FsRead<FsNode>?
    suspend fun content(path: AccessPath, variant: FsContentVariant): FsRead<ContentRef>?

    /** Complete retained lookup. Platforms may avoid duplicate reads for an already retained blob. */
    suspend fun retainedContent(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<ContentRef>>? {
        content(path, variant)?.takeIf { it.complete } ?: return null
        val saved = retainOffline(path, variant)
        if (saved is FsResult.Failure) return saved
        return content(path, variant)?.takeIf { it.complete }?.let { FsResult.Success(it) }
            ?: FsResult.Failure(FsError.LocalContentMissing)
    }

    /** A derived image has a different byte count from its source. Compare source identity separately. */
    suspend fun retainedThumbnail(node: FsNode, localOnly: Boolean): FsResult<FsRead<ContentRef>>? =
        retainedContent(node.path.normalized(), FsContentVariant.THUMBNAIL)

    suspend fun saveDirectory(value: FsRead<FsDirectory>, options: FsListOptions = FsListOptions()): FsResult<Unit>
    suspend fun saveStat(value: FsRead<FsNode>): FsResult<Unit>
    suspend fun saveContent(
        path: AccessPath,
        variant: FsContentVariant,
        value: RemoteContent,
        offline: Boolean,
    ): FsResult<FsRead<ContentRef>>

    /** Promotes an already complete cached item into protected offline storage. */
    suspend fun retainOffline(path: AccessPath, variant: FsContentVariant): FsResult<Unit>

    suspend fun removeOffline(path: AccessPath): FsResult<Unit>

    /** Preserves protected offline snapshots and unaffected cached data. */
    suspend fun invalidate(change: FsInvalidation): FsResult<Unit>
}

/** Remote implementation owns EndpointRouter and the protocol adapter. */
interface FsRemoteSource {
    val scope: AccountScope

    suspend fun directory(path: AccessPath, options: FsListOptions): FsResult<FsRead<FsDirectory>>
    suspend fun stat(path: AccessPath): FsResult<FsRead<FsNode>>
    suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>>
    suspend fun readDownload(path: AccessPath, taskId: String): FsResult<FsRead<RemoteContent>> =
        read(path, FsContentVariant.ORIGINAL)
    /** No automatic replay. Partial completion or lost responses return MutationUncertain. */
    suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt>
    /** Resolve original paths before mutation so invalidation includes restore destinations. */
    suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt>
}

interface FsNetworkState {
    suspend fun isOnline(): Boolean
}

/**
 * The file access facade exposed to business modules and UI adapters.
 * Callers provide an accessPath; they never choose a URL, endpoint, cache key,
 * database, or native filesystem path.
 */
interface FileSystem {
    val scope: AccountScope

    /** Each visited path/page: emit its saved snapshot first, then attempt an online metadata update. */
    fun directoryUpdates(path: AccessPath, options: FsListOptions = FsListOptions()): Flow<FsDirectoryUpdate> =
        defaultDirectoryUpdates(path, options)

    suspend fun resource(path: AccessPath, variant: FsContentVariant = FsContentVariant.ORIGINAL,
                         policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE): FsResult<FsResource> =
        readResource(path, variant, policy)

    suspend fun thumbnail(node: FsNode, policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE): FsResult<FsResource> =
        resource(node.path, FsContentVariant.THUMBNAIL, policy)

    suspend fun previewOriginal(path: AccessPath, version: PreviewVersion,
                                policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE): FsResult<FsResource> =
        resource(path, FsContentVariant.ORIGINAL, policy)

    suspend fun releaseResource(resource: FsResource) = Unit

    suspend fun list(
        path: AccessPath,
        options: FsListOptions = FsListOptions(),
        policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE,
    ): FsResult<FsRead<FsDirectory>>

    suspend fun stat(
        path: AccessPath,
        policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE,
    ): FsResult<FsRead<FsNode>>

    suspend fun read(
        path: AccessPath,
        variant: FsContentVariant = FsContentVariant.ORIGINAL,
        policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE,
    ): FsResult<FsRead<ContentRef>>

    /** Local-first bounded stream. Remote results remain incomplete until fully persisted. */
    suspend fun open(
        path: AccessPath,
        variant: FsContentVariant = FsContentVariant.ORIGINAL,
        policy: ReadPolicy = ReadPolicy.LOCAL_THEN_ONLINE,
    ): FsResult<FsRead<RemoteContent>> = FsResult.Failure(FsError.RemoteFailure("streaming_unavailable"))

    suspend fun write(destination: AccessPath, fileName: String, source: BinarySource): FsResult<Unit> =
        FsResult.Failure(FsError.RemoteFailure("upload_unavailable"))

    suspend fun pinOffline(
        path: AccessPath,
        variants: Set<FsContentVariant> = setOf(FsContentVariant.ORIGINAL),
    ): FsResult<OfflineReceipt>

    suspend fun removeOffline(path: AccessPath): FsResult<Unit>

    /** Remote deletion; use removeOffline to remove only the local offline copy. */
    suspend fun delete(path: AccessPath, permanent: Boolean = false): FsResult<FsMutationReceipt> =
        delete(listOf(path), permanent = permanent)

    suspend fun delete(paths: List<AccessPath>, permanent: Boolean = false): FsResult<FsMutationReceipt>

    /** Restore a top-level trash entry, never an arbitrary descendant of one. */
    suspend fun restore(path: AccessPath, overwrite: Boolean = false): FsResult<FsMutationReceipt> =
        restore(listOf(path), overwrite = overwrite)

    suspend fun restore(paths: List<AccessPath>, overwrite: Boolean = false): FsResult<FsMutationReceipt>
}

/** Local account access uses the same read policies and publication rules as online Fs. */
class LocalOnlyFileSystem(
    local: FsLocalStore,
    clock: () -> Long,
    logger: Logger? = null,
) : FileSystem by DefaultFileSystem(
    scope = local.scope,
    local = local,
    remote = object : FsRemoteSource {
        override val scope = local.scope
        override suspend fun directory(path: AccessPath, options: FsListOptions) = FsResult.Failure(FsError.OfflineNotCached)
        override suspend fun stat(path: AccessPath) = FsResult.Failure(FsError.OfflineNotCached)
        override suspend fun read(path: AccessPath, variant: FsContentVariant) = FsResult.Failure(FsError.OfflineNotCached)
        override suspend fun delete(paths: List<AccessPath>, permanent: Boolean) = FsResult.Failure(FsError.OnlineRequired)
        override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean) = FsResult.Failure(FsError.OnlineRequired)
    },
    network = object : FsNetworkState { override suspend fun isOnline() = false },
    clock = clock,
    logger = logger,
)

/**
 * Default orchestration. The remote source is already account-scoped and is
 * responsible for route selection, retries and streaming. This class only
 * defines local-first semantics and publication ordering.
 */
class DefaultFileSystem(
    override val scope: AccountScope,
    private val local: FsLocalStore,
    private val remote: FsRemoteSource,
    private val network: FsNetworkState,
    private val clock: () -> Long = { 0L },
    private val logger: Logger? = null,
    private val nativeContent: FsNativeContentAccess? = null,
) : FileSystem {
    init {
        require(scope == local.scope && scope == remote.scope) { "Fs account scope mismatch" }
        require(nativeContent == null || nativeContent.scope == scope) { "Fs native content scope mismatch" }
    }

    // A read started before a mutation must not republish its old cache afterwards.
    private val operationLock = Mutex()
    private val mutationLock = Mutex()
    private var contentGeneration = 0L
    private val resourceLocks = com.hea.cli.common.storage.ResourceLocks<Pair<AccessPath, FsContentVariant>>()

    override fun directoryUpdates(path: AccessPath, options: FsListOptions): Flow<FsDirectoryUpdate> = flow {
        val normalized = path.normalized()
        val (saved, generation) = operationLock.withLock { local.directory(normalized, options) to contentGeneration }
        val cached = saved?.copy(source = FsSource.LOCAL, stale = true)
        // Emit before checking the network or waiting for any RPC.
        if (cached != null) emit(FsDirectoryUpdate(cached, refreshing = true))
        if (!network.isOnline()) {
            emit(FsDirectoryUpdate(cached, false, if (cached == null) FsError.OfflineNotCached else null))
            return@flow
        }
        // A slow/disconnected metadata request must not block access to saved child directories or images.
        val result = remote.directory(normalized, options)
        currentCoroutineContext().ensureActive()
        val update = operationLock.withLock {
            if (generation != contentGeneration) return@withLock FsDirectoryUpdate(cached, false,
                FsError.RemoteFailure("metadata_invalidated"))
            when (result) {
                is FsResult.Failure -> FsDirectoryUpdate(cached, false, result.error)
                is FsResult.Success -> {
                    val value = result.value.copy(source = FsSource.REMOTE, cachedAtEpochMillis = clock(), stale = false)
                    val published = local.saveDirectory(value.copy(source = FsSource.LOCAL), options)
                    val cacheError = (published as? FsResult.Failure)?.error
                    if (cacheError != null) logger?.warn("fs.metadata_cache_write_failed", mapOf("operation" to "directory"))
                    FsDirectoryUpdate(value, false, cacheError = cacheError)
                }
            }
        }
        emit(update)
    }

    override suspend fun resource(path: AccessPath, variant: FsContentVariant, policy: ReadPolicy): FsResult<FsResource> =
        acquire(path,variant,policy,null)

    override suspend fun previewOriginal(path: AccessPath, version: PreviewVersion, policy: ReadPolicy): FsResult<FsResource> =
        acquire(path,FsContentVariant.ORIGINAL,policy,version)

    override suspend fun thumbnail(node: FsNode, policy: ReadPolicy): FsResult<FsResource> =
        acquire(node.path, FsContentVariant.THUMBNAIL, policy, null, node)

    private suspend fun acquire(path: AccessPath, variant: FsContentVariant, policy: ReadPolicy, version: PreviewVersion?,
                                thumbnail: FsNode? = null): FsResult<FsResource> {
        val native = nativeContent ?: return readResource(path, variant, policy)
        val normalized = path.normalized()
        return resourceLocks.withResource(normalized to variant) resourceLock@{
            if (policy != ReadPolicy.ONLINE_ONLY) {
                val cached = operationLock.withLock {
                    // Compare inside the same path lock as download and atomic publication.
                    // A concurrent open observes the first caller's completed copy.
                    if (version != null && local is PreviewCacheIndex) {
                        val stored = local.originalVersion(normalized)
                            ?: local.stat(normalized)?.value?.let(PreviewFiles::version)
                        if (stored == null && policy != ReadPolicy.LOCAL_ONLY ||
                            stored != null && !stored.matches(version)) return@withLock null
                    }
                    val hit = if (thumbnail == null) local.retainedContent(normalized, variant)
                        else local.retainedThumbnail(thumbnail, policy == ReadPolicy.LOCAL_ONLY)
                    hit?.let { retained ->
                        when (retained) {
                            is FsResult.Failure -> retained
                            is FsResult.Success -> if (native.acquireRetained(retained.value.value))
                                FsResult.Success(FsResource(retained.value.value, FsSource.LOCAL, true))
                            else null // A concurrent clear retired the file; follow the ordinary miss path.
                        }
                    }
                }
                if (cached != null) {
                    logger?.debug("fs.resource.cache_hit", mapOf("variant" to variant.name))
                    return@resourceLock cached
                }
            }
            logger?.debug("fs.resource.cache_miss", mapOf("variant" to variant.name))
            if (policy == ReadPolicy.LOCAL_ONLY || !network.isOnline()) return@resourceLock FsResult.Failure(FsError.OfflineNotCached)
            val generation = operationLock.withLock { contentGeneration }
            val fetched = when (val result = native.fetchNative(normalized, variant)) {
                is FsResult.Failure -> return@resourceLock result
                is FsResult.Success -> result.value
            }
            var handedToCaller = false
            try {
                currentCoroutineContext().ensureActive()
                val result = operationLock.withLock {
                    if (generation != contentGeneration) return@withLock FsResult.Failure(FsError.RemoteFailure("content_invalidated"))
                    if (version?.bytes != null && version.bytes != fetched.sizeBytes)
                        return@withLock FsResult.Failure(FsError.RemoteFailure("content_invalidated"))
                    val stamp = version ?: if (variant == FsContentVariant.ORIGINAL && local is PreviewCacheIndex)
                        local.stat(normalized)?.value?.let(PreviewFiles::version) else null
                    val saved = native.retainNative(normalized, variant,
                        when {
                            thumbnail != null -> fetched.copy(thumbnailSource = thumbnail)
                            stamp != null -> fetched.copy(previewVersion = stamp)
                            else -> fetched
                        })
                    if (saved is FsResult.Failure && (saved.error as? FsError.RemoteFailure)?.reason in setOf("content_invalidated", "unauthenticated")) return@withLock saved
                    val retained = saved is FsResult.Success
                    val fields = mapOf("variant" to variant.name, "contentBytes" to fetched.sizeBytes.toString())
                    if (retained) logger?.info("fs.native_content_cached", fields)
                    else logger?.warn("fs.native_content_transient", fields)
                    // Display succeeds even when offline persistence fails. Never claim it is retained.
                    FsResult.Success(FsResource(fetched.ref, FsSource.REMOTE, retained))
                }
                currentCoroutineContext().ensureActive()
                handedToCaller = result is FsResult.Success
                result
            } finally {
                if (!handedToCaller) withContext(NonCancellable) { native.releaseNative(fetched.ref) }
            }
        }
    }

    override suspend fun releaseResource(resource: FsResource) {
        withContext(NonCancellable) { nativeContent?.releaseNative(resource.ref) }
    }

    override suspend fun list(path: AccessPath, options: FsListOptions, policy: ReadPolicy): FsResult<FsRead<FsDirectory>> =
        readLocalThenRemote(
            policy = policy,
            operation = "directory",
            localRead = { local.directory(path.normalized(), options) },
            remoteRead = { remote.directory(path.normalized(), options) },
            publish = { local.saveDirectory(it, options) },
        )

    override suspend fun stat(path: AccessPath, policy: ReadPolicy): FsResult<FsRead<FsNode>> =
        readLocalThenRemote(
            policy = policy,
            operation = "stat",
            localRead = { local.stat(path.normalized()) },
            remoteRead = { remote.stat(path.normalized()) },
            publish = { local.saveStat(it) },
        )

    override suspend fun read(path: AccessPath, variant: FsContentVariant, policy: ReadPolicy): FsResult<FsRead<ContentRef>> {
        if (local !is FsStreamingStore) return operationLock.withLock { readContent(path, variant, policy) }
        // The streaming store publishes through open's generation check. Never block metadata
        // requests behind a whole file download, otherwise RPC cannot preempt bulk transfers.
        val opened = when (val result = open(path, variant, policy)) {
            is FsResult.Failure -> return result
            is FsResult.Success -> result.value
        }
        if (opened.source != FsSource.LOCAL) {
            val reader = opened.value.source.open()
            try {
                while (reader.read(65_536) != null) kotlinx.coroutines.currentCoroutineContext().ensureActive()
            } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { reader.close() } }
        }
        return operationLock.withLock {
            val content = local.content(path.normalized(), variant)?.takeIf { it.complete }
                ?: return@withLock FsResult.Failure(FsError.LocalContentMissing)
            FsResult.Success(content.copy(source = opened.source))
        }
    }

    private suspend fun readContent(path: AccessPath, variant: FsContentVariant, policy: ReadPolicy): FsResult<FsRead<ContentRef>> {
        val normalized = path.normalized()
        if (policy != ReadPolicy.ONLINE_ONLY) {
            local.retainedContent(normalized, variant)?.let { hit ->
                logger?.debug("fs.cache_hit", mapOf("operation" to "read", "variant" to variant.name))
                return hit
            }
        }
        logger?.debug("fs.cache_miss", mapOf("operation" to "read", "variant" to variant.name))
        if (policy == ReadPolicy.LOCAL_ONLY || !network.isOnline()) {
            logger?.info("fs.offline_not_cached", mapOf("operation" to "read", "variant" to variant.name))
            return FsResult.Failure(FsError.OfflineNotCached)
        }
        logger?.debug("fs.remote_read_started", mapOf("operation" to "read", "variant" to variant.name))
        return when (val fetched = remote.read(normalized, variant)) {
            is FsResult.Failure -> {
                logger?.warn("fs.remote_read_failed", mapOf("operation" to "read", "variant" to variant.name,
                    "reason" to fsErrorCode(fetched.error)))
                fetched
            }
            is FsResult.Success -> {
                if (!fetched.value.complete) return FsResult.Failure(FsError.RemoteFailure("incomplete_content"))
                when (val saved = local.saveContent(normalized, variant, fetched.value.value, offline = local.retainOrdinaryReads)) {
                    is FsResult.Failure -> {
                        logger?.warn("fs.content_cache_write_failed", mapOf("variant" to variant.name,
                            "reason" to fsErrorCode(saved.error)))
                        saved
                    }
                    is FsResult.Success -> {
                        logger?.info("fs.remote_content_cached", mapOf("variant" to variant.name,
                            "contentBytes" to fetched.value.value.sizeBytes.toString()))
                        if (!saved.value.complete) return FsResult.Failure(FsError.LocalContentMissing)
                        FsResult.Success(saved.value.copy(source = FsSource.REMOTE, cachedAtEpochMillis = clock(), stale = false, complete = true))
                    }
                }
            }
        }
    }

    override suspend fun open(path: AccessPath, variant: FsContentVariant, policy: ReadPolicy): FsResult<FsRead<RemoteContent>> {
        val store = local as? FsStreamingStore
            ?: return FsResult.Failure(FsError.RemoteFailure("streaming_unavailable"))
        val normalized = path.normalized()
        val (cached, generation) = operationLock.withLock {
            if (policy == ReadPolicy.ONLINE_ONLY) contentGeneration++
            val retained = if (policy != ReadPolicy.ONLINE_ONLY) local.retainedContent(normalized, variant) else null
            val result = when (retained) {
                null -> null
                is FsResult.Failure -> retained
                is FsResult.Success -> {
                    val protected = retained.value
                    val source = store.source(protected.value)
                    FsResult.Success(FsRead(RemoteContent(source, source.sizeBytes),
                        FsSource.LOCAL, protected.cachedAtEpochMillis, protected.stale, complete = true))
                }
            }
            result to contentGeneration
        }
        if (cached != null) return cached
        if (policy == ReadPolicy.LOCAL_ONLY || !network.isOnline())
            return FsResult.Failure(FsError.OfflineNotCached)
        // HEAD/route validation may be slow too. Neither headers nor streaming bytes own
        // the account metadata lock; only the final index publication does.
        return when (val fetched = remote.read(normalized, variant)) {
            is FsResult.Failure -> fetched
            is FsResult.Success -> {
                currentCoroutineContext().ensureActive()
                val value = fetched.value.value
                val source = RetainingSource(value,
                    begin = { store.beginContent(normalized, variant, value) },
                    publish = { writer -> operationLock.withLock {
                        check(generation == contentGeneration) { "content_invalidated" }
                        writer.commit()
                    } })
                FsResult.Success(fetched.value.copy(value = value.copy(source = source), source = FsSource.REMOTE, complete = false))
            }
        }
    }

    override suspend fun write(destination: AccessPath, fileName: String, source: BinarySource): FsResult<Unit> {
        if (fileName.isBlank() || fileName in setOf(".", "..") || fileName.any { it == '/' || it == '\\' || it.code < 32 })
            return FsResult.Failure(FsError.InvalidPath("invalid_file_name"))
        if (!network.isOnline()) return FsResult.Failure(FsError.OnlineRequired)
        val uploader = remote as? FsUploadRemote
            ?: return FsResult.Failure(FsError.RemoteFailure("upload_unavailable"))
        // Never hold the metadata mutex throughout an upload: JSON-RPC must remain responsive.
        val result = uploader.upload(destination.normalized(), fileName, source)
        if (result is FsResult.Success) operationLock.withLock {
            contentGeneration++
            val saved = local.invalidate(FsInvalidation(emptySet(), setOf(destination.normalized())))
            if (saved is FsResult.Failure) logger?.warn("fs.upload_cache_invalidation_failed")
        }
        return result
    }

    override suspend fun pinOffline(path: AccessPath, variants: Set<FsContentVariant>): FsResult<OfflineReceipt> {
        if (variants.isEmpty()) return FsResult.Failure(FsError.InvalidPath("at least one content variant is required"))
        logger?.info("fs.offline_pin_started", mapOf("variantCount" to variants.size.toString()))
        val normalized = path.normalized()
        for (variant in variants) {
            when (val result = read(normalized, variant, ReadPolicy.LOCAL_THEN_ONLINE)) {
                is FsResult.Failure -> return result
                is FsResult.Success -> Unit
            }
            if (!local.retainOrdinaryReads) {
                val pinned = local.retainOffline(normalized, variant)
                if (pinned is FsResult.Failure) return pinned
            }
        }
        logger?.info("fs.offline_pin_completed", mapOf("variantCount" to variants.size.toString()))
        return FsResult.Success(OfflineReceipt(normalized, variants, clock()))
    }

    override suspend fun removeOffline(path: AccessPath): FsResult<Unit> = operationLock.withLock {
        contentGeneration++
        local.removeOffline(path.normalized()).also {
            logger?.info("fs.offline_removed", mapOf("success" to (it is FsResult.Success).toString()))
        }
    }

    override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> =
        mutationLock.withLock { mutate(paths, "delete") { remote.delete(it, permanent = permanent) } }

    override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> =
        mutationLock.withLock { mutate(paths, "restore") { remote.restore(it, overwrite = overwrite) } }

    /** Existing account API mutations must use the same cache publication fence as Fs writes.
     * The callback runs once; even cancellation/response loss can follow a committed server write.
     */
    suspend fun mutateMetadata(change: FsInvalidation, block: suspend () -> Unit): FsResult<Unit> =
        mutationLock.withLock {
            if (!network.isOnline()) return@withLock FsResult.Failure(FsError.OnlineRequired)
            operationLock.withLock { contentGeneration++ }
            try {
                block()
                FsResult.Success(Unit)
            } finally {
                withContext(NonCancellable) {
                    operationLock.withLock {
                        contentGeneration++
                        if (local.invalidate(change) is FsResult.Failure)
                            logger?.warn("fs.metadata_mutation_cache_invalidation_failed")
                    }
                }
            }
        }

    private suspend fun mutate(
        paths: List<AccessPath>,
        operation: String,
        remoteMutation: suspend (List<AccessPath>) -> FsResult<FsMutationReceipt>,
    ): FsResult<FsMutationReceipt> {
        if (paths.isEmpty()) return FsResult.Failure(FsError.InvalidPath("at least one path is required"))
        val normalized = paths.map { it.normalized() }.distinct()
        if (!network.isOnline()) {
            logger?.info("fs.mutation_online_required", mapOf("operation" to operation))
            return FsResult.Failure(FsError.OnlineRequired)
        }
        operationLock.withLock { contentGeneration++ }
        logger?.info("fs.mutation_started", mapOf("operation" to operation, "count" to normalized.size.toString()))
        return when (val result = remoteMutation(normalized)) {
            is FsResult.Failure -> {
                val uncertain = result.error as? FsError.MutationUncertain
                if (uncertain != null) {
                    val invalidated = operationLock.withLock { contentGeneration++; local.invalidate(uncertain.invalidation) }
                    if (invalidated is FsResult.Failure) {
                        logger?.warn("fs.cache_invalidation_failed", mapOf("operation" to operation,
                            "reason" to fsErrorCode(invalidated.error)))
                    }
                }
                logger?.warn("fs.mutation_failed", mapOf("operation" to operation, "reason" to fsErrorCode(result.error)))
                result
            }
            is FsResult.Success -> when (val invalidated = operationLock.withLock { contentGeneration++; local.invalidate(result.value.invalidation) }) {
                is FsResult.Failure -> {
                    logger?.warn("fs.cache_invalidation_failed", mapOf("operation" to operation,
                        "reason" to fsErrorCode(invalidated.error)))
                    FsResult.Success(result.value.copy(cacheError = invalidated.error))
                }
                is FsResult.Success -> {
                    logger?.info("fs.mutation_completed", mapOf("operation" to operation, "count" to normalized.size.toString()))
                    result
                }
            }
        }
    }

    private suspend fun <T> readLocalThenRemote(
        policy: ReadPolicy,
        operation: String,
        localRead: suspend () -> FsRead<T>?,
        remoteRead: suspend () -> FsResult<FsRead<T>>,
        publish: suspend (FsRead<T>) -> FsResult<Unit>,
    ): FsResult<FsRead<T>> {
        val generation = operationLock.withLock { contentGeneration }
        if (policy != ReadPolicy.ONLINE_ONLY) {
            localRead()?.let {
                logger?.debug("fs.cache_hit", mapOf("operation" to operation, "source" to it.source.name,
                    "stale" to it.stale.toString()))
                return FsResult.Success(it)
            }
        }
        logger?.debug("fs.cache_miss", mapOf("operation" to operation))
        if (policy == ReadPolicy.LOCAL_ONLY || !network.isOnline()) {
            logger?.info("fs.offline_not_cached", mapOf("operation" to operation))
            return FsResult.Failure(FsError.OfflineNotCached)
        }
        logger?.debug("fs.remote_read_started", mapOf("operation" to operation))
        return when (val fetched = remoteRead()) {
            is FsResult.Failure -> {
                logger?.warn("fs.remote_read_failed", mapOf("operation" to operation,
                    "reason" to fsErrorCode(fetched.error)))
                fetched
            }
            is FsResult.Success -> {
                val remoteValue = fetched.value.copy(source = FsSource.REMOTE, cachedAtEpochMillis = clock())
                when (val saved = operationLock.withLock {
                    if (contentGeneration != generation) FsResult.Failure(FsError.RemoteFailure("metadata_invalidated"))
                    else publish(remoteValue.copy(source = FsSource.LOCAL))
                }) {
                    is FsResult.Failure -> {
                        logger?.warn("fs.metadata_cache_write_failed", mapOf("operation" to operation,
                            "reason" to fsErrorCode(saved.error)))
                        saved
                    }
                    is FsResult.Success -> {
                        logger?.info("fs.remote_metadata_cached", mapOf("operation" to operation,
                            "source" to "REMOTE"))
                        FsResult.Success(remoteValue)
                    }
                }
            }
        }
    }

    private fun fsErrorCode(error: FsError): String = when (error) {
        FsError.OfflineNotCached -> "offline_not_cached"
        FsError.OnlineRequired -> "online_required"
        FsError.LocalContentMissing -> "local_content_missing"
        is FsError.RemoteFailure -> "remote_failure"
        is FsError.InvalidPath -> "invalid_path"
        is FsError.MutationUncertain -> "mutation_uncertain"
    }
}
