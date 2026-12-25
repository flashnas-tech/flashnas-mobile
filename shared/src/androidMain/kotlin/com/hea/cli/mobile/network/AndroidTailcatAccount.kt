package com.hea.cli.mobile.network

import com.hea.cli.common.routing.isHtmlResponse
import com.hea.cli.common.routing.Endpoint
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Captured account generation; the logical candidate never goes into the shared server catalog. */
internal class AndroidTailcatAccount(
    private val scope: AccountScope,
    private val load: suspend () -> TailcatConnection?,
    private val requireNetwork: suspend () -> Unit,
    private val ensureCurrent: () -> Unit,
    internal val materialReference: com.hea.cli.common.session.CredentialRef? = null,
    private val open: suspend (TailcatMaterial) -> TailcatByteClient = { openAndroidTailcat(it) },
    internal val syncPort: Int? = null,
    private val defaultNetwork: () -> String = { "" },
    private val onNetworkChange: () -> Unit = {},
) {
    private val stopped = AtomicBoolean()
    val candidate = Endpoint("native-${UUID.randomUUID()}", scope.server,
        ServiceEntry("https://tailcat-${UUID.randomUUID()}.invalid", AccessKind.CUSTOM,
            ConnectionPath.UNKNOWN, EndpointTransport.TAILCAT))
    private class Connection(val client: TailcatByteClient, val http: AndroidTailcatHttp)
    private fun checkCurrent() { if (stopped.get()) throw IOException("session_closed"); ensureCurrent() }
    private val ownerLock = kotlinx.coroutines.sync.Mutex()
    private var generation: String? = null
    private var owner: TailcatAccountTransport<Connection>? = null

    private suspend fun currentOwner(): TailcatAccountTransport<Connection> = ownerLock.withLock {
        checkCurrent()
        val network = defaultNetwork()
        owner?.let { previous ->
            if (generation == network) return@withLock previous
            withContext(NonCancellable) { previous.close() }
            onNetworkChange()
        }
        generation = network
        newOwner(network).also { owner = it }
    }

    private fun newOwner(network: String) = TailcatAccountTransport(scope, {
        checkCurrent()
        if (defaultNetwork() != network) throw IOException("network_changed")
    }, load,
        open = { material ->
            requireNetwork()
            val client = open(TailcatMaterial(material.port, material.capabilityForTransport(), material.syncPort))
            try {
                Connection(client, AndroidTailcatHttp(candidate.entry.address, client) {
                    checkCurrent(); runBlocking { requireNetwork() }
                })
            } catch (error: Throwable) { withContext(NonCancellable) { client.close() }; throw error }
        },
        identity = { connection ->
            val id = UUID.randomUUID().toString()
            val request = Request.Builder().url(candidate.entry.address + ServerContract.RPC)
                .header(ServerContract.REQUESTED_WITH_HEADER, ServerContract.REQUESTED_WITH_VALUE)
                .post(fields("jsonrpc" to "2.0", "id" to id, "method" to ServerContract.BOOTSTRAP,
                    "params" to fields()).toString().toRequestBody("application/json".toMediaType())).build()
            val call = connection.http.native.newCall(request)
            val response = call.awaitResponse()
            try {
                if (!response.isSuccessful || isHtmlResponse(response.header("Content-Type")))
                    throw HttpStatusException(response.code, response.header("Retry-After"), isHtmlResponse(response.header("Content-Type")))
                val text = interruptibleHttpRead(call::cancel) {
                    val source = response.body?.source() ?: throw IOException("empty_rpc_response")
                    source.request(1_048_577)
                    if (source.buffer.size > 1_048_576) throw IOException("response_too_large")
                    source.readUtf8()
                }
                val envelope = Json.parseToJsonElement(text) as? JsonObject ?: fail("invalid_response")
                validateNasRpcEnvelope(envelope, id)
                if (envelope["error"] != null && envelope["error"] != JsonNull) fail("invalid_response")
                envelope.obj("result").obj("server").text("deviceId")
            } finally { response.closeOnIo() }
        },
        dispose = { connection -> try { connection.http.close() } finally { connection.client.close() } })

    suspend fun client(route: VerifiedRoute): OkHttpClient {
        checkCurrent()
        if (route.endpoint != candidate) throw IOException("native_route_mismatch")
        return currentOwner().use { it.http.native } ?: throw IOException("native_connection_unavailable")
    }
    suspend fun probePath(route: VerifiedRoute): TailcatPath {
        checkCurrent()
        if (route.endpoint != candidate) throw IOException("native_route_mismatch")
        requireNetwork()
        return currentOwner().use { it.client.probePath(2_000) } ?: TailcatPath.UNKNOWN
    }
    fun stop() { stopped.set(true) }
    internal suspend fun probeSyncPath():TailcatPath {
        checkCurrent();requireNetwork()
        return currentOwner().use { it.client.probePath(2_000) } ?: TailcatPath.UNKNOWN
    }
    internal suspend fun useSync(block:suspend (TailcatByteStream)->Unit) {
        checkCurrent(); requireNetwork()
        if(syncPort==null)throw IOException("sync_transport_unavailable")
        currentOwner().use { connection ->
            val stream=connection.client.dialSync(15_000)
            try { checkCurrent();block(stream) }
            finally { withContext(NonCancellable){stream.close()} }
            Unit
        } ?: throw IOException("native_connection_unavailable")
    }
    suspend fun close() {
        stop()
        withContext(NonCancellable) { ownerLock.withLock { owner?.close(); owner = null } }
    }
}
