package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.*
import kotlinx.serialization.json.*

/** Module identity is fixed by the native host, never supplied by web content. */
internal class OptionalModuleHost(private val moduleId: String, private val wire: NvrWire, private val api: ServerUpdatesApi) {
    private suspend fun capability(): JsonObject {
        val module = api.modules().singleOrNull { it.id == moduleId } ?: error("service_unavailable")
        val user = wire.call("users.me", fields(), false)
        val installed = module.installedVersion != null && module.state != "missing"
        return fields("installed" to installed, "available" to (installed && module.activeVersion == module.installedVersion
            && module.state in setOf("running", "available") && 1L in module.businessApiVersions),
            "canPrepare" to (user.text("role") == "admin" && module.state != "disabled"), "state" to module.state)
    }
    private val preparation = ComponentPreparationHost(api) {
        val status = capability()
        PreparationCapability(moduleId, status.flag("installed"), status.flag("canPrepare"))
    }

    suspend fun invoke(action: String, params: JsonObject): JsonObject {
        require(params.keys == setOf("method")) { "invalid_request" }
        if (action == "capability") return capability()
        return preparation.invoke(when (action) {
            "prepare" -> PreparationAction.PREPARE
            "preparation" -> PreparationAction.OBSERVE
            "cancelPreparation" -> PreparationAction.CANCEL
            else -> error("capability_denied")
        }, params)
    }
}
