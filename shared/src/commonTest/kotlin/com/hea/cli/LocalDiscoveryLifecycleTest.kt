package com.hea.cli

import com.hea.cli.common.routing.*
import com.hea.cli.mobile.client.monitorLocalDiscovery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class LocalDiscoveryLifecycleTest {
    private fun network(generation: String, lan: Boolean = true) = NetworkState(generation, NetworkTransport.WIFI, false, false, lan)

    @Test fun scansPeriodicallyEvenWithoutPhoneNetworkChangesAndStopsInBackground() = runTest {
        val foreground = MutableStateFlow(false)
        val networks = MutableStateFlow(network("a"))
        var scans = 0
        var active = 0
        val job = launch { monitorLocalDiscovery(foreground, networks) {
            scans++; active++
            try { awaitCancellation() } finally { active-- }
        } }
        runCurrent(); assertEquals(0, scans)
        foreground.value = true; runCurrent(); assertEquals(1, scans)
        advanceTimeBy(15_000); runCurrent(); assertEquals(0, active)
        advanceTimeBy(10_000); runCurrent(); assertEquals(2, scans)
        foreground.value = false; runCurrent(); assertEquals(0, active)
        advanceTimeBy(60_000); runCurrent(); assertEquals(2, scans)
        foreground.value = true; runCurrent(); assertEquals(3, scans)
        job.cancelAndJoin()
    }

    @Test fun replacementNetworkJoinsOldBrowserAndNoLanDoesNotScan() = runTest {
        val foreground = MutableStateFlow(true)
        val networks = MutableStateFlow(network("a"))
        val seen = mutableListOf<String>()
        var active = 0; var peak = 0
        val job = launch { monitorLocalDiscovery(foreground, networks) {
            seen += it.generation; active++; peak = maxOf(peak, active)
            try { awaitCancellation() } finally { active-- }
        } }
        runCurrent(); networks.value = network("b"); runCurrent()
        assertEquals(listOf("a", "b"), seen); assertEquals(1, peak)
        networks.value = network("c", false); runCurrent(); assertEquals(0, active)
        advanceTimeBy(60_000); runCurrent(); assertEquals(2, seen.size)
        job.cancelAndJoin()
    }
}
