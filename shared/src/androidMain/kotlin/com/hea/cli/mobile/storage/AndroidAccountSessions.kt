package com.hea.cli.mobile.storage

import android.content.Context
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

/** Android IO adapter; common owns account/session serialization and commit ordering. */
class AndroidAccountSessions(context: Context, private val credentials: AndroidCredentials) {
    private val servers = AndroidServerRegistry(context)
    private val path = File(context.noBackupFilesDir, "mobile-client/app/session-registry/accounts-v2.json")
    private val index = object : SessionIndexFile {
        override suspend fun read(): String? = withContext(Dispatchers.IO) {
            openAtomicReadOrNull(path)?.use {
                if (it.channel.size() > MAX_INDEX_BYTES) throw java.io.IOException("session_index_corrupt")
                it.bufferedReader().readText()
            }
        }
        override suspend fun replace(value: String) = withContext(Dispatchers.IO) {
            path.parentFile!!.mkdirs(); atomicWrite(path, value)
        }
    }
    private val secrets = object : CredentialStore {
        override suspend fun putServer(server: ServerIdentity, reference: CredentialRef, material: String) = credentials.putServerSecret(server, reference, material)
        override suspend fun readServer(server: ServerIdentity, reference: CredentialRef) = credentials.readServerSecret(server, reference)
        override suspend fun removeServer(server: ServerIdentity, reference: CredentialRef) = credentials.removeServerSecret(server, reference)
        override suspend fun put(scope: AccountScope, reference: CredentialRef, token: String) = credentials.putSecret(scope, reference, token)
        override suspend fun read(scope: AccountScope, reference: CredentialRef): String? = when (val result = credentials.read(scope, reference)) {
            is Outcome.Success -> result.value
            is Outcome.Failure -> if (result.reason == ProtocolFailure.Unauthenticated) null else fail("credential_unavailable")
        }
        override suspend fun remove(scope: AccountScope, reference: CredentialRef) = credentials.removeSecret(scope, reference)
    }
    internal val common = PersistentAccountSessions(index, secrets) { "grant-${UUID.randomUUID()}" }

    private suspend fun <T> operation(block: suspend () -> T): Outcome<T> = try {
        Outcome.Success(block())
    } catch (error: CancellationException) { throw error }
    catch (error: ClientException) { Outcome.Failure(when (error.code) {
        "authentication_required" -> ProtocolFailure.Unauthenticated
        "credential_unavailable" -> ProtocolFailure.Unavailable
        else -> ProtocolFailure.InvalidResponse(error.code)
    }) }
    catch (_: java.io.IOException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: java.security.GeneralSecurityException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: IllegalArgumentException) { Outcome.Failure(ProtocolFailure.InvalidInput) }

    val sessions: SessionStore = object : SessionStore {
        override suspend fun load(scope: AccountScope) = operation { common.find(scope)?.session }
        override suspend fun save(session: SavedSession) = operation { common.saveSession(session) }
        override suspend fun remove(scope: AccountScope) = operation { common.removeAccount(scope) }
    }
    /** Read common persisted presentation only; no credentials or second account store. */
    suspend fun presentations(): Outcome<Map<AccountScope, ClientAccountPresentation>> =
        operation { common.accounts().associate { it.scope to it.presentation } }
    val registry = Registry()
    inner class Registry internal constructor() : ScopeRegistry, ActiveAccountStore {
        override suspend fun selected() = operation { common.selected()?.scope }
        override suspend fun select(scope: AccountScope?) = operation { common.select(scope) }
        override suspend fun accounts(server: ServerIdentity) = operation { common.accounts().filter { it.scope.server == server }.map { it.session.account } }
        override suspend fun saveAccount(account: AccountRecord) = operation { common.saveIdentity(account) }
        override suspend fun removeAccount(scope: AccountScope) = operation { common.removeAccount(scope) }
        // Discovery/display information is not a second session authority.
        override suspend fun servers() = servers.servers()
        override suspend fun saveServer(server: ServerRecord) = servers.saveServer(server)
        internal suspend fun refreshServer(server: ServerRecord, current: () -> Boolean) = servers.saveServer(server, current)
        internal suspend fun forgetServer(server: ServerRecord) = servers.remove(server)
    }
    internal suspend fun remember(client: AuthenticatedClient, canCommit: () -> Boolean, connection: TailcatConnection? = null,
        captured: StoredAccount? = null): Outcome<SavedSession> =
        operation { require(connection == null || captured == null)
            (if (captured != null) common.rememberReauthenticated(client, captured, canCommit)
            else if (connection == null) common.remember(client, canCommit)
            else common.rememberWithConnection(client, connection, canCommit)).session }
    suspend fun commitSelection(session: SavedSession) = operation { common.saveSession(session, select = true) }
    suspend fun forgetGrant(scope: AccountScope) = operation { common.forgetGrant(scope); Unit }
    suspend fun invalidateGrant(scope: AccountScope, reference: CredentialRef) = operation { common.invalidateGrant(scope, reference); Unit }
    suspend fun restrictGrant(scope: AccountScope, reference: CredentialRef) = operation { common.restrictGrant(scope, reference); Unit }
    private companion object { const val MAX_INDEX_BYTES = 1_048_576L }
}
