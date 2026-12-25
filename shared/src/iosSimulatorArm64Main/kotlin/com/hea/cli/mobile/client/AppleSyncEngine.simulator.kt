package com.hea.cli.mobile.client

internal actual fun appleSyncEngineAvailable() = false
internal actual fun appleSyncEnginePhase() = 0
internal actual fun appleSyncEngineLogs() = kotlinx.serialization.json.buildJsonObject {}
internal actual suspend fun startAppleSyncEngine(root: String): AppleSyncEngine = error("sync_engine_unavailable")
