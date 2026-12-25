package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal data class PreparationCapability(val componentId:String,val installed:Boolean,val canPrepare:Boolean=true)
internal enum class PreparationAction { PREPARE, OBSERVE, CANCEL }

/** Web content never chooses an installation target; each owning capability resolves it. */
internal class ComponentPreparationHost(private val api:ServerUpdatesApi,
    private val beforePrepare:suspend ()->Unit = {},
    private val capability:suspend ()->PreparationCapability) {
    private val lock=Mutex()
    private var component:String?=null
    private var controller:ComponentPreparationController?=null
    suspend fun invoke(action:PreparationAction,params:JsonObject):JsonObject=lock.withLock {
        require(params.keys==setOf("method")){"invalid_request"}
        try {
            if(action==PreparationAction.PREPARE) beforePrepare()
            val current=capability()
            check(component==null||component==current.componentId){"session_closed"}
            if(action!=PreparationAction.OBSERVE) check(current.canPrepare ||
                action==PreparationAction.PREPARE&&current.installed){"permission_denied"}
            if(controller==null){
                component=current.componentId
                controller=ComponentPreparationController(api,current.componentId){
                    val fresh=capability();check(fresh.componentId==component){"session_closed"};fresh.installed
                }
            }
            val preparation=requireNotNull(controller)
            val cancel=if(action==PreparationAction.CANCEL)preparation.cancel()else null
            val state=when(action){
                PreparationAction.PREPARE->preparation.prepare()
                PreparationAction.OBSERVE->preparation.refresh()
                PreparationAction.CANCEL->preparation.state
            }
            val result = fields("phase" to state.phase.wire,"canCancel" to (state.canCancel&&current.canPrepare),
                "cancelState" to cancel?.wire,"progress" to state.execution?.component?.let {
                    fields("index" to it.componentIndex,"count" to it.componentCount,"stage" to it.stage.wire,
                        "completedBytes" to it.completedBytes,"totalBytes" to it.totalBytes)
                })
            when {
                state.otherOperation -> JsonObject(result + ("reason" to JsonPrimitive("otherOperation")))
                state.noMatchingComponent -> JsonObject(result + ("reason" to JsonPrimitive("noMatchingComponent")))
                else -> result
            }
        } catch(error:Exception) {
            val code=(error as? ClientException)?.code ?: error.message
            if(action!=PreparationAction.PREPARE || error is CancellationException ||
                error is IllegalArgumentException || code in setOf("session_closed", "authentication_required",
                    "unauthenticated", "password_change_required", "permission_denied", "identity_mismatch",
                    "invalid_response", "invalid_request", "consent_required", "operation_pending")) throw error
            // A lost acceptance or a failed read of an existing task is still unresolved.
            if(controller?.state?.phase in setOf(ComponentPreparationPhase.PREPARING,
                    ComponentPreparationPhase.UNCERTAIN)) throw error
            fields("phase" to "failed", "canCancel" to false, "cancelState" to null, "progress" to null)
        }
    }
}
