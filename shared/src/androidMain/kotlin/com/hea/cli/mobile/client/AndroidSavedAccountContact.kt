package com.hea.cli.mobile.client

import com.hea.cli.common.logging.Logger
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import com.hea.cli.protocol.common.EndpointTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID

/** Load only the captured account's transport. An expired NAS token is never sent to reconnect. */
internal suspend fun androidSavedAccountContact(
    saved: StoredAccount,
    httpCandidates: List<ClientEndpoint>,
    http: ClientWire,
    networks: AndroidNetworkMonitor,
    logger: Logger,
    load: suspend () -> TailcatConnection?,
    ensureCurrent: () -> Unit,
): AndroidFirstContact {
    currentCoroutineContext().ensureActive(); ensureCurrent()
    val cached = if (saved.tailcatCredential != null) load() else null
    currentCoroutineContext().ensureActive(); ensureCurrent()
    if (cached != null && cached.scope != saved.scope) fail("identity_mismatch")
    val endpoints = (listOfNotNull(saved.endpoint) + httpCandidates)
        .filter { it.transport == EndpointTransport.HTTP }.distinct()
    val material = cached?.let { DiscoveredTailcatConnection(saved.scope.server.deviceId, false,
        TailcatMaterial(it.port, it.capabilityForTransport())) }
    val found = DiscoveredServer(saved.scope.server.deviceId, endpoints, material, UUID.randomUUID().toString())
    return AndroidFirstContact(found, http, networks, logger, ensureCurrent,
        nativeCandidateOverride = saved.endpoint?.takeIf { material != null && it.transport == EndpointTransport.TAILCAT })
}

/** Route choice ends before the challenge begins; authentication writes are never replayed. */
internal suspend fun AndroidFirstContact.loginSaved(
    saved: StoredAccount, password: String, deviceInfo: Map<String, String>, ensureCurrent: () -> Unit,
): AuthenticatedClient {
    val selected = bootstrap(savedLogin = true).candidate
    // This candidate was built from the captured scope's cache or its known HTTP addresses,
    // then anonymously identity-checked. The persisted grant still uses the original snapshot.
    val transportView = saved.copy(endpoint = selected)
    return use(selected) { authenticateSavedAccount(transportView, selected, it, password, deviceInfo, ensureCurrent) }
}
