package com.hea.cli.mobile.app

import com.hea.cli.protocol.common.Outcome

enum class LegalDocument { PRIVACY_POLICY, TERMS_OF_SERVICE }

data class LegalRequirement(
    val document: LegalDocument,
    val version: String,
    val required: Boolean = true,
) {
    init { require(version.isNotBlank()) }
}

/** The only persisted legal decision: a document-set version and explicit acceptance. */
data class ConsentState(val version: String = "", val accepted: Boolean = false) {
    init { require(!accepted || version.isNotBlank()) }
    fun isAccepted(requirement: LegalRequirement): Boolean = accepted && version == requirement.version
    fun evaluate(requirements: List<LegalRequirement>) = ConsentEvaluation(requirements.filterNot(::isAccepted))
}

/** Read old installations without discarding their explicit acceptance; never write this shape. */
fun legacyConsent(records: Map<LegalDocument, String>): ConsentState {
    if (records.keys != LegalDocument.entries.toSet()) return ConsentState()
    val privacy = records.getValue(LegalDocument.PRIVACY_POLICY)
    val terms = records.getValue(LegalDocument.TERMS_OF_SERVICE)
    return when {
        privacy.startsWith("bundled://") && privacy.substringBeforeLast('/') == terms.substringBeforeLast('/') ->
            ConsentState(privacy.substringBeforeLast('/').substringAfterLast('/'), true)
        privacy.startsWith("online:") && terms.startsWith("online:") ->
            ConsentState("${privacy}|${terms.removePrefix("online:")}", true)
        privacy == terms -> ConsentState(privacy, true)
        else -> ConsentState()
    }
}

data class ConsentEvaluation(
    val missing: List<LegalRequirement>,
) {
    /** Optional documents may be missing without blocking application use. */
    val accepted: Boolean get() = missing.none { it.required }
}

data class UpdateCheckState(
    val lastCheckedAtEpochMillis: Long? = null,
    val availableVersion: String? = null,
    val availableBuild: Int? = null,
    val ignoredVersion: String? = null,
    val ignoredUntilEpochMillis: Long? = null,
    val updatePlan: String? = null,
    val nextCheckAtEpochMillis: Long? = null,
    val lastFailureAtEpochMillis: Long? = null,
    /** Stable diagnostic code; user-facing text is resolved by i18n. */
    val failureCode: String? = null,
) {
    init {
        require(lastCheckedAtEpochMillis == null || lastCheckedAtEpochMillis >= 0)
        require(availableBuild == null || availableBuild >= 0)
        require(ignoredVersion == null || ignoredVersion.isNotBlank())
        require(ignoredUntilEpochMillis == null || ignoredUntilEpochMillis >= 0)
        require(updatePlan == null || updatePlan.isNotBlank())
        require(nextCheckAtEpochMillis == null || nextCheckAtEpochMillis >= 0)
        require(lastFailureAtEpochMillis == null || lastFailureAtEpochMillis >= 0)
        require(failureCode == null || failureCode.isNotBlank())
    }
}

/** Application-wide state. It is intentionally independent of AccountScope/server data. */
enum class Appearance { SYSTEM, LIGHT, DARK }

data class AppState(
    val revision: Long = 0,
    val schemaVersion: Int = 1,
    val localeTag: String? = null,
    val onboardingCompleted: Boolean = false,
    val consent: ConsentState = ConsentState(),
    val update: UpdateCheckState = UpdateCheckState(),
    val appearance: Appearance = Appearance.SYSTEM,
    /** Unified App-host and mini-app test selection; persisted key retained. */
    val miniTestUpdates: Boolean = false,
    val mainSource: String = "auto",
    val testSource: String = "auto",
    val sourceGeneration: Long = 0,
) {
    val updateSource: String get() = com.hea.cli.mobile.client.UpdateOrigins.selected(
        miniTestUpdates, if (miniTestUpdates) testSource else mainSource)

    fun selectingSource(source: String): AppState {
        require(source == "auto" || source in com.hea.cli.mobile.client.UpdateOrigins.available(miniTestUpdates))
        return if (miniTestUpdates) copy(testSource = source, sourceGeneration = sourceGeneration + 1)
            else copy(mainSource = source, sourceGeneration = sourceGeneration + 1)
    }

    init {
        require(revision >= 0)
        require(schemaVersion > 0)
        require(localeTag == null || localeTag.isNotBlank())
    }
}

interface AppStore {
    suspend fun load(): Outcome<AppState>
    /** App-global compare-and-set prevents parallel state writes from being lost. */
    suspend fun save(state: AppState, expectedRevision: Long): Outcome<AppState>
}

interface ConsentGate {
    suspend fun evaluate(requirements: List<LegalRequirement>): Outcome<ConsentEvaluation>
    suspend fun accept(version: String): Outcome<Unit>
    suspend fun revoke(): Outcome<Unit>
}
