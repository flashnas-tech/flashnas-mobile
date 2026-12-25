package com.hea.cli

import com.hea.cli.mobile.app.*
import com.hea.cli.common.logging.Logger
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.*

class LegalPolicyTest {
    private class Store : AppStore {
        var state = AppState(consent = ConsentState("v1", true))
        var failSave = false
        override suspend fun load() = Outcome.Success(state)
        override suspend fun save(state: AppState, expectedRevision: Long): Outcome<AppState> {
            if (failSave) return Outcome.Failure(ProtocolFailure.Unavailable)
            if (this.state.revision != expectedRevision) return Outcome.Failure(ProtocolFailure.Conflict)
            this.state = state.copy(revision = expectedRevision + 1)
            return Outcome.Success(this.state)
        }
    }
    private fun publication(version: String) = LegalPublication("example", "mobile-client", version,
        mapOf("en" to LegalTexts("privacy $version", "terms $version")))
    private class Documents(var remote: String?) : LegalDocumentsPlatform {
        var cache: String? = null
        var calls = 0
        var hang = false
        var cancelCacheOnce = false
        override suspend fun fetch(url: String): String { calls++; if (hang) delay(10_000); return remote ?: error("offline") }
        override suspend fun readCache() = cache
        override suspend fun writeCache(value: String) {
            cache = value
            if (cancelCacheOnce) { cancelCacheOnce = false; throw CancellationException("cancelled check") }
        }
    }
    private fun json(value: LegalPublication) = Json.encodeToString(LegalPublication.serializer(), value)
    private fun json(version: String) = json(publication(version))
    private fun policy(store: Store, docs: Documents, gate: LegalNetworkPolicy = LegalNetworkPolicy(),
                       bundle: LegalPublication = publication("v1")) =
        LegalPolicy(store, docs, bundle, "https://example.test/legal/current.json", 100,
            gate, Logger("legal.test") {})

    private val originalLanguages = listOf("zh", "zh-Hant", "en", "de", "fr", "es", "pt-BR", "it", "ru", "ja", "ko")
    private val addedLanguages = listOf("nl", "pl", "sv", "tr", "uk")
    private val allLanguages = originalLanguages + addedLanguages
    private fun localized(version: String, languages: List<String>) = publication(version).copy(
        documents = languages.associateWith { LegalTexts("$it privacy $version", "$it terms $version") })
    private val previous = localized("20261214-1", originalLanguages)
    private val current = localized("20261219-1", allLanguages)

    private fun assertReadings(policy: LegalPolicy, expected: LegalPublication) {
        assertEquals(expected.version, policy.version)
        for (language in allLanguages) {
            val selected = if (language in expected.documents) language else "en"
            val texts = expected.documents.getValue(selected)
            assertEquals(LegalReading(selected, texts.privacy), policy.publication.reading(language, LegalDocument.PRIVACY_POLICY))
            assertEquals(LegalReading(selected, texts.terms), policy.publication.reading(language, LegalDocument.TERMS_OF_SERVICE))
        }
    }

    @Test fun offlineFirstUseReadsAllBundledLanguagesWithoutGrantingConsent() = runTest {
        val store = Store().apply { state = AppState() }
        val gate = LegalNetworkPolicy()
        val policy = policy(store, Documents(null), gate, current).start()
        assertReadings(policy, current)
        assertFalse(gate.allowed)
        assertEquals(ConsentState(), store.state.consent)
        assertIs<Outcome.Success<AppState>>(policy.accept())
        assertEquals(ConsentState(current.version, true), store.state.consent)
        assertTrue(gate.allowed)
    }

    @Test fun oldBundleReadsNewLanguagesOnlineAndFromAcceptedCache() = runTest {
        val oldDecision = ConsentState(previous.version, true)
        val store = Store().apply { state = AppState(consent = oldDecision) }
        val docs = Documents(json(current))
        val online = policy(store, docs, bundle = previous).start()
        assertReadings(online, current)
        assertTrue(online.updatedConsentRequired)
        assertEquals(oldDecision, store.state.consent)
        assertIs<Outcome.Success<AppState>>(online.accept())
        docs.remote = null
        val offline = policy(store, docs, bundle = previous).start()
        assertReadings(offline, current)
        assertFalse(offline.updatedConsentRequired)
        assertTrue(offline.isAccepted(store.state.consent))
    }

    @Test fun oldOnlineOrCachedVersionDoesNotBorrowTranslationsFromNewBundle() = runTest {
        val store = Store().apply { state = AppState() }
        val docs = Documents(json(previous))
        assertReadings(policy(store, docs, bundle = current).start(), previous)
        docs.remote = null
        val cached = policy(store, docs, bundle = current).start()
        assertReadings(cached, previous)
        assertFalse(cached.isAccepted(store.state.consent))
        assertIs<Outcome.Success<AppState>>(cached.accept())
        val restart = policy(store, docs, bundle = current).start()
        assertReadings(restart, previous)
        assertTrue(restart.isAccepted(store.state.consent))
        store.state = AppState(consent = ConsentState(current.version, true))
        assertReadings(policy(store, docs, bundle = current).start(), current)
    }

    @Test fun invalidCacheIsDiscardedAsAWholeEvenWithoutConsent() = runTest {
        val store = Store().apply { state = AppState() }
        val incomplete = previous.copy(documents = previous.documents + ("de" to LegalTexts("old privacy", "")))
        for (raw in listOf("{bad", json(previous.copy(audience = "server-desktop")), json(incomplete))) {
            val docs = Documents(null).apply { cache = raw }
            assertReadings(policy(store, docs, bundle = current).start(), current)
            assertEquals(ConsentState(), store.state.consent)
        }
    }

    @Test fun fallbackUsesTheSelectedPublicationForBothDocuments() = runTest {
        val store = Store()
        val old = publication("v1").let { it.copy(documents = it.documents + ("nl" to LegalTexts("beleid", "voorwaarden"))) }
        val docs = Documents(json("v2"))
        docs.cache = Json.encodeToString(LegalPublication.serializer(), old)
        val policy = policy(store, docs).start()
        assertEquals(LegalReading("nl", "beleid"), old.reading("nl", LegalDocument.PRIVACY_POLICY))
        assertEquals(LegalReading("en", "privacy v2"), policy.publication.reading("nl", LegalDocument.PRIVACY_POLICY))
        assertEquals(LegalReading("en", "terms v2"), policy.publication.reading("nl", LegalDocument.TERMS_OF_SERVICE))
        assertEquals(ConsentState("v1", true), store.state.consent)
        assertTrue(policy.updatedConsentRequired)
    }

    @Test fun changedVersionBlocksButDoesNotEraseOldDecision() = runTest {
        val store = Store(); val docs = Documents(json("v2")); val gate = LegalNetworkPolicy()
        val policy = policy(store, docs, gate).start()
        assertTrue(policy.updatedConsentRequired)
        assertFalse(gate.allowed); assertFalse(policy.isAccepted(store.state.consent))
        assertEquals(ConsentState("v1", true), store.state.consent)
        assertIs<Outcome.Success<AppState>>(policy.accept())
        assertEquals(ConsentState("v2", true), store.state.consent); assertTrue(gate.allowed)
    }
    @Test fun offlineRestartHonorsStoredConsentEvenWithNewerCachedText() = runTest {
        val store = Store(); val docs = Documents(json("v2"))
        policy(store, docs).start() // user dismisses without accepting
        docs.remote = null
        val gate = LegalNetworkPolicy(); val restart = policy(store, docs, gate).start()
        assertTrue(gate.allowed); assertTrue(restart.isAccepted(store.state.consent))
        assertEquals(ConsentState("v1", true), store.state.consent)
    }
    @Test fun startupIsSingleFlightAndSameVersionDoesNotPrompt() = runTest {
        val store = Store(); val docs = Documents(json("v1")); val policy = policy(store, docs)
        coroutineScope { listOf(async { policy.start() }, async { policy.start() }).awaitAll() }
        assertEquals(1, docs.calls); assertTrue(policy.isAccepted(store.state.consent))
    }
    @Test fun cancelledOnlineCheckCannotMakeNextOfflineAttemptRequireNewConsent() = runTest {
        val store = Store(); val docs = Documents(json("v2")).apply { cancelCacheOnce = true }
        val gate = LegalNetworkPolicy(); val policy = policy(store, docs, gate)
        assertFailsWith<CancellationException> { policy.start() }
        assertFalse(gate.allowed)
        docs.remote = null
        policy.start()
        assertFalse(policy.online); assertTrue(gate.allowed)
        assertEquals(ConsentState("v1", true), store.state.consent)
    }
    @Test fun timeoutAndBadPayloadPreserveAcceptedDecision() = runTest {
        for (docs in listOf(Documents(null).apply { hang = true }, Documents("{bad"), Documents(json("v2").replace("mobile-client", "server-desktop")))) {
            val store = Store(); val policy = policy(store, docs).start()
            assertTrue(policy.isAccepted(store.state.consent)); assertEquals(ConsentState("v1", true), store.state.consent)
        }
    }
    @Test fun failedSaveDoesNotGrantNewConsentAndRevokeBlocksImmediately() = runTest {
        val store = Store(); val gate = LegalNetworkPolicy(); val policy = policy(store, Documents(json("v2")), gate).start()
        store.failSave = true
        assertIs<Outcome.Failure>(policy.accept()); assertFalse(gate.allowed)
        assertIs<Outcome.Failure>(policy.revoke()); assertFalse(policy.isAccepted(store.state.consent))
    }
    @Test fun firstOfflineUseRequiresExplicitAcceptanceOfAvailableText() = runTest {
        val store = Store().apply { state = AppState() }; val policy = policy(store, Documents(null)).start()
        assertFalse(policy.isAccepted(store.state.consent))
        assertIs<Outcome.Success<AppState>>(policy.accept())
        assertTrue(policy.isAccepted(store.state.consent))
        assertEquals("privacy v1", policy.publication.text("unknown", LegalDocument.PRIVACY_POLICY))
    }
    @Test fun oldBundledAcceptanceRetainsOnlyVersionAndDecision() {
        val old = legacyConsent(mapOf(LegalDocument.PRIVACY_POLICY to "bundled://example/v1/privacy",
            LegalDocument.TERMS_OF_SERVICE to "bundled://example/v1/terms"))
        assertEquals(ConsentState("v1", true), old)
        assertFalse(legacyConsent(mapOf(LegalDocument.PRIVACY_POLICY to "bundled://example/v1/privacy")).accepted)
    }
}
