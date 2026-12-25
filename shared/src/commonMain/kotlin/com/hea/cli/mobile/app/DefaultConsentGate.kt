package com.hea.cli.mobile.app

import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure

class DefaultConsentGate(private val store: AppStore) : ConsentGate {
    override suspend fun evaluate(requirements: List<LegalRequirement>): Outcome<ConsentEvaluation> =
        when (val result = store.load()) {
            is Outcome.Failure -> result
            is Outcome.Success -> Outcome.Success(result.value.consent.evaluate(requirements))
        }

    override suspend fun accept(version: String): Outcome<Unit> = change { ConsentState(version, true) }
    override suspend fun revoke(): Outcome<Unit> = change { it.copy(accepted = false) }

    private suspend fun change(transform: (ConsentState) -> ConsentState): Outcome<Unit> {
        repeat(8) {
            when (val loaded = store.load()) {
                is Outcome.Failure -> return loaded
                is Outcome.Success -> {
                    val next = loaded.value.copy(consent = transform(loaded.value.consent))
                    when (val saved = store.save(next, loaded.value.revision)) {
                        is Outcome.Success -> return Outcome.Success(Unit)
                        is Outcome.Failure -> if (saved.reason != ProtocolFailure.Conflict) return saved
                    }
                }
            }
        }
        return Outcome.Failure(ProtocolFailure.Conflict)
    }
}
