package com.hea.cli.mobile.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

enum class SessionRecoveryState { NONE, VERIFIED, CACHED, AUTHENTICATION_REQUIRED, PASSWORD_CHANGE_REQUIRED, IDENTITY_REJECTED }
enum class SessionFailure { AUTHENTICATION, IDENTITY, TEMPORARY, OTHER }

private const val RECONNECT_RETRY_COUNT = 3
private const val RECONNECT_INITIAL_DELAY_MS = 1_000L

/** Platform-neutral restore orchestration. Temporary outages never revoke a grant or pause tasks. */
suspend fun recoverSelectedSession(
    restoreGrant: suspend () -> Boolean,
    refresh: suspend () -> Unit,
    classify: (Exception) -> SessionFailure,
    invalidateGrant: suspend () -> Unit,
    retryTemporaryRefresh: Boolean = false,
    deferRefreshToMonitor: Boolean = false,
): SessionRecoveryState {
    try {
        if (!restoreGrant()) return SessionRecoveryState.NONE
        // The caller has opened only the selected, locally valid grant. Its foreground
        // monitor now owns verification, including network changes and cancellation.
        if (deferRefreshToMonitor) return SessionRecoveryState.CACHED
        var retry = 0
        while (true) {
            try {
                refresh()
                return SessionRecoveryState.VERIFIED
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (!retryTemporaryRefresh || classify(error) != SessionFailure.TEMPORARY || retry >= RECONNECT_RETRY_COUNT) throw error
                // Refresh is read-only and reselects/validates its route each attempt. Never replay login or writes.
                delay(RECONNECT_INITIAL_DELAY_MS * (1L shl retry++))
            }
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        return when (classify(error)) {
            SessionFailure.TEMPORARY -> SessionRecoveryState.CACHED
            SessionFailure.AUTHENTICATION -> {
                invalidateGrant()
                SessionRecoveryState.AUTHENTICATION_REQUIRED
            }
            SessionFailure.IDENTITY -> SessionRecoveryState.IDENTITY_REJECTED
            SessionFailure.OTHER -> throw error
        }
    }
}

/** Explicit rejection only; no message-text matching and no 403 -> logout conversion. */
fun sessionFailure(code: String?, transportFailure: Boolean = false): SessionFailure = when (code?.lowercase()) {
    "identity_mismatch" -> SessionFailure.IDENTITY
    "1001", "1012", "unauthenticated", "authentication_required", "password_change_required" -> SessionFailure.AUTHENTICATION
    "1008", "1009", "unavailable", "deadline_exceeded", "500", "502", "503", "504", "http_500", "http_502", "http_503", "http_504" -> SessionFailure.TEMPORARY
    else -> if (transportFailure) SessionFailure.TEMPORARY else SessionFailure.OTHER
}
