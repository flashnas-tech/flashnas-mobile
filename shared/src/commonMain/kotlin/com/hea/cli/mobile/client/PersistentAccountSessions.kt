package com.hea.cli.mobile.client

import com.hea.cli.protocol.common.EndpointTransport

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.protocol.common.UserIdentity
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Platform ports. Reads distinguish absence from unavailable/corrupt storage by throwing. */
internal interface SessionIndexFile {
    suspend fun read(): String?
    /** Atomic replacement: failure must preserve the previous complete index. */
    suspend fun replace(value: String)
}
internal interface CredentialStore {
    suspend fun put(scope: AccountScope, reference: CredentialRef, token: String)
    suspend fun read(scope: AccountScope, reference: CredentialRef): String?
    suspend fun remove(scope: AccountScope, reference: CredentialRef)
    suspend fun putServer(server: ServerIdentity, reference: CredentialRef, material: String) { fail("credential_unavailable") }
    suspend fun readServer(server: ServerIdentity, reference: CredentialRef): String? = fail("credential_unavailable")
    suspend fun removeServer(server: ServerIdentity, reference: CredentialRef) { fail("credential_unavailable") }
}

internal data class StoredAccount(
    val session: SavedSession,
    val endpoint: ClientEndpoint?,
    val personalRoot: String?,
    val presentation: ClientAccountPresentation = ClientAccountPresentation(),
    val tailcatCredential: CredentialRef? = null,
) { val scope get() = session.account.scope }

/** One small atomic index commits the account record and selection together; tokens never enter it.
 * A fresh opaque reference per login prevents overwriting the previous grant before commit.
 * Android can adopt these ports without changing its existing callers or migrating content caches.
 */
internal class PersistentAccountSessions(
    private val file: SessionIndexFile,
    private val secrets: CredentialStore,
    private val freshReference: () -> String,
) {
    private data class Index(val accounts: List<StoredAccount>, val selected: AccountScope?, val connections: Map<String, CredentialRef> = emptyMap(), val revisions: Map<String, Long> = emptyMap(), val blocked: Set<String> = emptySet(), val accessNames: Map<String, String> = emptyMap(), val cards: Map<String, JsonObject> = emptyMap())
    private val mutex = Mutex()
    private val changes = MutableStateFlow(0L)

    suspend fun connectionState(server: ServerIdentity): P2pConnectionState = mutex.withLock {
        val index = load()
        when {
            server.deviceId in index.blocked -> P2pConnectionState.CLEARED
            readServerConnection(index, server) != null -> P2pConnectionState.SAVED
            else -> P2pConnectionState.MISSING
        }
    }
    fun connectionStates(server: ServerIdentity): Flow<P2pConnectionState> = changes.map {
        try { connectionState(server) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { P2pConnectionState.UNAVAILABLE }
    }.distinctUntilChanged()


    private fun scope(row: JsonObject) = AccountScope(ServerIdentity(row.text("deviceId")), row.text("userId"))
    private fun identity(scope: AccountScope) = fields("deviceId" to scope.server.deviceId, "userId" to scope.userId)
    private suspend fun load(): Index {
        val raw = file.read() ?: return Index(emptyList(), null)
        try {
            require(raw.length <= 1_048_576)
            val json = Json.parseToJsonElement(raw).jsonObject
            val version = json.number("version")
            require(version == 2L || version == 3L)
            // Old account material had no authenticated LAN provenance; never promote it.
            val connections = if (version == 3L) (json["connections"] as? JsonObject ?: error("connections_missing"))
                .mapValues { (id, value) -> requireIdentifier(id); CredentialRef((value as JsonPrimitive).content).also { require(it.value.isNotBlank()) } }
                else emptyMap()
            require(connections.size <= 256 && connections.values.distinct().size == connections.size)
            val rows = json.rows("accounts")
            require(rows.size <= 256)
            val accounts = rows.map { row ->
                val scope = scope(row)
                val ref = (row["credential"] as? JsonPrimitive)?.contentOrNull?.let(::CredentialRef)
                val expiry = row.number("expiresAt")
                require(ref == null || (ref.value.isNotBlank() && expiry != null && expiry >= 0))
                val state = AuthorizationState.valueOf(row.text("authorizationState"))
                val tailcat = connections[scope.server.deviceId]
                StoredAccount(SavedSession(AccountRecord(scope, UserIdentity(scope.userId, row.text("userName"))), ref, expiry, state),
                    (row["address"] as? JsonPrimitive)?.contentOrNull?.let { address ->
                        ClientEndpoint(address, (row["lan"] as JsonPrimitive).boolean, scope.server.deviceId,
                            (row["connectionPath"] as? JsonPrimitive)?.contentOrNull?.let { com.hea.cli.protocol.common.ConnectionPath.valueOf(it) } ?: com.hea.cli.protocol.common.ConnectionPath.DIRECT,
                            (row["transport"] as? JsonPrimitive)?.contentOrNull?.let { com.hea.cli.protocol.common.EndpointTransport.valueOf(it) } ?: com.hea.cli.protocol.common.EndpointTransport.HTTP) },
                    (row["personalRoot"] as? JsonPrimitive)?.contentOrNull,
                    ClientAccountPresentation((row["nickname"] as? JsonPrimitive)?.contentOrNull,
                        (row["serverName"] as? JsonPrimitive)?.contentOrNull), tailcat)
            }
            require(accounts.map { it.scope }.distinct().size == accounts.size)
            val selected = (json["selected"] as? JsonObject)?.let(::scope)
            require(selected == null || accounts.any { it.scope == selected })
            val revisions = (json["p2pRevisions"] as? JsonObject)?.mapValues { (_, value) -> (value as JsonPrimitive).long.also { require(it >= 0) } } ?: emptyMap()
            val blocked = (json["p2pBlocked"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
            val names = (json["accessNames"] as? JsonObject)?.mapValues { (id, value) ->
                requireIdentifier(id)
                (value as JsonPrimitive).also { require(it.isString) }.content.also { require(it.isNotBlank() && it.length <= 253) }
            } ?: emptyMap()
            require(names.size <= 256)
            val cards = (json["nasAddresses"] as? JsonObject)?.mapValues { it.value.jsonObject }.orEmpty()
            return Index(accounts, selected, connections, revisions, blocked, names, cards)
        } catch (_: Exception) { fail("session_index_corrupt") }
    }
    private suspend fun write(index: Index) {
        require(index.accounts.size <= 256 && index.connections.size <= 256 && index.accessNames.size <= 256)
        val raw = fields("version" to 3, "nasAddresses" to JsonObject(index.cards), "accessNames" to JsonObject(index.accessNames.mapValues { JsonPrimitive(it.value) }), "connections" to JsonObject(index.connections.mapValues { JsonPrimitive(it.value.value) }), "p2pRevisions" to JsonObject(index.revisions.mapValues { JsonPrimitive(it.value) }), "p2pBlocked" to JsonArray(index.blocked.map(::JsonPrimitive)), "selected" to index.selected?.let(::identity),
            "accounts" to JsonArray(index.accounts.map { account ->
                fields("deviceId" to account.scope.server.deviceId, "userId" to account.scope.userId,
                    "userName" to account.session.account.user.userName,
                    "nickname" to account.presentation.nickname, "serverName" to account.presentation.serverName,
                    "credential" to account.session.credential?.value, "expiresAt" to account.session.expiresAtEpochMillis,
                    "authorizationState" to account.session.authorizationState.name,
                    "address" to account.endpoint?.address, "lan" to account.endpoint?.lan, "connectionPath" to account.endpoint?.connectionPath?.name,
                    "transport" to account.endpoint?.transport?.name, "personalRoot" to account.personalRoot)
            })).toString()
        require(raw.length <= 1_048_576)
        file.replace(raw)
        changes.value += 1
    }
    suspend fun savedCard(scope: AccountScope): JsonObject? = mutex.withLock {
        val index = load()
        if (index.accounts.none { it.scope == scope }) return@withLock null
        index.cards[scope.server.deviceId]
    }

    suspend fun rememberCard(scope: AccountScope, card: JsonObject, check: suspend () -> Unit): JsonObject = mutex.withLock {
        check()
        val index = load()
        if (index.accounts.none { it.scope == scope } || card.text("deviceId") != scope.server.deviceId) fail("session_changed")
        // Store only the public view. Never persist a link, capability or unrecognized RPC fields here.
        val clean = fields("schemaVersion" to 1, "deviceId" to card.text("deviceId"), "name" to card.text("name"),
            "revision" to (card.number("revision") ?: fail("invalid_response")),
            "endpoints" to JsonArray(card.rows("endpoints").map { fields("url" to it.text("url"), "source" to it.text("source"),
                "networkScope" to it.text("networkScope"), "routeKind" to it.text("routeKind")) }),
            "manualAddresses" to JsonArray(manualAddresses(card).map(::JsonPrimitive)))
        val previous = index.cards[scope.server.deviceId]
        if (previous != null && (previous.number("revision") ?: 0) > clean.number("revision")!!) return@withLock previous
        if (clean != previous) withContext(NonCancellable) {
            check()
            write(index.copy(cards = index.cards + (scope.server.deviceId to clean)))
            try { check() } catch (e: Exception) { write(index); throw e }
        }
        clean
    }

    suspend fun accessName(server: ServerIdentity): String? = mutex.withLock { load().accessNames[server.deviceId] }

    /** Only caller-verified NAS snapshots/HTTP endpoints, guarded by the current account grant. */
    suspend fun rememberVerifiedServer(scope: AccountScope, grant: CredentialRef,
        info: ClientServerInfo? = null, endpoint: ClientEndpoint? = null, ensureCurrent: () -> Unit) = mutex.withLock {
        val caller = currentCoroutineContext()
        fun check() { caller.ensureActive(); ensureCurrent() }
        check()
        val index = load()
        if (index.accounts.none { it.scope == scope && it.session.credential == grant }) fail("session_changed")
        if (info != null && info.deviceId != scope.server.deviceId) fail("identity_mismatch")
        if (endpoint != null && (endpoint.expectedDeviceId != scope.server.deviceId ||
            endpoint.transport != com.hea.cli.protocol.common.EndpointTransport.HTTP)) fail("identity_mismatch")
        val names = namesFor(index.accessNames, scope.server, info)
        val accounts = if (endpoint == null) index.accounts else index.accounts.map {
            if (it.scope.server == scope.server) it.copy(endpoint = endpoint) else it
        }
        if (names != index.accessNames || accounts != index.accounts) withContext(NonCancellable) {
            check()
            write(index.copy(accounts = accounts, accessNames = names))
            try { check() } catch (error: Exception) { write(index); throw error }
        }
    }
    private fun namesFor(names: Map<String, String>, server: ServerIdentity, info: ClientServerInfo?): Map<String, String> {
        if (info == null) return names
        if (info.deviceId != server.deviceId) fail("identity_mismatch")
        val name = info.resolvedAccessName(names[server.deviceId])
        require(name == null || name.length <= 253)
        return if (name == null) names - server.deviceId else names + (server.deviceId to name)
    }
    suspend fun accounts(): List<StoredAccount> = mutex.withLock { load().accounts }

    /** Read names and members atomically without a second index read for each device. */
    suspend fun directorySnapshot(): Pair<List<StoredAccount>, Map<String, String>> = mutex.withLock {
        val index = load()
        index.accounts to index.accessNames
    }

    suspend fun selected(): StoredAccount? = mutex.withLock { load().let { index -> index.accounts.find { it.scope == index.selected } } }
    suspend fun find(scope: AccountScope): StoredAccount? = mutex.withLock { load().accounts.find { it.scope == scope } }
    suspend fun select(scope: AccountScope?) = mutex.withLock {
        val index = load(); require(scope == null || index.accounts.any { it.scope == scope })
        write(index.copy(selected = scope))
    }
    /** SessionStore adapter for verified identities. Does not select accounts. */
    suspend fun saveSession(session: SavedSession, endpoint: ClientEndpoint? = null, select: Boolean = false) = mutex.withLock {
        require(session.credential == null || (session.expiresAtEpochMillis ?: -1) >= 0)
        val index = load()
        val old = index.accounts.find { it.scope == session.account.scope }
        val row = StoredAccount(session, endpoint ?: old?.endpoint, old?.personalRoot, old?.presentation ?: ClientAccountPresentation(), old?.tailcatCredential)
        write(index.copy(accounts = index.accounts.filterNot { it.scope == row.scope } + row, selected = if (select) row.scope else index.selected))
    }
    suspend fun saveIdentity(account: AccountRecord) = mutex.withLock {
        val index = load()
        val old = index.accounts.find { it.scope == account.scope }
        val row = old?.copy(session = old.session.copy(account = account))
            ?: StoredAccount(SavedSession(account, null, null), null, null)
        write(index.copy(accounts = index.accounts.filterNot { it.scope == row.scope } + row))
    }
    /** Only a confirmed local removal enters these two operations. Retain a login-required
     * row until cleanup succeeds. Device access data belongs to every account on the NAS. */
    suspend fun eraseLocalAccount(
        expected: StoredAccount, releaseBindings: suspend () -> Unit, erase: suspend () -> Unit,
    ) = mutex.withLock {
        val scope = expected.scope
        val index = load()
        val row = index.accounts.single { it.scope == scope }
        check(row.sameLogin(expected))
        // A locked or unreadable shared engine must leave the login available for retry.
        releaseBindings()
        val detached = index.copy(
            accounts = index.accounts.map { if (it.scope != scope) it else it.copy(session = it.session.copy(
                credential = null, expiresAtEpochMillis = null, authorizationState = AuthorizationState.LOGIN_REQUIRED
            )) },
            selected = index.selected.takeUnless { it == scope },
        )
        write(detached)
        row.session.credential?.let { secrets.remove(scope, it) }
        erase()
        write(detached.copy(accounts = detached.accounts.filterNot { it.scope == scope }))
    }

    suspend fun eraseLocalDevice(server: ServerIdentity, eraseSecrets: suspend () -> Unit) = mutex.withLock {
        val index = load()
        check(index.accounts.none { it.scope.server == server })
        val id = server.deviceId
        val secret = index.connections[id]
        write(index.copy(connections = index.connections - id, accessNames = index.accessNames - id,
            blocked = index.blocked - id, revisions = index.revisions - id, cards = index.cards - id))
        secret?.let { secrets.removeServer(server, it) }
        eraseSecrets()
    }

    suspend fun removeAccount(scope: AccountScope) = mutex.withLock {
        val index = load()
        val old = index.accounts.find { it.scope == scope }
        withContext(NonCancellable) {
            write(index.copy(accounts = index.accounts.filterNot { it.scope == scope }, selected = index.selected.takeUnless { it == scope }, accessNames = if (index.accounts.any { it.scope != scope && it.scope.server == scope.server }) index.accessNames else index.accessNames - scope.server.deviceId))
            old?.session?.credential?.let { secrets.remove(scope, it) }
            Unit
        }
    }
    suspend fun remember(client: AuthenticatedClient, canCommit: () -> Boolean = { true }): StoredAccount =
        rememberChecked(client, null, canCommit)

    suspend fun rememberWithConnection(client: AuthenticatedClient, connection: TailcatConnection,
        canCommit: () -> Boolean): StoredAccount = rememberChecked(client, null, canCommit, connection)

    suspend fun rememberReauthenticated(client: AuthenticatedClient, captured: StoredAccount,
        canCommit: () -> Boolean): StoredAccount = rememberChecked(client, captured, canCommit)

    private suspend fun rememberChecked(client: AuthenticatedClient, captured: StoredAccount?,
        canCommit: () -> Boolean, connection: TailcatConnection? = null): StoredAccount = mutex.withLock {
        val value = client.session
        val scope = AccountScope(ServerIdentity(value.deviceId), value.userId)
        require(client.token.isNotBlank() && (client.expiresAt ?: 0) > 0)
        val index = load()
        val previous = index.accounts.find { it.scope == scope }
        if (captured != null && (captured.scope != scope || previous == null ||
                previous.session.credential != captured.session.credential)) fail("session_changed")
        val ref = CredentialRef(freshReference())
        require(ref.value.isNotBlank() && ref !in index.connections.values && index.accounts.none { it.session.credential == ref })
        val serverId = scope.server.deviceId
        val oldTransport = index.connections[serverId]
        var importedRef: CredentialRef? = null
        if (connection != null) {
            if (connection.scope != scope) fail("identity_mismatch")
            val cached = readServerConnection(index, scope.server)
            val matches = cached != null && cached.port == connection.port &&
                cached.capabilityForTransport() == connection.capabilityForTransport()
            if (!connection.fromImportedCard) {
                if (cached == null) fail("connection_unavailable")
                if (!matches) fail("identity_mismatch")
            } else if (serverId !in index.blocked && (cached == null ||
                    value.candidate.transport == EndpointTransport.TAILCAT && (!matches || cached.syncPort != connection.syncPort))) {
                importedRef = CredentialRef(freshReference())
                require(importedRef != ref && importedRef !in index.connections.values &&
                    index.accounts.none { it.session.credential == importedRef })
            } else if (serverId in index.blocked && value.candidate.transport == EndpointTransport.TAILCAT) {
                fail("connection_unavailable")
            }
        }
        val committedIndex = if (importedRef == null) index else index.copy(
            connections = index.connections + (serverId to importedRef),
            revisions = index.revisions + (serverId to ((index.revisions[serverId] ?: 0) + 1)))
        val account = StoredAccount(SavedSession(AccountRecord(scope, UserIdentity(value.userId, value.userName)), ref, client.expiresAt,
            if (value.passwordChangeRequired) AuthorizationState.PASSWORD_CHANGE_REQUIRED else AuthorizationState.ALLOWED),
            value.candidate.copy(expectedDeviceId = value.deviceId), client.personalRoot?.let { SpacePaths.personalRoot(value.userId) },
            ClientAccountPresentation(client.nickname ?: value.presentation.nickname, client.server?.displayName ?: value.presentation.serverName), committedIndex.connections[serverId])
        // Cancellation cannot split the secret/index commit. No suspension between commit and return.
        withContext(NonCancellable) {
            if (!canCommit()) throw kotlinx.coroutines.CancellationException("session_changed")
            try {
                if (importedRef != null) secrets.putServer(scope.server, importedRef, requireNotNull(connection).encodeForSecretStorage())
                secrets.put(scope, ref, client.token)
                if (!canCommit()) throw kotlinx.coroutines.CancellationException("session_changed")
                write(committedIndex.copy(accounts = index.accounts.filterNot { it.scope == scope } + account, selected = scope, accessNames = namesFor(index.accessNames, scope.server, client.server)))
                if (!canCommit()) {
                    write(index)
                    throw kotlinx.coroutines.CancellationException("session_changed")
                }
            }
            catch (error: Exception) {
                if (importedRef != null) try { secrets.removeServer(scope.server, importedRef) } catch (_: Exception) { }
                try { secrets.remove(scope, ref) } catch (_: Exception) { /* Unreferenced, never auto-discovered. */ }
                throw error
            }
            if (importedRef != null && oldTransport != null) try { secrets.removeServer(scope.server, oldTransport) } catch (_: Exception) { }
            previous?.session?.credential?.let { old ->
                try { secrets.remove(scope, old) } catch (_: Exception) { /* Unreferenced, never restorable. */ }
            }
        }
        account
    }
    suspend fun token(account: StoredAccount, now: Long, passwordOperation: Boolean = false): String = mutex.withLock {
        val current = load().accounts.find { it.scope == account.scope } ?: fail("authentication_required")
        if (current.session != account.session) fail("session_changed")
        val ref = current.session.credential ?: fail("authentication_required")
        if (!current.session.permits(now, passwordOperation)) fail("authentication_required")
        secrets.read(account.scope, ref)?.takeIf { it.isNotBlank() } ?: fail("authentication_required")
    }
    /** Persist a validated refresh only while it still belongs to the same saved grant. */
    suspend fun renewGrant(scope: AccountScope, reference: CredentialRef, expiresAt: Long, personalRoot: String?, presentation: ClientAccountPresentation? = null): Boolean = mutex.withLock {
        require(expiresAt > 0)
        val index = load()
        val account = index.accounts.find { it.scope == scope } ?: return@withLock false
        if (account.session.credential != reference) return@withLock false
        withContext(NonCancellable) {
            write(index.copy(accounts = index.accounts.map {
                if (it.scope == scope) it.copy(session = it.session.copy(expiresAtEpochMillis = expiresAt), personalRoot = personalRoot, presentation = presentation ?: it.presentation) else it
            }))
        }
        true
    }

    /** Restrict only this grant. A valid refresh cannot remove the restriction. */
    suspend fun restrictGrant(scope: AccountScope, reference: CredentialRef) = mutex.withLock {
        val index = load()
        val account = index.accounts.find { it.scope == scope } ?: return@withLock
        if (account.session.credential != reference || account.session.authorizationState == AuthorizationState.LOGIN_REQUIRED) return@withLock
        withContext(NonCancellable) {
            try {
                write(index.copy(accounts = index.accounts.map {
                    if (it.scope == scope) it.copy(session = it.session.copy(authorizationState = AuthorizationState.PASSWORD_CHANGE_REQUIRED)) else it
                }))
            } catch (error: Exception) {
                try { secrets.remove(scope, reference) } catch (_: Exception) { }
                throw error
            }
        }
    }

    /** Revoke only the failed grant; keep account selection and never erase a later login. */
    suspend fun invalidateGrant(scope: AccountScope, reference: CredentialRef) = mutex.withLock {
        val index = load()
        val account = index.accounts.find { it.scope == scope } ?: return@withLock
        if (account.session.credential != reference) return@withLock
        withContext(NonCancellable) {
            try {
                write(index.copy(accounts = index.accounts.map {
                    if (it.scope == scope) it.copy(session = it.session.copy(credential = null, expiresAtEpochMillis = null, authorizationState = AuthorizationState.LOGIN_REQUIRED)) else it
                }))
            } catch (error: Exception) {
                // If the index cannot be committed, make the referenced secret unrestorable.
                try { secrets.remove(scope, reference) } catch (_: Exception) { }
                throw error
            }
            secrets.remove(scope, reference)
        }
    }

    /** Unpublish authorization before removing the secret. Failed delete cannot restore a session. */
    suspend fun forgetGrant(scope: AccountScope) = mutex.withLock {
        val index = load()
        val account = index.accounts.find { it.scope == scope } ?: return@withLock
        withContext(NonCancellable) {
            write(index.copy(accounts = index.accounts.map { if (it.scope == scope) it.copy(session = it.session.copy(credential = null, expiresAtEpochMillis = null, authorizationState = AuthorizationState.LOGIN_REQUIRED)) else it },
                selected = index.selected.takeUnless { it == scope }))
            account.session.credential?.let { secrets.remove(scope, it) }
        }
    }

    private suspend fun removeUnreferenced(scope: AccountScope, ref: CredentialRef) {
        try { secrets.remove(scope, ref) } catch (_: Exception) { /* Unreferenced secrets are never enumerated. */ }
    }

    private suspend fun cacheAccount(index: Index, scope: AccountScope, grant: CredentialRef, now: Long): StoredAccount {
        val account = index.accounts.find { it.scope == scope } ?: fail("authentication_required")
        if (account.session.credential != grant) fail("session_changed")
        if (!account.session.permits(now)) fail("authentication_required")
        // An unsuccessful revocation write can leave an index whose login secret was already removed.
        if (secrets.read(scope, grant).isNullOrBlank()) fail("authentication_required")
        return account
    }

    private suspend fun readServerConnection(index: Index, server: ServerIdentity): TailcatMaterial? {
        val reference = index.connections[server.deviceId] ?: return null
        val raw = secrets.readServer(server, reference) ?: return null
        try {
            require(raw.length <= 16_384)
            val row = Json.parseToJsonElement(raw).jsonObject
            if (row.text("deviceId") != server.deviceId || row["userId"] != null) fail("identity_mismatch")
            return decodeTailcatMaterial(row)
        } catch (_: Exception) { fail("connection_cache_corrupt") }
    }

    /** Server authorization is independent of account existence, selection and login expiry. */
    suspend fun serverConnection(server: ServerIdentity): DiscoveredTailcatConnection? = mutex.withLock {
        readServerConnection(load(), server)?.let { DiscoveredTailcatConnection(server.deviceId, false, it) }
    }

    suspend fun tailcatConnection(scope: AccountScope, expectedGrant: CredentialRef?,
        ensureCurrent: () -> Unit): TailcatConnection? = mutex.withLock {
        currentCoroutineContext().ensureActive(); ensureCurrent()
        val index = load()
        val account = index.accounts.find { it.scope == scope } ?: fail("authentication_required")
        if (account.session.credential != expectedGrant) fail("session_changed")
        val material = readServerConnection(index, scope.server)
        currentCoroutineContext().ensureActive(); ensureCurrent()
        material?.forAccount(scope)
    }

    /** Called only with the NAS authenticated LAN response; never Cloud discovery. */
    suspend fun rememberTailcatConnection(scope: AccountScope, grant: CredentialRef, connection: TailcatConnection,
        now: Long, ensureCurrent: () -> Unit) = rememberTailcatConnection(scope, grant, connection, now, ensureCurrent, null)

    suspend fun rememberTailcatConnection(scope: AccountScope, grant: CredentialRef, connection: TailcatConnection,
        now: Long, ensureCurrent: () -> Unit, expectedRevision: Long?) = mutex.withLock {
        val caller = currentCoroutineContext()
        fun checkCurrent() { caller.ensureActive(); ensureCurrent() }
        checkCurrent()
        val index = load()
        cacheAccount(index, scope, grant, now)
        if (scope.server.deviceId in index.blocked || (expectedRevision != null && expectedRevision != (index.revisions[scope.server.deviceId] ?: 0))) fail("session_changed")
        if (connection.scope != scope) fail("identity_mismatch")
        val raw = connection.encodeForSecretStorage()
        decodeTailcatMaterial(Json.parseToJsonElement(raw).jsonObject)
        val ref = CredentialRef(freshReference())
        require(ref.value.isNotBlank() && ref !in index.connections.values && index.accounts.none { it.session.credential == ref })
        withContext(NonCancellable) {
            checkCurrent()
            try {
                secrets.putServer(scope.server, ref, raw)
                checkCurrent()
                write(index.copy(connections = index.connections + (scope.server.deviceId to ref), revisions = index.revisions + (scope.server.deviceId to ((index.revisions[scope.server.deviceId] ?: 0) + 1))))
                try { checkCurrent() } catch (error: Exception) { write(index); throw error }
            } catch (error: Exception) {
                try { secrets.removeServer(scope.server, ref) } catch (_: Exception) { }
                throw error
            }
            index.connections[scope.server.deviceId]?.let {
                try { secrets.removeServer(scope.server, it) } catch (_: Exception) { }
            }
        }
    }

    suspend fun connectionAcquisitionRevision(server: ServerIdentity): Long? = mutex.withLock {
        val index = load()
        if (server.deviceId in index.blocked) null else index.revisions[server.deviceId] ?: 0
    }
    /** Explicit local action permits acquisition after a local clear. NAS still authorizes. */
    suspend fun allowServerConnection(server: ServerIdentity, ensureCurrent: () -> Unit = {}) = mutex.withLock {
        val index = load()
        currentCoroutineContext().ensureActive()
        ensureCurrent()
        write(index.copy(blocked = index.blocked - server.deviceId, revisions = index.revisions + (server.deviceId to ((index.revisions[server.deviceId] ?: 0) + 1))))
    }

    /** Explicit local action; logout, connection failures and provider stop must not call it. */
    suspend fun clearServerConnection(server: ServerIdentity) = mutex.withLock {
        val index = load()
        val ref = index.connections[server.deviceId]
        withContext(NonCancellable) {
            write(index.copy(connections = index.connections - server.deviceId, blocked = index.blocked + server.deviceId, revisions = index.revisions + (server.deviceId to ((index.revisions[server.deviceId] ?: 0) + 1))))
            try { if (ref != null) secrets.removeServer(server, ref) } catch (_: Exception) { /* Unreferenced, not usable. */ }
        }
    }

    suspend fun forgetTailcatConnection(scope: AccountScope, grant: CredentialRef, ensureCurrent: () -> Unit) {
        ensureCurrent()
        if (find(scope)?.session?.credential != grant) fail("session_changed")
        clearServerConnection(scope.server)
    }
}
