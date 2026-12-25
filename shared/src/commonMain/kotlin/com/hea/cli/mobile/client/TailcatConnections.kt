package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

/** Presentation only; no secret or account-specific login state. */
enum class P2pConnectionState { MISSING, SAVED, CLEARED, UNAVAILABLE }

/** Network-layer material. Never expose through the miniapp bridge or a public URL. */
internal class TailcatConnection internal constructor(
    val scope: AccountScope,
    val port: Int,
    private val capability: String,
    val syncPort: Int? = null,
    val fromImportedCard: Boolean = false,
) {
    fun capabilityForTransport(): String = capability
    /** Only for CredentialStore, never for ordinary metadata or diagnostics. */
    fun encodeForSecretStorage(): String = fields("schemaVersion" to 1, "provider" to "tailcat",
        "deviceId" to scope.server.deviceId,
        "port" to port, "capability" to capability).let { row ->
            if (syncPort == null) row else JsonObject(row + ("syncPort" to JsonPrimitive(syncPort)))
        }.toString()
    override fun toString(): String = "TailcatConnection([redacted])"
}

/** Uses a captured, identity-verified NAS session; does not install, enable or store anything.
 * The platform caller must use its existing authorized RPC and session-generation check.
 * LAN enrollment is enforced by the NAS; any active member may enroll after administrator enablement.
 */
internal class TailcatConnections(
    private val scope: AccountScope,
    private val ensureCurrent: () -> Unit,
    private val rpc: suspend (String, JsonObject) -> JsonObject,
) {
    suspend fun read(): TailcatConnection {
        currentCoroutineContext().ensureActive()
        ensureCurrent()
        val row = try { rpc("remoteAccessor.clientConnection", fields("expectedDeviceId" to scope.server.deviceId)) }
        catch (error: ClientException) {
            if (error.code == "permission_denied") fail("p2p_local_login_required")
            throw error
        }
        currentCoroutineContext().ensureActive()
        ensureCurrent()
        if ((row["lanAuthorized"] as? JsonPrimitive)?.booleanOrNull != true)
            fail("p2p_local_login_required")
        return decodeTailcatConnection(row, scope)
    }
}

internal fun decodeTailcatConnection(row: JsonObject, scope: AccountScope): TailcatConnection {
    fun text(key: String): String = (row[key] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content ?: fail("invalid_response")
    if (text("deviceId") != scope.server.deviceId || text("userId") != scope.userId)
        fail("identity_mismatch")
    return decodeTailcatMaterial(row).forAccount(scope)
}

/** Commit server-scoped material before making a native candidate usable. Same material is a no-op. */
internal suspend fun refreshTailcatConnection(
    saved: StoredAccount,
    store: PersistentAccountSessions,
    ensureCurrent: () -> Unit,
    rpc: suspend (String, JsonObject) -> JsonObject,
    now: () -> Long,
    activate: suspend () -> Unit,
): Boolean {
    val grant = saved.session.credential ?: fail("authentication_required")
    val revision = store.connectionAcquisitionRevision(saved.scope.server) ?: return false
    val material = TailcatConnections(saved.scope, ensureCurrent, rpc).read()
    val previous = store.tailcatConnection(saved.scope, grant, ensureCurrent)
    if (previous?.encodeForSecretStorage() == material.encodeForSecretStorage()) return false
    store.rememberTailcatConnection(saved.scope, grant, material, now(), ensureCurrent, revision)
    currentCoroutineContext().ensureActive(); ensureCurrent()
    activate()
    return true
}
