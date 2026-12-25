package com.hea.cli.mobile.media

/** One instance per video, including its authenticated file revision. */
class VideoPlaybackPolicy {
    val rates = listOf(0.5f, 1f, 1.5f, 2f)
    var compatible = false
        private set
    private var attempted = false

    fun select(useCompatible: Boolean) {
        compatible = useCompatible
        attempted = useCompatible
    }

    fun fallback(decoderFailure: Boolean, remoteVideo: Boolean): Boolean {
        if (!decoderFailure || !remoteVideo || compatible || attempted) return false
        attempted = true
        return true
    }

    fun rateAt(index: Int): Float = rates[index]
    val rateCount: Int get() = rates.size
}

/** Each HEAD uses the current authorized transport. Cancellation stops this viewer's polling. */
internal suspend fun <T : Any> awaitCompatibleVideo(inspect: suspend () -> T?): T {
    while (true) {
        inspect()?.let { return it }
        kotlinx.coroutines.delay(2000)
    }
}
