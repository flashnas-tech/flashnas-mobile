package com.hea.cli.mobile.client

import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A saved account is selected by scope, never searched by username or an address. */
internal suspend fun authenticateSavedAccount(
    saved: StoredAccount,
    candidate: ClientEndpoint,
    wire: ClientWire,
    password: String,
    deviceInfo: Map<String, String>,
    ensureCurrent: () -> Unit,
): AuthenticatedClient {
    currentCoroutineContext().ensureActive(); ensureCurrent()
    if (candidate.expectedDeviceId != saved.scope.server.deviceId ||
        (candidate.transport == EndpointTransport.TAILCAT && (candidate != saved.endpoint || saved.tailcatCredential == null)))
        fail("identity_mismatch")
    // Preserve the saved endpoint type; a native-only account must never become a system HTTP URL.
    val result = ServerClientProtocol(wire).login(candidate, saved.session.account.user.userName, password, deviceInfo)
    currentCoroutineContext().ensureActive(); ensureCurrent()
    verifySavedIdentity(saved.scope, result.session.deviceId, result.session.userId)
    return result
}

/**
 * A username edit starts a fresh login on the chosen NAS. Only the device is reused.
 * The saved account's grant, identity and local data never become the new user's.
 */
internal suspend fun authenticateAnotherUser(
    original: com.hea.cli.common.scope.AccountRecord,
    candidate: ClientEndpoint,
    wire: ClientWire,
    name: String,
    password: String,
    deviceInfo: Map<String, String>,
    ensureCurrent: () -> Unit,
): AuthenticatedClient {
    currentCoroutineContext().ensureActive(); ensureCurrent()
    if (name == original.user.userName) fail("saved_account_mismatch")
    if (candidate.expectedDeviceId != original.scope.server.deviceId) fail("identity_mismatch")
    val result = ServerClientProtocol(wire).login(candidate, name, password, deviceInfo)
    currentCoroutineContext().ensureActive(); ensureCurrent()
    if (result.session.userName != name || result.session.userId == original.scope.userId)
        fail("saved_account_mismatch")
    return result
}

/** Compare the server first. A matching display name never proves account continuity. */
internal fun verifySavedIdentity(scope: com.hea.cli.common.scope.AccountScope, deviceId: String, userId: String) {
    if (deviceId != scope.server.deviceId) fail("identity_mismatch")
    if (userId != scope.userId) throw ClientException("identity_mismatch", "saved_user_id")
}

/** Retain the common recovery code and never display raw server details. */
internal fun ClientException.savedLoginIssue(): ClientException = when {
    code != "identity_mismatch" -> this
    detail == "saved_user_id" -> ClientException("saved_account_mismatch")
    else -> ClientException("saved_computer_mismatch")
}
