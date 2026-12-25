package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.fs.AccessPath
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.task.AndroidTaskScheduler
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.URL
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AuthorizationPlaybackIntegrationTest {
    @Test fun peer401StopsNativeMedia3PlaybackAndClosesItsStream(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        check(runtime.currentAccount() == null && runtime.registry.selected().valueOrThrow() == null)
        val port = InstrumentationRegistry.getArguments().getString("fixturePort")!!.toInt()
        require(port in 1024..65535)
        suspend fun control(path: String) = withContext(Dispatchers.IO) {
            JSONObject(URL("http://127.0.0.1:$port/$path").openConnection().apply {
                connectTimeout = 2_000; readTimeout = 2_000
            }.getInputStream().bufferedReader().use { it.readText() })
        }
        check(control("stats").getInt("playbackOpened") == 0)
        control("allow")
        // Android 15 requires foreground visibility (or a media FGS) to grant audio focus.
        val activity = ActivityScenario.launch(MainActivity::class.java)
        val client = AndroidServerClient(runtime)
        assertFalse(client.login("http://127.0.0.1:$port", "fixture-user", "fixture-password"))
        val account = runtime.currentAccount()!!
        val scope = account.session.account.scope
        check(scope.server.deviceId.startsWith("ios-auth-"))
        val report = JSONObject().put("passed", false)
        var stage = "load"
        var observed: Playback? = null
        try {
            val player = account.player(account.fileSystem(), account.streamingMediaResolver())
            observed = player
            player.load(PlaybackRequest(PlaybackSource.File(AccessPath("/spaces/sp_a1b2c3/files/auth-playback.wav")))).valueOrThrow()
            stage = "wait_native_playback"
            withTimeout(15_000) { while (!player.state.value.playing || player.state.value.positionMillis < 250) delay(20) }
            val before = control("stats")
            assertEquals(1, before.getInt("playbackOpened"))
            assertEquals(0, before.getInt("playbackClosed"))
            report.put("positionBefore401", player.state.value.positionMillis)
            stage = "peer401"
            control("reject")
            val started = System.nanoTime()
            assertTrue(runCatching { client.refreshContext() }.isFailure)
            withTimeout(5_000) {
                while (player.state.value.phase != PlaybackPhase.CLOSED || runtime.currentAccount() != null) delay(10)
                while (control("stats").getInt("playbackClosed") != 1) delay(10)
            }
            assertFalse(player.state.value.playing)
            assertNull(runtime.sessions.load(scope).valueOrThrow()!!.credential)
            report.put("stopAndSocketCloseMillis", (System.nanoTime() - started) / 1_000_000)
                .put("phase", player.state.value.phase.name).put("stats", control("stats")).put("passed", true)
        } finally {
            report.put("lastStage", stage).put("lastPlaybackState", observed?.state?.value.toString())
            File(context.getExternalFilesDir(null), "auth-playback-${UUID.randomUUID()}.json").writeText(report.toString(2))
            control("allow")
            withTimeoutOrNull(5_000) {
                AndroidTaskScheduler(context).cancelAccount(scope)
                runtime.currentAccount()?.let { runtime.close(it.session) }
                runtime.credentials.remove(scope); runtime.sessions.remove(scope); runtime.registry.removeAccount(scope)
            }
            activity.close()
        }
    }
}
