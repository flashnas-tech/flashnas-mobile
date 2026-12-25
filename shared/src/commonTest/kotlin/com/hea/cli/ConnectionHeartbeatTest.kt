package com.hea.cli

import com.hea.cli.mobile.client.monitorConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionHeartbeatTest {
    @Test fun offlineMiniChecksCompatibilityOnceOnFirstRemoteCallAndRetriesRejection() = runTest {
        var checks = 0
        var writes = 0
        var compatible = false
        val host = com.hea.cli.mobile.miniapp.deferredMiniHost(com.hea.cli.mobile.miniapp.MiniHost { op, _ ->
            if (op == "write") {
                com.hea.cli.mobile.miniapp.DeferredMiniBackend.checkRequest()
                writes++
            }
            kotlinx.serialization.json.JsonNull
        }) {
            checks++
            com.hea.cli.mobile.miniapp.DeferredMiniBackend.checkRequest()
            check(compatible)
        }
        val params = kotlinx.serialization.json.buildJsonObject {}
        host.invoke("local", params)
        assertEquals(0, checks)
        assertFailsWith<IllegalStateException> { host.invoke("write", params) }
        assertEquals(0, writes)
        compatible = true
        coroutineScope { repeat(3) { launch { host.invoke("write", params) } } }
        assertEquals(2, checks)
        assertEquals(3, writes)
    }

    @Test fun cacheGateOnlyAllowsTheCheckingAccountAndItsChildren() = runTest {
        val first = com.hea.cli.mobile.client.NasReachability()
        val second = com.hea.cli.mobile.client.NasReachability()
        first.useCache(true)
        second.useCache(true)
        first.verify {
            assertTrue(coroutineScope { async { first.permitsRequest() }.await() })
            assertFalse(second.permitsRequest())
        }
        assertFalse(first.permitsRequest())
        first.useCache(false)
        assertTrue(first.permitsRequest())
    }

    @Test fun requestFailureWakesIdleProbeWithoutReplayingWrites() = runTest {
        val foreground=MutableStateFlow(true)
        val networks=MutableStateFlow("wifi")
        val failures=kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity=1)
        var calls=0
        val job=launch {monitorConnection(foreground,networks,failures) {calls++}}
        runCurrent();assertEquals(1,calls)
        failures.emit(Unit);runCurrent();assertEquals(1,calls)
        advanceTimeBy(1_000);runCurrent();assertEquals(2,calls)
        foreground.value=false;runCurrent()
        failures.emit(Unit);runCurrent();assertEquals(2,calls)
        job.cancelAndJoin()
    }
    @Test fun retryBurstsDoNotOverlapOrQueueExtraProbesAndFailureAllowsAnotherAttempt() = runTest {
        val reachability = com.hea.cli.mobile.client.NasReachability()
        reachability.useCache(true)
        val finish = List(3) { CompletableDeferred<Unit>() }
        var probes = 0
        var active = 0
        var peak = 0
        val job = launch {
            monitorConnection(MutableStateFlow(true), MutableStateFlow("wifi"), reachability.requests) {
                val index = probes++
                active++
                peak = maxOf(peak, active)
                try {
                    finish[index].await()
                    if (index < 2) error("unreachable")
                    reachability.useCache(false)
                } finally { active-- }
            }
        }
        try {
            runCurrent()
            for (index in 0..2) {
                assertEquals(index + 1, probes)
                assertEquals(1, active)
                repeat(10) { reachability.requestCheck() }
                finish[index].complete(Unit)
                runCurrent()
                advanceTimeBy(1_100)
                runCurrent()
                assertEquals(index + 1, probes)
                assertEquals(0, active)
                if (index < 2) {
                    assertTrue(reachability.cacheOnly.value)
                    repeat(10) { reachability.requestCheck() }
                    runCurrent()
                    advanceTimeBy(1_000)
                    runCurrent()
                }
            }
            assertEquals(1, peak)
            assertFalse(reachability.cacheOnly.value)
        } finally { job.cancelAndJoin() }
    }
    @Test fun foregroundNetworkAndFailureRetryAreBounded() = runTest {
        val foreground = MutableStateFlow(false)
        val networks = MutableStateFlow("a")
        var attempts = 0
        val job = launch { monitorConnection(foreground, networks) { attempts++; if(attempts == 1) error("offline") } }
        runCurrent(); assertEquals(0, attempts)
        foreground.value = true; runCurrent(); assertEquals(1, attempts)
        advanceTimeBy(30_000); runCurrent(); assertEquals(2, attempts)
        networks.value = "b"; runCurrent(); assertEquals(3, attempts)
        foreground.value = false; runCurrent()
        advanceTimeBy(90_000); runCurrent(); assertEquals(3, attempts)
        foreground.value = true; runCurrent(); assertEquals(4, attempts)
        job.cancelAndJoin()
    }
    @Test fun networkReplacementJoinsOldProbeAndLeavingStopsIt() = runTest {
        val foreground = MutableStateFlow(true)
        val networks = MutableStateFlow("a")
        var active = 0; var peak = 0; var started = 0
        val job = launch { monitorConnection(foreground, networks) {
            active++; started++; peak = maxOf(peak, active)
            try { awaitCancellation() } finally { active-- }
        } }
        runCurrent(); networks.value = "b"; runCurrent()
        assertEquals(2, started); assertEquals(1, peak)
        foreground.value = false; runCurrent(); assertEquals(0, active)
        job.cancelAndJoin()
    }
}
