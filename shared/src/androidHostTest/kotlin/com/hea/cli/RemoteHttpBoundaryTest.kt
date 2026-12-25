package com.hea.cli

import com.hea.cli.common.routing.RemoteFailureKind
import com.hea.cli.mobile.network.HttpStatusException
import kotlin.test.*

class RemoteHttpBoundaryTest {
    @Test fun responseHeaderIsPreservedForCommonCooldownWithoutLeakingIntoException() {
        val error = HttpStatusException(429, "120")
        assertEquals(RemoteFailureKind.RATE_LIMITED, error.remoteAccessFailure?.kind)
        assertEquals(120_000, error.remoteAccessFailure?.retryAfterMillis)
        assertEquals("download_http_429", error.message)
        assertEquals(RemoteFailureKind.HTTP_REJECTED, HttpStatusException(403).remoteAccessFailure?.kind)
    }
}
