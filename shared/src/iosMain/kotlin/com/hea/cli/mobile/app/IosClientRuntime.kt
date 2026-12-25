package com.hea.cli.mobile.app

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import com.hea.cli.common.logging.LogSink
import com.hea.cli.common.logging.Logger
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Native storage/logging are injected; SwiftUI owns neither persistence nor business state. */
interface IosPlatformServices : LogSink {
    fun readPreferences(): IosPreferences
    fun writePreferences(value: IosPreferences): Boolean
    fun storage(): IosStorageInfo
    fun legalDocuments(): IosLegalDocuments? = null
}

data class IosPreferences(val localeTag: String?, val onboardingCompleted: Boolean, val revision: Long, val consent: ConsentState = ConsentState())
data class IosStorageInfo(val durable: String, val cache: String, val temporary: String, val logs: String)
data class IosRuntimeState(
    val revision: Long,
    val localeTag: String?,
    val onboardingCompleted: Boolean,
    val phase: String,
    val errorCode: String?,
    val consentAccepted: Boolean,
    val legalReady: Boolean,
)

/**
 * First iOS composition root. No permissions, discovery or media reads on construction.
 * The temporary cancellation probe deliberately has no persistent task semantics.
 */
class IosClientRuntime(private val platform: IosPlatformServices) {
    private val logger = Logger("mobile.ios", platform)
    private val mutex = Mutex()
    private var appState = AppState()
    private var initialized = false
    private var probeRunning = false
    private var legal: LegalOnboarding? = null
    private var policy: LegalPolicy? = null
    private val store = object : AppStore {
        override suspend fun load(): Outcome<AppState> = withContext(Dispatchers.Main) {
            initialize()
            mutex.withLock { Outcome.Success(appState) }
        }
        override suspend fun save(state: AppState, expectedRevision: Long): Outcome<AppState> = withContext(Dispatchers.Main) {
            mutex.withLock {
                if (appState.revision != expectedRevision) return@withLock Outcome.Failure(ProtocolFailure.Conflict)
                val next = state.copy(revision = expectedRevision + 1)
                if (!platform.writePreferences(IosPreferences(next.localeTag, next.onboardingCompleted, next.revision, next.consent))) {
                    return@withLock Outcome.Failure(ProtocolFailure.Unavailable)
                }
                appState = next
                publish("ready")
                Outcome.Success(next)
            }
        }
    }

    private val mutableState = MutableStateFlow(snapshot("idle"))
    val state: Flow<IosRuntimeState> = mutableState.asStateFlow()
        .onStart { logger.debug("ios.state.subscribed") }
        .onCompletion { logger.debug("ios.state.unsubscribed") }

    fun currentState(): IosRuntimeState = mutableState.value
    fun storage(): IosStorageInfo = platform.storage()

    suspend fun initialize(): IosRuntimeState = withContext(Dispatchers.Main) {
        mutex.withLock {
            if (!initialized) {
                val preferences = platform.readPreferences()
                appState = AppState(
                    revision = preferences.revision.coerceAtLeast(0),
                    localeTag = preferences.localeTag?.takeIf { it.isNotBlank() },
                    onboardingCompleted = preferences.onboardingCompleted,
                    consent = preferences.consent,
                )
                initialized = true
                publish("ready")
                logger.info("ios.runtime.ready")
            }
            mutableState.value
        }
    }

    // A failed local preference write must not change authorization or consent state.
    suspend fun selectLanguage(tag: String?): IosRuntimeState? = withContext(Dispatchers.Main) {
        when (store.selectAppLanguage(tag)) {
            is Outcome.Success -> currentState()
            is Outcome.Failure -> null
        }
    }

    /** Persists the test-host subset while retaining the common AppState revision model. */
    suspend fun setOnboardingCompleted(completed: Boolean): IosRuntimeState = withContext(Dispatchers.Main) {
        initialize()
        mutex.withLock {
            val next = appState.copy(revision = appState.revision + 1, onboardingCompleted = completed)
            if (platform.writePreferences(IosPreferences(next.localeTag, next.onboardingCompleted, next.revision, next.consent))) {
                appState = next
                publish("ready")
                logger.info("ios.preferences.saved")
            } else {
                publish("failed", "storage_write_failed")
            }
            mutableState.value
        }
    }

    /** Same brand-supplied online or bundled document identity as Android. */
    suspend fun configureLegal(privacyUrl: String, termsUrl: String): IosRuntimeState = withContext(Dispatchers.Main) {
        initialize()
        legal = LegalOnboarding(store, OnlineLegalLinks(privacyUrl, termsUrl).requirements)
        platform.legalDocuments()?.network?.update(appState.consent.evaluate(legal!!.requirements).accepted)
        publish("ready")
        mutableState.value
    }

    suspend fun configureCloudLegal(productId: String, version: String, manifestUrl: String, timeoutMs: Long, rawDocuments: String): IosRuntimeState = withContext(Dispatchers.Main) {
        initialize()
        if (policy == null) {
            val adapter = requireNotNull(platform.legalDocuments())
            val texts = kotlinx.serialization.json.Json.decodeFromString(MapSerializer(String.serializer(), LegalTexts.serializer()), rawDocuments)
            policy = LegalPolicy(store, adapter, LegalPublication(productId, "mobile-client", version, texts),
                manifestUrl, timeoutMs, adapter.network, Logger("mobile.legal", platform))
        }
        val current = policy!!.start()
        legal = LegalOnboarding(store, current.requirements)
        publish("ready")
        mutableState.value
    }
    fun legalUpdated(): Boolean = policy?.updatedConsentRequired == true
    fun legalVersion(): String = policy?.version ?: legal?.requirements?.firstOrNull()?.version.orEmpty()
    fun legalReading(language: String, document: String): LegalReading? = policy?.publication?.reading(language,
        if (document == "privacy") LegalDocument.PRIVACY_POLICY else LegalDocument.TERMS_OF_SERVICE)
    fun legalText(language: String, document: String): String? = legalReading(language, document)?.text

    suspend fun acceptConsent(atEpochMillis: Long): IosRuntimeState = withContext(Dispatchers.Main) {
        val onboarding = legal ?: return@withContext legalFailure("legal_documents_unavailable")
        saveLegal(policy?.accept() ?: onboarding.accept(atEpochMillis))
    }
    suspend fun dismissConsent(): IosRuntimeState = withContext(Dispatchers.Main) {
        val onboarding = legal ?: return@withContext legalFailure("legal_documents_unavailable")
        saveLegal(onboarding.dismiss())
    }
    suspend fun revokeConsent(): IosRuntimeState = withContext(Dispatchers.Main) {
        val onboarding = legal ?: return@withContext legalFailure("legal_documents_unavailable")
        platform.legalDocuments()?.network?.update(false)
        saveLegal(policy?.revoke() ?: onboarding.revoke())
    }
    private fun saveLegal(result: Outcome<AppState>): IosRuntimeState {
        if (result is Outcome.Failure) return legalFailure("consent_save_failed")
        platform.legalDocuments()?.network?.update(policy?.isAccepted(appState.consent) ?: (legal?.let { appState.consent.evaluate(it.requirements).accepted } ?: false))
        publish("ready")
        logger.info("ios.consent.saved")
        return mutableState.value
    }
    private fun legalFailure(code: String): IosRuntimeState {
        publish("failed", code)
        return mutableState.value
    }

    /** A cancellable bridge check, explicitly not an upload/download simulation. */
    suspend fun cancellationProbe(): IosRuntimeState = withContext(Dispatchers.Main) {
        initialize()
        if (probeRunning) return@withContext mutableState.value
        probeRunning = true
        publish("waiting")
        logger.info("ios.probe.started")
        try {
            delay(10_000)
            publish("completed")
            logger.info("ios.probe.completed")
            mutableState.value
        } catch (cancelled: CancellationException) {
            publish("cancelled")
            logger.info("ios.probe.cancelled")
            throw cancelled
        } finally {
            probeRunning = false
        }
    }

    private fun snapshot(phase: String, errorCode: String? = null) = IosRuntimeState(
        appState.revision, appState.localeTag, appState.onboardingCompleted, phase, errorCode,
        policy?.isAccepted(appState.consent) ?: (legal?.let { appState.consent.evaluate(it.requirements).accepted } ?: false), legal != null,
    )

    private fun publish(phase: String, errorCode: String? = null) {
        mutableState.value = snapshot(phase, errorCode)
    }
}
