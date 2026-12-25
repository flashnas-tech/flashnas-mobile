package com.hea.cli

import com.hea.cli.common.routing.*
import kotlin.test.*
import kotlin.time.Instant

class RemoteAccessFailureTest {
    @Test fun gatewayFailuresNeverClaimNasAuthenticationOrGuessQuota() {
        for (status in listOf(401, 403, 404))
            assertEquals(RemoteFailureKind.HTTP_REJECTED, remoteHttpFailure(status, nowEpochMillis = 0)?.kind)
        assertEquals(RemoteFailureKind.RATE_LIMITED, remoteHttpFailure(429, nowEpochMillis = 0)?.kind)
        assertEquals(RemoteFailureKind.REQUEST_TOO_LARGE, remoteHttpFailure(413, nowEpochMillis = 0)?.kind)
        assertNull(remoteHttpFailure(200, nowEpochMillis = 0))
        assertEquals(RemoteFailureKind.ACCESS_BLOCKED, remoteHttpFailure(200, nowEpochMillis = 0, expectedJsonButReceivedHtml = true)?.kind)
    }

    @Test fun confirmedProviderEvidenceWinsOverAmbiguousStatus() {
        assertEquals(RemoteFailureKind.QUOTA_EXHAUSTED,
            remoteHttpFailure(429, nowEpochMillis = 0, signal = RemoteProviderSignal.QUOTA_EXHAUSTED)?.kind)
        assertEquals(RemoteFailureKind.CONFIGURATION_INVALID,
            remoteHttpFailure(401, nowEpochMillis = 0, signal = RemoteProviderSignal.CONFIGURATION_INVALID)?.kind)
        assertEquals(RemoteFailureKind.TEMPORARY, remoteHttpFailure(524, nowEpochMillis = 0)?.kind)
    }

    @Test fun retryAfterSecondsAndDatesDoNotOverflowOrRetryEarly() {
        val now = Instant.parse("2026-11-28T10:00:00Z").toEpochMilliseconds()
        assertEquals(120_000, retryAfterMillis(" 120 ", now))
        assertEquals(120_000, retryAfterMillis("Sat, 28 Nov 2026 10:02:00 GMT", now))
        assertEquals(0, retryAfterMillis("Sat, 28 Nov 2026 09:00:00 GMT", now))
        assertEquals(Long.MAX_VALUE, retryAfterMillis("9999999999999999999999999999", now))
        assertEquals(Long.MAX_VALUE, retryAfterMillis(Long.MAX_VALUE.toString(), now))
        for (invalid in listOf("", "-1", "+1", "1.5", "tomorrow", "Sat, 99 Nov 2026 10:00:00 GMT", "9".repeat(129)))
            assertNull(retryAfterMillis(invalid, now), invalid)
    }

    @Test fun exhaustedQuotaAndConfigurationNeverRetryWithoutAnAlternative() {
        for (kind in listOf(RemoteFailureKind.QUOTA_EXHAUSTED, RemoteFailureKind.CONFIGURATION_INVALID, RemoteFailureKind.ACCESS_BLOCKED)) {
            assertEquals(RemoteRecovery.Stop, plan(kind))
            assertEquals(RemoteRecovery.TryVerifiedAlternative, plan(kind, alternative = true))
            assertEquals(RemoteRecovery.Stop, plan(kind, alternative = true, retries = 0))
        }
    }

    @Test fun ambiguousWritesReconcileEvenWhenTheGatewayResponds() {
        for (kind in RemoteFailureKind.entries) {
            assertEquals(RemoteRecovery.ReconcileBeforeRetry, remoteRecovery(RemoteAccessFailure(kind),
                ReplaySafety.NON_REPLAYABLE, true, 2, 1000, true), kind.name)
        }
        assertEquals(RemoteRecovery.RetryAfter(1000), remoteRecovery(RemoteAccessFailure(RemoteFailureKind.TEMPORARY),
            ReplaySafety.NON_REPLAYABLE, false, 2, 1000, false))
    }

    @Test fun retryAfterAndBudgetBoundRecoveryWithoutAutomaticOversizeReplay() {
        assertEquals(RemoteRecovery.RetryAfter(60_000), remoteRecovery(
            RemoteAccessFailure(RemoteFailureKind.RATE_LIMITED, 60_000), ReplaySafety.READ_ONLY, true, 2, 1000, true))
        assertEquals(RemoteRecovery.RetryAfter(60_000), remoteRecovery(
            RemoteAccessFailure(RemoteFailureKind.TEMPORARY, 60_000), ReplaySafety.READ_ONLY, true, 2, 1000, true))
        assertEquals(RemoteRecovery.Stop, plan(RemoteFailureKind.TEMPORARY, retries = 0))
        assertEquals(RemoteRecovery.Stop, plan(RemoteFailureKind.REQUEST_TOO_LARGE, alternative = true))
        assertEquals(RemoteRecovery.Stop, plan(RemoteFailureKind.HTTP_REJECTED, alternative = true))
    }

    private fun plan(kind: RemoteFailureKind, alternative: Boolean = false, retries: Int = 2) =
        remoteRecovery(RemoteAccessFailure(kind), ReplaySafety.READ_ONLY, true, retries, 1000, alternative)
}
