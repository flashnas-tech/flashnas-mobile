package com.hea.cli.mobile.ui

import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.Endpoint
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.AccessPath
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.AndroidPlatformStorage
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/** Opt-in loopback stream from hub/tests/test_nvr_power_cycle.py. No login or personal media. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NvrLiveContinuityTest {
    @Test fun continuouslyRendersSyntheticHls(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.containsKey("syntheticHlsPort"))
        val port = requireNotNull(args.getString("syntheticHlsPort")).toInt()
        require(port in 1..65535)
        val duration = args.getString("observeSeconds", "180").toLong()
        require(duration in 10..600)
        val origin = "http://127.0.0.1:$port"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = AccountScope(ServerIdentity("live-synthetic"), "fixture")
        val locations = (AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
        val route = VerifiedRoute(Endpoint("fixture", scope.server, ServiceEntry(origin, AccessKind.LOCAL_NETWORK)), "loopback")
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
        val http = AtomicInteger()
        val logger = Logger("nvr.continuity") { if (it.event == "playback.http_headers") http.incrementAndGet() }
        val resolver = AndroidStreamingMediaResolver { _, _ ->
            Outcome.Success(AndroidStreamingMedia("$origin/index.m3u8", emptyMap(), "fixture", route, client, "application/x-mpegURL"))
        }
        val playback = AndroidPlayback(context, null, AndroidContentAccess(context, locations), resolver, logger) {}
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            try {
                withContext(Dispatchers.Main) {
                    val native = playback.nativePlayer()
                    var first = 0L
                    var stalls = 0
                    var since = 0L
                    var stalled = 0L
                    val start = SystemClock.elapsedRealtime()
                    native.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            if (first == 0L) first = SystemClock.elapsedRealtime()
                        }
                        override fun onPlaybackStateChanged(state: Int) {
                            val now = SystemClock.elapsedRealtime()
                            if (state == Player.STATE_BUFFERING && first > 0 && since == 0L) {
                                since = now
                                stalls++
                            } else if (state != Player.STATE_BUFFERING && since > 0) {
                                stalled += now - since
                                since = 0L
                            }
                        }
                    })
                    activity.onActivity { host ->
                        host.setContentView(PlayerView(host).apply {
                            player = native
                            useController = false
                            keepScreenOn = true
                        })
                    }
                    assertTrue(playback.load(PlaybackRequest(PlaybackSource.File(AccessPath("/index.m3u8")))) is Outcome.Success)
                    withTimeout(30_000) {
                        while (first == 0L) {
                            check(native.playerError == null) { native.playerError!!.errorCodeName }
                            delay(100)
                        }
                    }
                    var frames = 0
                    var longestFreeze = 0L
                    var lastFrame = first
                    while (SystemClock.elapsedRealtime() - first < duration * 1000) {
                        delay(200)
                        check(native.playerError == null) { native.playerError!!.errorCodeName }
                        val count = native.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                        val now = SystemClock.elapsedRealtime()
                        longestFreeze = maxOf(longestFreeze, now - lastFrame)
                        if (count > frames) lastFrame = now
                        frames = count
                    }
                    if (since > 0) stalled += SystemClock.elapsedRealtime() - since
                    val stats = "firstMs=${first-start} rendered=$frames requests=${http.get()} stalls=$stalls stalledMs=$stalled maxFrameGapMs=$longestFreeze"
                    InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("hlsStats", stats) })
                    assertTrue(stats, native.isPlaying && native.videoSize.width > 0 && frames >= duration * 8)
                    assertEquals(stats, 0, stalls)
                    assertTrue(stats, longestFreeze < 2000)
                }
            } finally {
                playback.close()
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
        }
    }
}
