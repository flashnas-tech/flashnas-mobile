package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.ServerUpdatesApi
import com.hea.cli.mobile.client.fields
import kotlinx.serialization.json.*

/** The package identity comes from the authenticated NAS brand lock. */
internal class AccessPreparationHost(wire:AccessWire,api:ServerUpdatesApi) {
    private val host=ComponentPreparationHost(api){
        val status=wire.call("remoteAccessor.status",fields(),false)
        val id=(status["componentId"] as? JsonPrimitive)?.content ?: error("service_unavailable")
        require(id in setOf("zeronews-official","zeronews-recalquera")){"service_unavailable"}
        PreparationCapability(id,status["installed"]?.jsonPrimitive?.booleanOrNull==true)
    }
    suspend fun invoke(method:String,params:JsonObject)=host.invoke(when(method){
        "relay.prepare"->PreparationAction.PREPARE
        "relay.preparation"->PreparationAction.OBSERVE
        "relay.cancelPreparation"->PreparationAction.CANCEL
        else->error("capability_denied")
    },params)
}
