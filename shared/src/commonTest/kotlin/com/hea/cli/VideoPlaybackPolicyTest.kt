package com.hea.cli

import com.hea.cli.mobile.media.VideoPlaybackPolicy
import com.hea.cli.mobile.media.awaitCompatibleVideo
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class VideoPlaybackPolicyTest {
    @Test fun preparationMayOutlastOneHttpRequest() = runTest {
        var heads = 0
        val result = awaitCompatibleVideo { if (++heads > 70) "ready" else null }
        assertEquals("ready", result)
        assertEquals(71, heads)
    }

    @Test fun fallbackDependsOnDecoderAndRemoteSourceAndRunsOnce() {
        val policy = VideoPlaybackPolicy()
        assertFalse(policy.fallback(false, true))
        assertFalse(policy.fallback(true, false))
        assertTrue(policy.fallback(true, true))
        assertFalse(policy.fallback(true, true))
        policy.select(true)
        assertTrue(policy.compatible)
        assertFalse(policy.fallback(true, true))
        policy.select(false)
        assertEquals(listOf(0.5f, 1f, 1.5f, 2f), policy.rates)
    }
}
