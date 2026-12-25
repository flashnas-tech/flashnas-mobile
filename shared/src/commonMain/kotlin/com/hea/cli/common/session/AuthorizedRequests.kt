package com.hea.cli.common.session

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** All protected IO for one grant, including native streams. The gate remains the state owner. */
class AuthorizedRequests(
    private val lease: AccountAuthorizationLease,
    private val classify: (Exception) -> AuthorizationFailure,
    private val onRequired: suspend (AuthorizationState) -> Unit,
) {
    private val mutex = Mutex()
    private val jobs = mutableSetOf<Job>()
    private var notified: AuthorizationState? = null

    suspend fun check(passwordOperation: Boolean = false) {
        try { lease.requireAccess(passwordOperation) }
        catch (error: AuthorizationRequired) {
            stop(error.state)
            throw error
        }
    }

    suspend fun requireVerificationAccess() = lease.requireVerificationAccess()

    suspend fun verifySession(probe: suspend () -> AuthorizationVerification) {
        try {
            lease.verifySession(probe)
            try { lease.requireAccess() }
            catch (error: AuthorizationRequired) {
                stop(error.state)
                if (error.state != AuthorizationState.PASSWORD_CHANGE_REQUIRED) throw error
            }
        } catch (error: AuthorizationRequired) { stop(error.state); throw error }
    }

    private suspend fun stop(state: AuthorizationState) {
        val current = currentCoroutineContext()[Job]
        withContext(NonCancellable) {
            val notify = mutex.withLock {
                if (notified == state) false else {
                    notified = state
                    jobs.filter { it != current }.forEach { it.cancel(CancellationException("authorization_required")) }
                    true
                }
            }
            if (notify) onRequired(state)
        }
    }

    suspend fun <T> run(passwordOperation: Boolean = false, block: suspend () -> T): T = coroutineScope {
        val job = currentCoroutineContext().job
        mutex.withLock { jobs.add(job) }
        try {
            check(passwordOperation)
            val value = try { block() }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                when (classify(error)) {
                    AuthorizationFailure.LOGIN_REQUIRED -> {
                        lease.reject(); check(passwordOperation)
                    }
                    AuthorizationFailure.PASSWORD_CHANGE_REQUIRED -> {
                        lease.reject(passwordChange = true)
                        stop(AuthorizationState.PASSWORD_CHANGE_REQUIRED)
                    }
                    else -> Unit
                }
                throw error
            }
            check(passwordOperation)
            value
        } finally { withContext(NonCancellable) { mutex.withLock { jobs.remove(job) } } }
    }

    suspend fun close() = mutex.withLock { jobs.forEach { it.cancel() } }
}
