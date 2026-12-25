package com.hea.cli.mobile.app

import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure

/** App-wide consent requirements are injected by the brand shell on both platforms. */
class LegalOnboarding(private val store: AppStore, val requirements: List<LegalRequirement>) {
    init {
        require(requirements.map { it.document }.toSet() == LegalDocument.entries.toSet())
        require(requirements.size == LegalDocument.entries.size && requirements.all { it.required } && requirements.map { it.version }.distinct().size == 1)
    }

    suspend fun accept(atEpochMillis: Long): Outcome<AppState> = update { state ->
        state.copy(onboardingCompleted = true, consent = ConsentState(requirements.first().version, true))
    }

    /** Dismissing the explanation is independent of accepting either document. */
    suspend fun dismiss(): Outcome<AppState> = update { it.copy(onboardingCompleted = true) }

    suspend fun revoke(): Outcome<AppState> = update { it.copy(consent = it.consent.copy(accepted = false)) }

    private suspend fun update(transform: (AppState) -> AppState): Outcome<AppState> {
        repeat(8) {
            when (val loaded = store.load()) {
                is Outcome.Failure -> return loaded
                is Outcome.Success -> when (val saved = store.save(transform(loaded.value), loaded.value.revision)) {
                    is Outcome.Success -> return saved
                    is Outcome.Failure -> if (saved.reason != ProtocolFailure.Conflict) return saved
                }
            }
        }
        return Outcome.Failure(ProtocolFailure.Conflict)
    }
}
