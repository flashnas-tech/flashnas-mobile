package com.hea.cli.mobile.media

import com.hea.cli.fs.AccessPath
import com.hea.cli.fs.ContentRef
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.flow.StateFlow

sealed interface PlaybackSource {
    data class Local(val content: ContentRef) : PlaybackSource
    /** Resolve through the account FS/cache and verified network route. */
    data class File(val path: AccessPath, val expectedRevision: String? = null, val motionVideo: Boolean = false, val compatible: Boolean = false) : PlaybackSource
}
data class PlaybackRequest(val source: PlaybackSource, val startAtMillis: Long = 0, val playWhenReady: Boolean = true) {
    init { require(startAtMillis >= 0) }
}
enum class PlaybackPhase { EMPTY, PREPARING, BUFFERING, READY, ENDED, FAILED, CLOSED }
data class PlaybackState(
    val phase: PlaybackPhase = PlaybackPhase.EMPTY,
    val playing: Boolean = false,
    val positionMillis: Long = 0,
    val durationMillis: Long? = null,
    val bufferedPositionMillis: Long = 0,
    val speed: Float = 1f,
    val failureCode: String? = null,
)
interface Playback {
    val state: StateFlow<PlaybackState>
    suspend fun load(request: PlaybackRequest): Outcome<Unit>
    suspend fun play(): Outcome<Unit>
    suspend fun pause(): Outcome<Unit>
    suspend fun seek(positionMillis: Long): Outcome<Unit>
    suspend fun speed(value: Float): Outcome<Unit>
    suspend fun stop(): Outcome<Unit>
    suspend fun close()
}
