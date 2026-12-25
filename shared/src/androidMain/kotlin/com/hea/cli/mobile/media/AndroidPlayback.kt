package com.hea.cli.mobile.media

import android.content.Context
import android.view.Surface
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.fs.*
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.net.URI
import kotlin.coroutines.resume

/** Wire adapter supplies an authenticated URL only after route identity verification. */
data class AndroidStreamingMedia(
    val url: String,
    val headers: Map<String, String>,
    val revision: String,
    val route: VerifiedRoute,
    val http: OkHttpClient,
    val mimeType: String? = null,
    /** Optional owner hook for route-specific clients supplied by a wire adapter. */
    val release: (() -> Unit)? = null,
    val authenticationFailed: (suspend () -> Unit)? = null,
)
fun interface AndroidStreamingMediaResolver {
    suspend fun resolve(source: PlaybackSource.File, failedRoute: VerifiedRoute?): Outcome<AndroidStreamingMedia>
}

/** No PlayerView, codec bundle or independent disk cache. Media3 uses OS hardware decoders. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class AndroidPlayback(
    context: Context,
    private val files: FileSystem?,
    private val content: AndroidContentAccess,
    private val streaming: AndroidStreamingMediaResolver?,
    private val logger: Logger,
    private val checkOpen: () -> Unit,
) : Playback {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val mutable = MutableStateFlow(PlaybackState())
    override val state = mutable.asStateFlow()
    private var player: ExoPlayer? = null
    private var request: PlaybackRequest? = null
    private var remote: AndroidStreamingMedia? = null
    val videoPolicy = VideoPlaybackPolicy()
    private var generation = 0L
    private var reconnects = 0
    private var retryJob: Job? = null
    private var closed = false
    private var localLease: AutoCloseable? = null
    private var remoteRelease: (() -> Unit)? = null
    private var guardedRemote: OkHttpClient? = null
    private var controllerFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    private fun releaseRemoteClient() {
        guardedRemote?.let { guarded ->
            // Playback owns its dispatcher; sibling RPCs/downloads must not be cancelled.
            guarded.dispatcher.cancelAll()
            guarded.dispatcher.executorService.shutdown()
            guardedRemote = null
        }
        val release = remoteRelease ?: return
        remoteRelease = null
        try { release() } catch (error: Exception) {
            logger.warn("playback.route_client_release_failed", mapOf("type" to error.javaClass.simpleName))
        }
    }

    /** Platform MediaSession/surface bridges must call on the main thread. */
    fun nativePlayer(): ExoPlayer {
        check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper()); checkOpen(); check(!closed)
        return player ?: ExoPlayer.Builder(context).setLoadControl(DefaultLoadControl.Builder()
            .setBufferDurationsMs(3_000, 15_000, 750, 1_500).setTargetBufferBytes(6 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false).build()).build().also { native ->
            player = native
            native.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            native.setHandleAudioBecomingNoisy(true)
            native.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) { snapshot() }
                override fun onPlayerError(error: PlaybackException) {
                    val detail = playbackFailureFields(error)
                    logger.warn("playback.error", detail + mapOf("code" to error.errorCode.toString(),
                        "resultReason" to (detail["code"] ?: "media_io_failed"),
                        "entryKind" to (remote?.route?.endpoint?.entry?.kind?.name ?: "PENDING")))
                    generateSequence<Throwable>(error) { it.cause }.take(8)
                        .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                        .firstOrNull()?.let { logger.warn("playback.http_rejected", mapOf("httpStatus" to it.responseCode.toString())) }
                    val original = request
                    val failed = remote
                    val rejected = generateSequence<Throwable>(error) { it.cause }
                        .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                        .any { it.responseCode == 401 }
                    if (rejected && failed?.authenticationFailed != null) {
                        scope.launch { failed.authenticationFailed.invoke() }
                    }
                    val epoch = generation
                    val decoderFailure = error.errorCode in setOf(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, PlaybackException.ERROR_CODE_DECODING_FAILED,
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
                    if (videoPolicy.fallback(decoderFailure, canAdapt)) {
                        retryJob?.cancel()
                        retryJob = scope.launch { switchSource(true) }
                        return
                    }
                    val resumable = detail["code"] != "media_origin_rejected" && error.errorCode in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
                    if (resumable && original?.source is PlaybackSource.File && failed != null && reconnects < 3 && streaming != null) {
                        reconnects++
                        retryJob?.cancel()
                        val position = native.currentPosition
                        val ready = native.playWhenReady
                        retryJob = scope.launch {
                            delay(500L * reconnects)
                            val resolved = try { streaming.resolve(original.source, failed.route) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { Outcome.Failure(ProtocolFailure.Unavailable) }
                            if (closed || epoch != generation) return@launch
                            if (resolved is Outcome.Success && resolved.value.revision == failed.revision) {
                                installRemote(resolved.value, position, ready); logger.info("playback.route_resumed", mapOf("kind" to resolved.value.route.endpoint.entry.kind.name))
                            } else mutable.value = mutable.value.copy(phase = PlaybackPhase.FAILED, playing = false, failureCode = "playback_resume_revision_or_route")
                        }
                    } else mutable.value = mutable.value.copy(phase = PlaybackPhase.FAILED, playing = false, failureCode = "media3_${error.errorCode}")
                }
            })
            scope.launch { while (isActive) { snapshot(); delay(500) } }
        }
    }
    override suspend fun load(request: PlaybackRequest): Outcome<Unit> = mutex.withLock {
        withContext(Dispatchers.Main.immediate) {
            checkOpen(); check(!closed); generation++; reconnects = 0; retryJob?.cancel()
            val epoch = generation
            player?.stop(); player?.clearMediaItems()
            this@AndroidPlayback.request = request; remote = null
            videoPolicy.select(false)
            localLease?.close(); localLease = null
            releaseRemoteClient()
            mutable.value = PlaybackState(phase = PlaybackPhase.PREPARING)
            val local = when (val source = request.source) {
                is PlaybackSource.Local -> source.content
                // An original-image cache entry is not an extracted motion-video resource.
                is PlaybackSource.File -> when (val cached = if (source.motionVideo || source.compatible) null else files?.read(source.path, policy = ReadPolicy.LOCAL_ONLY)) {
                    is FsResult.Success -> cached.value.value
                    else -> null
                }
            }
            if (local != null) {
                if (closed || epoch != generation) return@withContext Outcome.Failure(ProtocolFailure.Conflict)
                localLease = content.lease(local)
                val native = nativePlayer()
                val item = MediaItem.fromUri(content.uri(local))
                native.setMediaSource(DefaultMediaSourceFactory(DefaultDataSource.Factory(context)).createMediaSource(item), request.startAtMillis)
                native.prepare(); native.playWhenReady = request.playWhenReady
                Outcome.Success(Unit)
            } else {
                val source = request.source as? PlaybackSource.File ?: return@withContext Outcome.Failure(ProtocolFailure.NotFound)
                when (val resolved = streaming?.resolve(source, null) ?: Outcome.Failure(ProtocolFailure.Unavailable)) {
                    is Outcome.Failure -> { mutable.value = mutable.value.copy(phase = PlaybackPhase.FAILED, failureCode = "playback_source_unavailable"); resolved }
                    is Outcome.Success -> {
                        if (closed || epoch != generation || source.expectedRevision != null && source.expectedRevision != resolved.value.revision) Outcome.Failure(ProtocolFailure.Conflict)
                        else { installRemote(resolved.value, request.startAtMillis, request.playWhenReady); Outcome.Success(Unit) }
                    }
                }
            }
        }
    }
    val canAdapt: Boolean get() {
        val source = request?.source as? PlaybackSource.File ?: return false
        if (streaming == null || remote?.mimeType == "application/x-mpegURL") return false
        return source.motionVideo || remote?.mimeType?.startsWith("video/") == true ||
            (localLease != null && source.expectedRevision != null)
    }
    suspend fun switchSource(compatible: Boolean) = withContext(Dispatchers.Main.immediate) {
        val previous = request ?: return@withContext
        val source = previous.source as? PlaybackSource.File ?: return@withContext
        if (closed || !canAdapt) return@withContext
        val target = source.copy(compatible = compatible)
        val epoch = ++generation
        val native = nativePlayer()
        val revision = remote?.revision ?: source.expectedRevision
        mutable.value = mutable.value.copy(phase = PlaybackPhase.PREPARING, failureCode = null)
        val resolved = try { streaming?.resolve(target, null) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Outcome.Failure(ProtocolFailure.Unavailable) }
        if (closed || generation != epoch) {
            (resolved as? Outcome.Success)?.value?.release?.invoke()
            return@withContext
        }
        if (resolved is Outcome.Success && resolved.value.revision == revision) {
            videoPolicy.select(compatible)
            request = previous.copy(source = target)
            installRemote(resolved.value, native.currentPosition.coerceAtLeast(0), native.playWhenReady)
            localLease?.close(); localLease = null
        } else {
            (resolved as? Outcome.Success)?.value?.release?.invoke()
            mutable.value = mutable.value.copy(phase = PlaybackPhase.FAILED, failureCode = "playback_source_unavailable")
        }
    }
    private fun installRemote(value: AndroidStreamingMedia, position: Long, ready: Boolean) {
        val origin = URI(value.route.endpoint.entry.address)
        val url = URI(value.url)
        require(origin.scheme == url.scheme && origin.rawAuthority == url.rawAuthority &&
            origin.userInfo == null && url.userInfo == null) { "unverified playback origin" }
        require(!value.http.followRedirects && !value.http.followSslRedirects) { "playback redirects must be explicitly verified" }
        remote = value
        releaseRemoteClient()
        remoteRelease = value.release
        // HLS/DASH manifests may name absolute child URLs. Authorization must never reach
        // a different origin, and a remote manifest must not open local file/content URIs.
        val guarded = playbackHttpClient(value.http, value.route.endpoint.entry.address, logger)
        guardedRemote = guarded
        val factory = OkHttpDataSource.Factory(guarded).setDefaultRequestProperties(value.headers)
        val native = nativePlayer()
        native.setMediaSource(DefaultMediaSourceFactory(factory).createMediaSource(MediaItem.Builder().setUri(value.url).setMimeType(value.mimeType).build()), position)
        native.prepare(); native.playWhenReady = ready
    }
    private fun snapshot() {
        val native = player ?: return
        if (closed || native.playerError != null) return
        mutable.value = PlaybackState(when (native.playbackState) {
            Player.STATE_BUFFERING -> PlaybackPhase.BUFFERING
            Player.STATE_READY -> PlaybackPhase.READY
            Player.STATE_ENDED -> PlaybackPhase.ENDED
            else -> PlaybackPhase.EMPTY
        }, native.isPlaying, native.currentPosition.coerceAtLeast(0), native.duration.takeIf { it != C.TIME_UNSET && it >= 0 },
            native.bufferedPosition.coerceAtLeast(0), native.playbackParameters.speed)
    }
    private suspend fun control(block: (ExoPlayer) -> Unit): Outcome<Unit> = withContext(Dispatchers.Main.immediate) {
        checkOpen(); if (closed) Outcome.Failure(ProtocolFailure.Unavailable) else { block(nativePlayer()); snapshot(); Outcome.Success(Unit) }
    }
    override suspend fun play() = control { it.play() }
    override suspend fun pause() = control { it.pause() }
    override suspend fun seek(positionMillis: Long): Outcome<Unit> { require(positionMillis >= 0); return control { it.seekTo(positionMillis) } }
    override suspend fun speed(value: Float): Outcome<Unit> { require(value.isFinite() && value in 0.25f..3f); return control { it.setPlaybackSpeed(value) } }
    override suspend fun stop(): Outcome<Unit> = control {
        generation++; retryJob?.cancel(); it.stop(); it.clearMediaItems()
        localLease?.close(); localLease = null
            releaseRemoteClient(); remote = null
    }
    /** Explicit host action connects the official MediaSessionService for background playback.
     * Media3 owns the media notification/audio foreground-service promotion and media controls.
     */
    suspend fun background(enabled: Boolean): Outcome<Unit> = withContext(Dispatchers.Main.immediate) {
        checkOpen(); if (closed) return@withContext Outcome.Failure(ProtocolFailure.Unavailable)
        if (!enabled) {
            controllerFuture?.let { MediaController.releaseFuture(it) }; controllerFuture = null
            context.stopService(android.content.Intent(context, AndroidPlaybackService::class.java))
            return@withContext Outcome.Success(Unit)
        }
        val future = controllerFuture ?: MediaController.Builder(context,
            SessionToken(context, android.content.ComponentName(context, AndroidPlaybackService::class.java))).buildAsync().also { controllerFuture = it }
        suspendCancellableCoroutine { continuation ->
            future.addListener({
                if (continuation.isActive) {
                    try { future.get(); continuation.resume(if (closed) Outcome.Failure(ProtocolFailure.Unavailable) else Outcome.Success(Unit)) }
                    catch (_: Exception) { continuation.resume(Outcome.Failure(ProtocolFailure.Unavailable)) }
                }
            }, androidx.core.content.ContextCompat.getMainExecutor(context))
            continuation.invokeOnCancellation {
                scope.launch { if (controllerFuture === future) controllerFuture = null; MediaController.releaseFuture(future) }
            }
        }
    }
    suspend fun surface(surface: Surface?) = withContext(Dispatchers.Main.immediate) { nativePlayer().setVideoSurface(surface) }
    override suspend fun close() = withContext(Dispatchers.Main.immediate) {
        if (!closed) {
            closed = true; generation++; scope.cancel()
            controllerFuture?.let { MediaController.releaseFuture(it) }; controllerFuture = null
            context.stopService(android.content.Intent(context, AndroidPlaybackService::class.java))
            player?.release(); player = null; localLease?.close(); localLease = null
            releaseRemoteClient(); remote = null; request = null
            mutable.value = PlaybackState(phase = PlaybackPhase.CLOSED)
        }
    }
}
