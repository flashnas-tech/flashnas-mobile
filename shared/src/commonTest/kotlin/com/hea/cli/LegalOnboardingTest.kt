package com.hea.cli

import com.hea.cli.mobile.app.*
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class LegalOnboardingTest {
    private val requirements = LegalDocument.entries.map { LegalRequirement(it, "document-sha-1") }
    private class Store : AppStore {
        var state = AppState(localeTag = "de")
        var conflictOnce = false
        override suspend fun load(): Outcome<AppState> = Outcome.Success(state)
        override suspend fun save(state: AppState, expectedRevision: Long): Outcome<AppState> {
            if (conflictOnce) {
                conflictOnce = false
                this.state = this.state.copy(revision = this.state.revision + 1, localeTag = "en")
                return Outcome.Failure(ProtocolFailure.Conflict)
            }
            if (expectedRevision != this.state.revision) return Outcome.Failure(ProtocolFailure.Conflict)
            this.state = state.copy(revision = expectedRevision + 1)
            return Outcome.Success(this.state)
        }
    }
    @Test fun dismissIsNotConsent() = runTest {
        val store = Store()
        assertIs<Outcome.Success<AppState>>(LegalOnboarding(store, requirements).dismiss())
        assertTrue(store.state.onboardingCompleted)
        assertFalse(store.state.consent.evaluate(requirements).accepted)
        assertEquals("de", store.state.localeTag)
    }
    @Test fun acceptBothDocumentsWithoutOverwritingConcurrentSettings() = runTest {
        val store = Store().apply { conflictOnce = true }
        assertIs<Outcome.Success<AppState>>(LegalOnboarding(store, requirements).accept(100))
        assertTrue(store.state.consent.evaluate(requirements).accepted)
        assertEquals("en", store.state.localeTag)
        assertEquals(ConsentState("document-sha-1", true), store.state.consent)
        val changed = requirements.map { it.copy(version = "document-sha-2") }
        assertFalse(store.state.consent.evaluate(changed).accepted)
    }
    @Test fun onlineConsentIsAddressScopedAndDoesNotRequireBundledDocuments() = runTest {
        val links = OnlineLegalLinks("https://example.org/pub/privacy", "https://example.org/pub/terms")
        val store = Store()
        val onboarding = LegalOnboarding(store, links.requirements)
        assertEquals("https://example.org/pub/privacy", links.url(LegalDocument.PRIVACY_POLICY))
        assertFalse(store.state.consent.evaluate(links.requirements).accepted)
        assertIs<Outcome.Success<AppState>>(onboarding.accept(100))
        assertTrue(store.state.consent.evaluate(links.requirements).accepted)
        assertFalse(store.state.consent.evaluate(links.copy(privacyUrl = "https://example.org/privacy").requirements).accepted)
    }

    @Test fun bundledConsentIsProductAndVersionScoped() = runTest {
        val links = OnlineLegalLinks("bundled://flashnas/1/privacy", "bundled://flashnas/1/terms")
        val store = Store()
        LegalOnboarding(store, links.requirements).accept(100)
        assertTrue(store.state.consent.evaluate(links.requirements).accepted)
        val changed = OnlineLegalLinks("bundled://flashnas/2/privacy", "bundled://flashnas/2/terms")
        assertFalse(store.state.consent.evaluate(changed.requirements).accepted)
        assertFailsWith<IllegalArgumentException> { OnlineLegalLinks("bundled://flashnas/../privacy", "bundled://other/1/terms") }
    }

}
