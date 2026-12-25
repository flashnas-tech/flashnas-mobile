package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.RpcPriorityGate
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Internal native route owner. No capability or fake public endpoint leaves this boundary. */
internal class AppleTailcatAccount(
    scope: AccountScope,
    logicalOrigin: String,
    gate: RpcPriorityGate,
    logs: IosDiagnosticLogs,
    private val ensureCurrent: () -> Unit,
    load: suspend () -> TailcatConnection?,
    private val networkAllowed: () -> Boolean,
) {
    private class Connection(val client: AppleTailcatClient, val wire: AppleNetwork)
    private val owner = TailcatAccountTransport(scope, ensureCurrent, load,
        open = { material ->
            if (!networkAllowed()) fail("consent_required")
            val client = openAppleTailcat(material)
            try {
                val http = AppleTailcatHttp(logicalOrigin) {
                    ensureCurrent()
                    if (!networkAllowed()) fail("consent_required")
                    client.dial(30_000)
                }
                Connection(client, AppleNetwork(gate, logs, http, networkAllowed))
            } catch (error: Throwable) {
                withContext(NonCancellable) { client.close() }
                throw error
            }
        },
        identity = { connection ->
            connection.wire.rpc(logicalOrigin.trimEnd('/') + ServerContract.RPC,
                ServerContract.BOOTSTRAP, fields(), null).obj("server").text("deviceId")
        },
        dispose = { connection ->
            try { connection.wire.close() } finally { connection.client.close() }
        })

    suspend fun <R : Any> use(block: suspend (AppleNetwork) -> R): R? = owner.use { block(it.wire) }
    suspend fun probePath(): TailcatPath {
        ensureCurrent()
        if (!networkAllowed()) fail("consent_required")
        return owner.use { it.client.probePath(2_000) } ?: TailcatPath.UNKNOWN
    }
    suspend fun useSync(block: suspend (TailcatByteStream) -> Unit) {
        ensureCurrent()
        if (!networkAllowed()) fail("consent_required")
        owner.use { connection ->
            val stream = connection.client.dialSync(15_000)
            try { ensureCurrent(); block(stream) }
            finally { withContext(NonCancellable) { stream.close() } }
            Unit
        } ?: throw TailcatTransportFailure("sync_transport_unavailable")
    }
    suspend fun close() = owner.close()
}
