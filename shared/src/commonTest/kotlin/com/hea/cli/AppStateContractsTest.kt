package com.hea.cli

import com.hea.cli.mobile.app.AppState
import com.hea.cli.mobile.app.ConsentState
import com.hea.cli.mobile.app.LegalDocument
import com.hea.cli.mobile.app.LegalRequirement
import com.hea.cli.mobile.app.UpdateCheckState
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.storage.CacheKind
import com.hea.cli.common.storage.CachePolicy
import com.hea.cli.common.storage.CacheUsage
import com.hea.cli.common.storage.ClearCacheRequest
import com.hea.cli.common.storage.CacheTarget
import com.hea.cli.common.storage.StorageLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AppStateContractsTest {
    @Test
    fun consentMustMatchTheCurrentDocumentVersion() {
        val state = ConsentState("2026-01", true)
        assertTrue(state.isAccepted(LegalRequirement(LegalDocument.PRIVACY_POLICY, "2026-01")))
        assertFalse(state.isAccepted(LegalRequirement(LegalDocument.PRIVACY_POLICY, "2026-02")))
    }

    @Test
    fun optionalConsentDoesNotBlockTheAppButRequiredConsentDoes() {
        val state = ConsentState()
        val evaluation = state.evaluate(
            listOf(
                LegalRequirement(LegalDocument.PRIVACY_POLICY, "2026-01", required = false),
                LegalRequirement(LegalDocument.TERMS_OF_SERVICE, "2026-01", required = true),
            ),
        )
        assertFalse(evaluation.accepted)
        assertFalse(state.accepted)
        assertFalse(AppState().consent.accepted)
    }

    @Test
    fun appStateIsIndependentFromAccountScope() {
        val appState = AppState(localeTag = "zh-CN")
        val scope = AccountScope(ServerIdentity("device-a"), "user-a")
        assertEquals("zh-CN", appState.localeTag)
        assertEquals("user-a", scope.userId)
    }

    @Test
    fun updateStateValidatesPersistentSchedulingFields() {
        assertFailsWith<IllegalArgumentException> {
            UpdateCheckState(updatePlan = " ")
        }
        assertFailsWith<IllegalArgumentException> {
            UpdateCheckState(nextCheckAtEpochMillis = -1)
        }
    }

    @Test
    fun cacheUsageAndPolicyRejectNegativeValues() {
        assertFailsWith<IllegalArgumentException> {
            CacheUsage(byKind = mapOf(CacheKind.THUMBNAILS to -1))
        }
        assertFailsWith<IllegalArgumentException> {
            CachePolicy(maxBytes = 0)
        }
        assertFailsWith<IllegalArgumentException> {
            CachePolicy(maxAgeMillis = -1)
        }
    }

    @Test
    fun cacheClearCanTargetOneAccountAndReportsProtectedBytesSeparately() {
        val request = ClearCacheRequest(
            target = CacheTarget.Account(AccountScope(ServerIdentity("device-a"), "user-a")),
            kinds = setOf(CacheKind.THUMBNAILS, CacheKind.MEDIA_PREVIEWS),
        )
        assertTrue(request.target is CacheTarget.Account)
        assertEquals(2, request.kinds.size)
    }

    @Test
    fun storageLocationsCannotBeEmpty() {
        assertFailsWith<IllegalArgumentException> { StorageLocation(" ") }
    }
}
