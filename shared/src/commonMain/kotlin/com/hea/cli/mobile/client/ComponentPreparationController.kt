package com.hea.cli.mobile.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ComponentPreparationPhase(val wire: String) {
    IDLE("idle"), PREPARING("preparing"), READY("ready"), FAILED("failed"), CANCELLED("cancelled"), UNCERTAIN("uncertain")
}
data class ComponentPreparationState(val phase: ComponentPreparationPhase = ComponentPreparationPhase.IDLE,
    val operationId: String? = null, val execution: NasUpdateStatus? = null, val canCancel: Boolean = false,
    val noMatchingComponent: Boolean = false, val otherOperation: Boolean = false)

/** One capability in one captured NAS/account session. No timers, secrets or automatic apply retries. */
class ComponentPreparationController(
    private val api: ServerUpdatesApi,
    private val componentId: String,
    private val installed: suspend () -> Boolean,
) {
    private val target = NasUpdateTarget.Component(componentId)
    private val lock = Mutex()
    private var before: NasUpdateStatus? = null
    private var submitted = false
    var state = ComponentPreparationState()
        private set

    suspend fun prepare(): ComponentPreparationState = lock.withLock {
        if(submitted && state.phase in setOf(ComponentPreparationPhase.PREPARING, ComponentPreparationPhase.UNCERTAIN)) {
            return@withLock observe()
        }
        // A new explicit attempt must not inherit the identity of a terminal attempt.
        submitted = false
        before = null
        state = ComponentPreparationState()
        try {
            if(installed()) return@withLock ready()
            // Capture the pre-trigger observation to distinguish lost replies from old terminal tasks.
            val previous = api.status()
            before = previous
            // Attach to this component or report the occupied slot without submitting.
            if (previous.phase in setOf(NasUpdatePhase.PREPARING, NasUpdatePhase.RESTARTING))
                return@withLock observe(previous)
            // A platform may support Tailcat without its selected release listing a package.
            // Only the read-only check carries this reason. Apply would return a generic conflict.
            if (componentId == "tailcat") {
                val preview = listing()
                if (preview.phase == ComponentPreparationPhase.FAILED) return@withLock preview
            }
        } catch(error:Exception) {
            state = ComponentPreparationState(ComponentPreparationPhase.FAILED)
            throw error
        }
        submitted = true
        state = ComponentPreparationState(ComponentPreparationPhase.UNCERTAIN)
        val accepted = try {
            api.applyComponent(componentId)
        } catch(error:CancellationException) { throw error }
        catch(error:ClientException) {
            if (error.code == "conflict" || (error.code == "rpc_failed" && error.detail == "1005")) {
                // An explicit refusal can race a different apply. Read once, never replay.
                submitted = false
                state = ComponentPreparationState(ComponentPreparationPhase.FAILED)
                val current = api.status()
                if (current.phase in setOf(NasUpdatePhase.PREPARING, NasUpdatePhase.RESTARTING))
                    return@withLock observe(current)
                return@withLock state
            }
            if(error.code in setOf("permission_denied", "invalid_params", "session_closed",
                    "identity_mismatch", "unauthenticated", "authentication_required", "password_change_required")) {
                submitted = false
                state = ComponentPreparationState(ComponentPreparationPhase.FAILED)
            }
            throw error
        }
        state = ComponentPreparationState(ComponentPreparationPhase.PREPARING, accepted.operationId)
        if(accepted.state == NasUpdateAcceptance.UP_TO_DATE) {
            state = if(installed()) ComponentPreparationState(ComponentPreparationPhase.READY)
                else ComponentPreparationState(ComponentPreparationPhase.FAILED)
            submitted = false
        }
        state
    }

    suspend fun refresh(): ComponentPreparationState = lock.withLock { observe() }

    suspend fun cancel(): NasCancelState = lock.withLock {
        val operation = state.operationId ?: fail("operation_pending")
        if(!state.canCancel) fail("operation_pending")
        // No inference of terminal cancellation and no substitution of a newer operation ID.
        val result = api.cancel(operation)
        state = state.copy(canCancel=false)
        result
    }

    private fun ready(): ComponentPreparationState {
        submitted = false
        state = ComponentPreparationState(ComponentPreparationPhase.READY)
        return state
    }

    private suspend fun listing(): ComponentPreparationState {
        val check = api.checkComponent(componentId)
        state = when (check.reason) {
            "ready" -> if (check.items.any { it.componentId == componentId }) ComponentPreparationState()
                else ComponentPreparationState(ComponentPreparationPhase.FAILED)
            "noMatchingComponent" -> ComponentPreparationState(ComponentPreparationPhase.FAILED,
                noMatchingComponent = true)
            else -> ComponentPreparationState(ComponentPreparationPhase.FAILED)
        }
        return state
    }

    private suspend fun observe(snapshot: NasUpdateStatus? = null): ComponentPreparationState {
        val current = snapshot ?: api.status()
        val active = current.phase in setOf(NasUpdatePhase.PREPARING, NasUpdatePhase.RESTARTING)
        val known = state.operationId?.takeIf { submitted || !active }
        val owns = current.target == target && current.operationId != null && if(known != null) {
            current.operationId == known
        } else {
            // A reopened page can attach only to a live matching task; a submitted page
            // may also claim a new terminal task after a lost acceptance response.
            active || (submitted && current.operationId != before?.operationId)
        }
        if(!owns) {
            if(installed()) return ready()
            if(!submitted && !active && state.noMatchingComponent) return listing()
            // Only a never-submitted or resolved request may report another operation.
            // Keep the old phase for existing pages, omit foreign progress and identity.
            state = when {
                !submitted && active -> ComponentPreparationState(
                    if (componentId == "tailcat") ComponentPreparationPhase.FAILED else ComponentPreparationPhase.UNCERTAIN,
                    otherOperation = true)
                !submitted && !active -> ComponentPreparationState()
                else -> state.copy(phase=ComponentPreparationPhase.UNCERTAIN, execution=null, canCancel=false)
            }
            return state
        }
        val phase = when(current.phase) {
            NasUpdatePhase.PREPARING, NasUpdatePhase.RESTARTING -> ComponentPreparationPhase.PREPARING
            NasUpdatePhase.COMPLETED -> if(installed()) ComponentPreparationPhase.READY else ComponentPreparationPhase.FAILED
            NasUpdatePhase.CANCELLED -> ComponentPreparationPhase.CANCELLED
            NasUpdatePhase.FAILED -> ComponentPreparationPhase.FAILED
            NasUpdatePhase.IDLE -> ComponentPreparationPhase.UNCERTAIN
        }
        submitted = phase == ComponentPreparationPhase.PREPARING || phase == ComponentPreparationPhase.UNCERTAIN
        state = ComponentPreparationState(phase,current.operationId,current,current.canCancel)
        return state
    }
}
