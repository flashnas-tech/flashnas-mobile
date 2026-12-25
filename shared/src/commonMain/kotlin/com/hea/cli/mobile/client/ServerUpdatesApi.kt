package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.miniapp.MiniModuleRequirement
import kotlinx.serialization.json.*

data class NasModuleInfo(val id: String, val installedVersion: String?, val activeVersion: String?,
    val businessApiVersions: List<Long>, val state: String, val businessAllowed: Boolean) {
    /** Installation readiness is independent of the commercial business permission. */
    fun satisfies(requirement: MiniModuleRequirement): Boolean = id == requirement.moduleId &&
        installedVersion != null && activeVersion == installedVersion && state in setOf("running", "available") &&
        requirement.apiVersion.toLong() in businessApiVersions && atLeast(installedVersion, requirement.minVersion)
}
data class NasTestPlan(val deviceId: String, val test: Boolean, val revision: Long)
data class NasUpdateItem(val componentId: String, val installedVersion: String?, val targetVersion: String, val sizeBytes: Long)
enum class NasRestartScope(val wire: String) { NONE("none"), HUB("hub"), SERVER("server") }
enum class NasUpdateAcceptance(val wire: String) { ACCEPTED("accepted"), ALREADY_RUNNING("alreadyRunning"), UP_TO_DATE("upToDate") }
data class NasUpdateCheck(val deviceId: String, val miniAppReleaseId: String?,
    val assignment: String, val items: List<NasUpdateItem>, val restart: NasRestartScope, val reason: String,
    val requiredComponentId: String? = null)
/** Accepted means NAS owns the update, not that installation has completed. */
data class NasUpdateAccepted(val deviceId: String, val state: NasUpdateAcceptance, val restart: NasRestartScope,
    val operationId: String? = null)

sealed class NasUpdateTarget {
    data object Server : NasUpdateTarget()
    data class MiniApp(val releaseId: String) : NasUpdateTarget()
    data class Component(val componentId: String) : NasUpdateTarget()
}
enum class NasUpdatePhase(val wire: String) {
    IDLE("idle"), PREPARING("preparing"), RESTARTING("restarting"), COMPLETED("completed"), FAILED("failed"), CANCELLED("cancelled")
}
enum class NasTransferStage(val wire: String) { DOWNLOADING("downloading"), VERIFYING("verifying"), INSTALLING("installing") }
data class NasComponentProgress(val componentIndex: Long, val componentCount: Long, val componentId: String,
    val version: String, val stage: NasTransferStage, val completedBytes: Long, val totalBytes: Long)
data class NasUpdateStatus(val phase: NasUpdatePhase, val operationId: String?, val target: NasUpdateTarget?,
    val canCancel: Boolean, val component: NasComponentProgress?)
enum class NasCancelState(val wire: String) { REQUESTED("requested"), ALREADY_FINISHED("alreadyFinished"), TOO_LATE("tooLate") }

/** Uses the same captured account transport as licensing; never chooses a NAS by request parameters. */
class ServerUpdatesApi(private val deviceId: String, private val transport: ServerAccountTransport) {
    init { requireIdentifier(deviceId) }
    private fun plan(row: JsonObject): NasTestPlan {
        checkDevice(row)
        val enabled = when (row.updateText("updatePlan")) {
            "test" -> true
            "stable" -> false
            else -> fail("invalid_response")
        }
        val revision = row.updateLong("revision").takeIf { it > 0 } ?: fail("invalid_response")
        return NasTestPlan(deviceId, enabled, revision)
    }

    internal suspend fun readPlan(): NasTestPlan = plan(
        transport.call("mgmt.updates.plan", fields(), ReplaySafety.READ_ONLY)
    )

    internal suspend fun setPlan(current: NasTestPlan, enabled: Boolean): NasTestPlan {
        if (current.deviceId != deviceId) fail("identity_mismatch")
        if (current.revision < 1) fail("invalid_params")
        if (current.test == enabled) return current
        val updated = plan(transport.call("mgmt.updates.setPlan", fields(
            "deviceId" to deviceId,
            "updatePlan" to if (enabled) "test" else "stable",
            "expectedRevision" to current.revision
        ), ReplaySafety.NON_REPLAYABLE))
        if (updated.test != enabled || updated.revision <= current.revision) fail("invalid_response")
        return updated
    }

    suspend fun modules(): List<NasModuleInfo> {
        val rows = transport.call("mgmt.modules.list", fields(), ReplaySafety.READ_ONLY).updateRows("items")
        return rows.map { row ->
            val apis = row["businessApiVersions"] as? JsonArray ?: fail("invalid_response")
            val versions = apis.map { value ->
                (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                    ?.takeIf { it in 1..4294967295L } ?: fail("invalid_response")
            }
            if (versions.distinct().size != versions.size) fail("invalid_response")
            val state = row.updateText("state")
            if (state !in setOf("running", "available", "disabled", "stopped", "missing")) fail("invalid_response")
            NasModuleInfo(row.updateId("id"),row.updateOptional("installedVersion"),row.updateOptional("activeVersion"),
                versions,state,row.updateBool("businessAllowed"))
        }.also { if(it.map { row -> row.id }.distinct().size != it.size) fail("invalid_response") }
    }
    /** False permits only the download status screen. Its first business request still needs the strict check. */
    suspend fun requireMiniBackend(app: com.hea.cli.mobile.miniapp.InstalledMiniApp,
        allowDownloadStatus: Boolean = false): Boolean {
        val metadata=app.release.catalog ?: return true // Bundled older seed has no online release contract.
        if(metadata.serverApiVersion>1) fail("server_upgrade_required")
        if(metadata.modules.isEmpty()) return true
        val facts=modules()
        val download = metadata.modules.singleOrNull()
        if (allowDownloadStatus && app.release.app.id == "download" &&
            download?.moduleId == "remote-downloader" && download.apiVersion == 1 &&
            facts.any { it.id == download.moduleId && it.state in setOf("stopped", "disabled") &&
                it.installedVersion != null && atLeast(it.installedVersion, download.minVersion) &&
                (it.activeVersion == null && it.businessApiVersions.isEmpty() ||
                    (it.activeVersion == null || it.activeVersion == it.installedVersion) && 1L in it.businessApiVersions) }
        ) return false
        if(!metadata.modules.all { required ->
            facts.any { it.satisfies(required) } ||
                ((app.release.app.id == "download" && required.moduleId == "remote-downloader" ||
                  app.release.app.id == "nvr" && required.moduleId == "nvr") && required.apiVersion == 1 &&
                    facts.any { it.id == required.moduleId && it.state == "missing" })
        }) fail("mini_backend_required")
        return true
    }
    suspend fun checkServer(): NasUpdateCheck = check(NasUpdateTarget.Server)
    suspend fun checkMiniApp(releaseId: String): NasUpdateCheck = check(NasUpdateTarget.MiniApp(releaseId))
    suspend fun checkComponent(componentId: String): NasUpdateCheck = check(NasUpdateTarget.Component(componentId))
    private suspend fun check(target: NasUpdateTarget): NasUpdateCheck {
        val request = target.updateRequest()
        val row = transport.call("mgmt.updates.check", request, ReplaySafety.READ_ONLY)
        checkDevice(row)
        if (row.obj("request") != request) fail("identity_mismatch")
        val assignment = row.updateText("assignment")
        if(assignment !in setOf("stable", "test")) fail("invalid_response")
        val items = row.updateRows("items").map { item -> NasUpdateItem(item.updateId("componentId"),
            item.updateOptional("installedVersion"), item.updateText("targetVersion"), item.updateLong("sizeBytes")) }
        if (items.map { it.componentId }.distinct().size != items.size) fail("invalid_response")
        // Older NAS versions may offer a component upgrade during mini-app preflight.
        // Keep the shared Android/iOS preparation flow limited to initial installation.
        if (target is NasUpdateTarget.MiniApp && row.updateText("reason") == "ready" &&
            items.any { it.installedVersion != null && it.installedVersion != it.targetVersion }) {
            return NasUpdateCheck(deviceId, target.releaseId, assignment, emptyList(),
                NasRestartScope.NONE, "serverUpgradeRequired")
        }
        return NasUpdateCheck(deviceId,(target as? NasUpdateTarget.MiniApp)?.releaseId,assignment,items,
            row.updateRestart(),row.updateText("reason"),(target as? NasUpdateTarget.Component)?.componentId)
    }
    suspend fun applyServer(): NasUpdateAccepted = apply(NasUpdateTarget.Server)
    suspend fun applyMiniApp(releaseId: String): NasUpdateAccepted = apply(NasUpdateTarget.MiniApp(releaseId))
    suspend fun applyComponent(componentId: String): NasUpdateAccepted = apply(NasUpdateTarget.Component(componentId))
    private suspend fun apply(target: NasUpdateTarget): NasUpdateAccepted {
        val request = target.updateRequest()
        // Never replay a trigger after lost responses. Wait for availability and refresh facts.
        val row = transport.call("mgmt.updates.apply", request, ReplaySafety.NON_REPLAYABLE)
        checkDevice(row)
        val state = NasUpdateAcceptance.entries.firstOrNull { it.wire == row.updateText("state") } ?: fail("invalid_response")
        val restart = row.updateRestart()
        val operationId = row.updateOptional("operationId")?.also(::requireUpdateId)
        if(state == NasUpdateAcceptance.UP_TO_DATE) {
            if(restart != NasRestartScope.NONE || operationId != null) fail("invalid_response")
        } else if(operationId == null) fail("invalid_response")
        return NasUpdateAccepted(deviceId,state,restart,operationId)
    }
    /** NAS restart may return idle; it never proves that the old operation completed. */
    suspend fun status(expectedOperationId: String? = null, expectedTarget: NasUpdateTarget? = null): NasUpdateStatus {
        expectedOperationId?.let(::requireUpdateId)
        expectedTarget?.updateRequest()
        val row = transport.call("mgmt.updates.status", fields(), ReplaySafety.READ_ONLY)
        val phase = NasUpdatePhase.entries.firstOrNull { it.wire == row.updateText("phase") } ?: fail("invalid_response")
        val operationId = row.updateOptional("operationId")?.also(::requireUpdateId)
        val target = if(row["request"] == JsonNull) null else row.obj("request").updateTarget()
        val canCancel = row.updateBool("canCancel")
        val component = if(row["component"] == JsonNull) null else row.obj("component").updateProgress()
        if(phase == NasUpdatePhase.IDLE) {
            if(operationId != null || target != null || canCancel || component != null) fail("invalid_response")
        } else {
            if(target == null || (phase != NasUpdatePhase.COMPLETED && operationId == null)) fail("invalid_response")
            if(operationId == null && component != null) fail("invalid_response")
            if(canCancel && (phase != NasUpdatePhase.PREPARING || operationId == null)) fail("invalid_response")
            if(expectedOperationId != null && operationId != expectedOperationId) fail("identity_mismatch")
            if(expectedTarget != null && target != expectedTarget) fail("identity_mismatch")
        }
        return NasUpdateStatus(phase,operationId,target,canCancel,component)
    }
    /** Requested acknowledges cancellation intent, not the worker's terminal state. */
    suspend fun cancel(operationId: String): NasCancelState {
        requireUpdateId(operationId)
        val row = transport.call("mgmt.updates.cancel", fields("operationId" to operationId), ReplaySafety.NON_REPLAYABLE)
        return NasCancelState.entries.firstOrNull { it.wire == row.updateText("state") } ?: fail("invalid_response")
    }
    private fun checkDevice(row: JsonObject) { if(row.updateText("deviceId") != deviceId) fail("identity_mismatch") }

}
private fun requireUpdateId(value: String) { requireIdentifier(value); if(value in setOf(".","..")) fail("invalid_response") }
private fun NasUpdateTarget.updateRequest(): JsonObject = when(this) {
    NasUpdateTarget.Server -> fields("scope" to "server")
    is NasUpdateTarget.MiniApp -> { requireUpdateId(releaseId); fields("scope" to "miniApp","releaseId" to releaseId) }
    is NasUpdateTarget.Component -> { requireUpdateId(componentId); fields("scope" to "component","componentId" to componentId) }
}
private fun JsonObject.updateTarget(): NasUpdateTarget {
    val target = when(updateText("scope")) {
        "server" -> NasUpdateTarget.Server
        "miniApp" -> NasUpdateTarget.MiniApp(updateId("releaseId"))
        "component" -> NasUpdateTarget.Component(updateId("componentId"))
        else -> fail("invalid_response")
    }
    if(this != target.updateRequest()) fail("invalid_response")
    return target
}
private fun JsonObject.updateProgress(): NasComponentProgress {
    val index = updateLong("componentIndex"); val count = updateLong("componentCount")
    if(index !in 1..count) fail("invalid_response")
    val transfer = obj("transfer")
    val stage = NasTransferStage.entries.firstOrNull { it.wire == transfer.updateText("stage") } ?: fail("invalid_response")
    val done = transfer.updateLong("completedBytes"); val total = transfer.updateLong("totalBytes")
    if(done > total) fail("invalid_response")
    return NasComponentProgress(index,count,updateId("componentId"),updateText("version"),stage,done,total)
}
private fun JsonObject.updateText(key: String): String = (get(key) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content ?: fail("invalid_response")
private fun JsonObject.updateId(key: String): String = updateText(key).also(::requireIdentifier)
private fun JsonObject.updateOptional(key: String): String? = if(get(key) == JsonNull) null else updateText(key)
private fun JsonObject.updateBool(key: String): Boolean = (get(key) as? JsonPrimitive)
    ?.takeUnless { it.isString }?.booleanOrNull ?: fail("invalid_response")
private fun JsonObject.updateLong(key: String): Long = (get(key) as? JsonPrimitive)
    ?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 } ?: fail("invalid_response")
private fun JsonObject.updateRows(key: String): List<JsonObject> = (get(key) as? JsonArray ?: fail("invalid_response"))
    .map { it as? JsonObject ?: fail("invalid_response") }
internal fun atLeast(actual: String, minimum: String): Boolean {
    fun parts(value: String): List<String>? = value.takeIf { it.matches(Regex("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)")) }?.split('.')
    val a = parts(actual) ?: return false; val b = parts(minimum) ?: return false
    for ((left,right) in a.zip(b)) {
        val comparison = if(left.length == right.length) left.compareTo(right) else left.length.compareTo(right.length)
        if(comparison != 0) return comparison > 0
    }
    return true
}

private fun JsonObject.updateRestart(): NasRestartScope = NasRestartScope.entries.firstOrNull { it.wire == updateText("restart") } ?: fail("invalid_response")
