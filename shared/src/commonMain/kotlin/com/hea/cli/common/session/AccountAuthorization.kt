package com.hea.cli.common.session

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class AuthorizationState { ALLOWED, LOGIN_REQUIRED, PASSWORD_CHANGE_REQUIRED }
data class AuthorizationStatus(val scope: AccountScope, val generation: Long, val state: AuthorizationState)
class AuthorizationRequired(val state: AuthorizationState) : Exception("authorization_required")
class AuthorizationVerificationPending : Exception("session_verification_pending")
data class AuthorizationVerification(val state: AuthorizationState, val expiresAt: Long? = null)
private const val AUTHORIZATION_VERIFICATION_TIMEOUT_MS = 10_000L
private const val AUTHORIZATION_VERIFICATION_RETRY_MS = 2_000L

class AccountAuthorizationLease(val status: AuthorizationStatus, private val gate: AccountAuthorization) {
    suspend fun requireAccess(passwordOperation: Boolean = false) = gate.requireAccess(status, passwordOperation)
    suspend fun reject(passwordChange: Boolean = false) = gate.reject(status, passwordChange)
    suspend fun requireVerificationAccess() = gate.requireVerificationAccess(status)
    suspend fun verifySession(probe: suspend () -> AuthorizationVerification) = gate.verifySession(status, probe)
}

/** Shared by every foreground/background resource of an account. Secret identity stays in memory. */
class AccountAuthorization(private val now: () -> Long = { 0L }) {
    private class Verification(val probe: suspend () -> AuthorizationVerification) { var flight: Deferred<Unit>? = null; var retryAt = Long.MIN_VALUE }
    private data class Entry(val identity: String, val status: AuthorizationStatus, val expiresAt: Long?, val verification: Verification? = null)
    private val mutex = Mutex()
    private val entries = mutableMapOf<AccountScope, Entry>()
    private var generation = 0L
    private val mutable = MutableStateFlow<Map<AccountScope, AuthorizationStatus>>(emptyMap())
    val states = mutable.asStateFlow()

    /** A newly verified grant replaces an old one. Mere resource creation must use bind. */
    suspend fun activate(scope: AccountScope, identity: String, expiresAt: Long? = null,
        state: AuthorizationState = AuthorizationState.ALLOWED): AuthorizationStatus = mutex.withLock {
        require(identity.isNotEmpty())
        val status = AuthorizationStatus(scope, ++generation, state)
        entries[scope] = Entry(identity, status, expiresAt); publish(); status
    }
    suspend fun bind(scope: AccountScope, identity: String, expiresAt: Long? = null): AuthorizationStatus = mutex.withLock {
        require(identity.isNotEmpty())
        val entry = entries[scope]
        if (entry != null) {
            if (entry.identity != identity) throw AuthorizationRequired(AuthorizationState.LOGIN_REQUIRED)
            return@withLock entry.status
        }
        val status = AuthorizationStatus(scope, ++generation, AuthorizationState.ALLOWED)
        entries[scope] = Entry(identity, status, expiresAt); publish(); status
    }
    private fun checkLocked(lease: AuthorizationStatus, passwordOperation: Boolean) {
        val entry = entries[lease.scope]
        if (entry != null && entry.status.state != AuthorizationState.LOGIN_REQUIRED && entry.expiresAt?.let { it <= now() } == true) {
            entries[lease.scope] = entry.copy(status = entry.status.copy(state = AuthorizationState.LOGIN_REQUIRED)); publish()
        }
        val current = entries[lease.scope]?.status
        if (current == null || current.generation != lease.generation) throw AuthorizationRequired(AuthorizationState.LOGIN_REQUIRED)
        if (current.state != AuthorizationState.ALLOWED && !(passwordOperation && current.state == AuthorizationState.PASSWORD_CHANGE_REQUIRED))
            throw AuthorizationRequired(current.state)
    }

    suspend fun requireAccess(lease: AuthorizationStatus, passwordOperation: Boolean = false) {
        val pending = mutex.withLock { checkLocked(lease, passwordOperation); entries[lease.scope]?.verification }
        if (pending != null) awaitVerification(lease, pending)
        mutex.withLock { checkLocked(lease, passwordOperation) }
    }

    /** Internal probe guard: still checks identity/expiry/restriction, but cannot wait on itself. */
    suspend fun requireVerificationAccess(lease: AuthorizationStatus) = mutex.withLock { checkLocked(lease, passwordOperation = true) }

    /** Ambiguous credential proof errors pause new IO until one scope-bound probe resolves them.
     * Temporary failure retains the probe for the next explicit/request-driven retry, never replays a write. */
    suspend fun verifySession(lease: AuthorizationStatus, probe: suspend () -> AuthorizationVerification) {
        val pending = mutex.withLock {
            checkLocked(lease, passwordOperation = true)
            val entry = entries.getValue(lease.scope)
            entry.verification ?: Verification(probe).also { entries[lease.scope] = entry.copy(verification = it) }
        }
        awaitVerification(lease, pending)
        mutex.withLock { checkLocked(lease, passwordOperation = true) }
    }

    private suspend fun awaitVerification(lease: AuthorizationStatus, pending: Verification) {
        val context = currentCoroutineContext()
        val flight = mutex.withLock {
            checkLocked(lease, passwordOperation = true)
            if (entries[lease.scope]?.verification !== pending) return@withLock null
            pending.flight ?: run {
                if (now() < pending.retryAt) throw AuthorizationVerificationPending()
                val owner = SupervisorJob()
                CoroutineScope(context.minusKey(Job) + owner).async(start = CoroutineStart.LAZY) {
                    try {
                        val result = withTimeout(AUTHORIZATION_VERIFICATION_TIMEOUT_MS) { pending.probe() }
                        mutex.withLock {
                            val entry = entries[lease.scope]
                            if (entry?.status?.generation == lease.generation && entry.verification === pending && entry.status.state != AuthorizationState.LOGIN_REQUIRED) {
                                val next = if (entry.status.state == AuthorizationState.PASSWORD_CHANGE_REQUIRED && result.state == AuthorizationState.ALLOWED)
                                    entry.status.state else result.state
                                entries[lease.scope] = entry.copy(status = entry.status.copy(state = next),
                                    expiresAt = result.expiresAt ?: entry.expiresAt, verification = null)
                                publish()
                            }
                        }
                    } catch (_: Exception) {
                        withContext(NonCancellable) { mutex.withLock { pending.retryAt = now() + AUTHORIZATION_VERIFICATION_RETRY_MS } }
                        // Keep the account and snapshots, but do not permit unverified business IO.
                        throw AuthorizationVerificationPending()
                    } finally {
                        withContext(NonCancellable) { mutex.withLock { pending.flight = null } }
                    }
                }.also { work -> pending.flight = work; work.invokeOnCompletion { owner.complete() } }
            }
        }
        flight?.await()
    }

    /** Only the current grant can invalidate itself. Repeated failures cause one transition. */
    suspend fun reject(lease: AuthorizationStatus, passwordChange: Boolean = false): Boolean = mutex.withLock {
        val entry = entries[lease.scope] ?: return@withLock false
        if (entry.status.generation != lease.generation) return@withLock false
        val next = if (passwordChange) AuthorizationState.PASSWORD_CHANGE_REQUIRED else AuthorizationState.LOGIN_REQUIRED
        if (entry.status.state == next || entry.status.state == AuthorizationState.LOGIN_REQUIRED) return@withLock false
        entries[lease.scope] = entry.copy(status = entry.status.copy(state = next)); publish(); true
    }
    suspend fun renew(lease: AuthorizationStatus, expiresAt: Long?) = mutex.withLock {
        val entry = entries[lease.scope]
        if (entry?.status?.generation == lease.generation && entry.status.state == AuthorizationState.ALLOWED)
            entries[lease.scope] = entry.copy(expiresAt = expiresAt)
    }
    internal suspend fun forget(scope: AccountScope) = mutex.withLock {
        entries.remove(scope)?.verification?.flight?.cancel()
        publish()
    }
    private fun publish() { mutable.value = entries.mapValues { it.value.status } }
}

/** Callers supply the authentication domain and operation context; provider credentials aren't NAS credentials. */
enum class AuthorizationFailure { NONE, LOGIN_REQUIRED, PASSWORD_CHANGE_REQUIRED, VERIFY_SESSION }
fun authorizationFailure(code: String?, accountProtected: Boolean, credentialVerification: Boolean = false): AuthorizationFailure {
    if (!accountProtected) return AuthorizationFailure.NONE
    return when (code?.lowercase()) {
        "1012", "password_change_required" -> AuthorizationFailure.PASSWORD_CHANGE_REQUIRED
        "1001", "unauthenticated", "authentication_required" ->
            if (credentialVerification) AuthorizationFailure.VERIFY_SESSION else AuthorizationFailure.LOGIN_REQUIRED
        else -> AuthorizationFailure.NONE
    }
}
