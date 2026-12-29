package com.hea.cli.mobile.client

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Process-only server configuration; never persisted with accounts or discovery records. */
class RuntimeCloudEndpoint {
    private var serverAddress: String? = null
    private var serverId: String? = null
    private var generation = 0L
    private var connectionGeneration = 0L
    fun cancelConnection() { connectionGeneration++ }
    suspend fun connect(load: suspend () -> ClientConnectionSetup): ClientConnectionSetup {
        val expected = ++connectionGeneration
        val setup = load()
        currentCoroutineContext().ensureActive()
        if (expected != connectionGeneration) fail("session_closed")
        accept(setup.server)
        return setup
    }
    fun accept(server: ClientServerInfo) {
        cancelConnection()
        serverId = server.deviceId
        val next = server.cloudRpcUrl?.takeIf { it.isNotBlank() }
        if (next != serverAddress) {
            serverAddress = next
            generation++
        }
    }
    internal fun forget(deviceId: String) {
        if (serverId != deviceId) return
        cancelConnection()
        serverAddress = null
        serverId = null
        generation++
    }
    /** A workflow keeps its original target, but cannot send new requests after a switch. */
    fun capture(appAddress: String): Snapshot = Snapshot(optional(appAddress).orEmpty(), serverAddress != null, generation, this)
    class Snapshot internal constructor(val address: String, val serverCloudConfigured: Boolean, private val generation: Long, private val owner: RuntimeCloudEndpoint) {
        fun checkCurrent() { if (owner.generation != generation) fail("session_closed") }
    }
    fun optional(appAddress: String): String? = serverAddress ?: appAddress.takeIf { it.isNotBlank() }
    fun resolve(appAddress: String): String = optional(appAddress)
        ?: fail("no_candidates")
}
