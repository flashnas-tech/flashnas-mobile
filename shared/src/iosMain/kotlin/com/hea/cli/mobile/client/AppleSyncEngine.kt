package com.hea.cli.mobile.client

import kotlinx.serialization.json.JsonObject

/** Private platform engine. Account authorization and directory access belong to SyncNative. */
internal interface AppleSyncEngine {
    val deviceId: String
    suspend fun request(method: String, path: String, query: Map<String, String> = emptyMap(), body: JsonObject? = null): JsonObject
    suspend fun close()
}

internal expect fun appleSyncEngineAvailable(): Boolean
internal expect fun appleSyncEnginePhase(): Int
internal expect fun appleSyncEngineLogs(): JsonObject
internal expect suspend fun startAppleSyncEngine(root: String): AppleSyncEngine
