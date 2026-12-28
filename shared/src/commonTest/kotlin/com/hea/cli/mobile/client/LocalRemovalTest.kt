package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.miniapp.releaseLocalBindings
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.RemotePath
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class LocalRemovalTest {
    private val device = ServerIdentity("nas-one")
    private val peer = ServerIdentity("nas-two")
    private val record = ServerRecord(device, "service", "device")
    private val other = ServerRecord(peer, "service", "device")
    private val registry = mutableMapOf(device to record, peer to other)
    private var index: String? = null
    private val file = object : SessionIndexFile {
        override suspend fun read() = index
        override suspend fun replace(value: String) { index = value }
    }
    private val tokens = mutableMapOf<Pair<AccountScope,CredentialRef>, String>()
    private val connections = mutableMapOf<Pair<ServerIdentity,CredentialRef>,String>()
    private val secrets = object : CredentialStore {
        override suspend fun put(scope: AccountScope, reference: CredentialRef, token: String) { tokens[scope to reference] = token }
        override suspend fun read(scope: AccountScope, reference: CredentialRef) = tokens[scope to reference]
        override suspend fun remove(scope: AccountScope, reference: CredentialRef) { tokens.remove(scope to reference) }
        override suspend fun putServer(server: ServerIdentity, reference: CredentialRef, material: String) { connections[server to reference] = material }
        override suspend fun readServer(server: ServerIdentity, reference: CredentialRef) = connections[server to reference]
        override suspend fun removeServer(server: ServerIdentity, reference: CredentialRef) { connections.remove(server to reference) }
    }
    private var serial = 0
    private fun reopen() = PersistentAccountSessions(file, secrets) { "grant-${++serial}" }
    private val sessions = reopen()
    private val stopped = mutableListOf<AccountScope>()
    private val contents = mutableSetOf<AccountScope>()
    private val erasedServers = mutableListOf<ServerIdentity>()
    private var failure: AccountScope? = null
    private var failUnlist = false
    private var inspect: (AccountScope) -> LocalRemovalIssue? = { null }
    private var review: (AccountScope) -> LocalRemovalReview = { LocalRemovalReview(issue = inspect(it)) }
    private var disconnect: suspend (StoredAccount) -> Unit = {}
    private var failRelease = false
    private val removal = LocalRemoval(sessions, { registry[it] }, { review(it) }, { stopped.add(it) }, {
        check(it != failure)
        contents.remove(it)
    }, { erasedServers.add(it) }, {
        check(!failUnlist)
        registry.remove(it.identity)
    }, disconnectSync = { old, _ -> disconnect(old) }, releaseBindings = { _, _ -> check(!failRelease) })
    private suspend fun add(user: String = "123456", server: ServerIdentity = device): StoredAccount {
        val id = server.deviceId
        val row = sessions.remember(AuthenticatedClient(
            ClientSession(id, user, "same", ClientEndpoint("http://192.168.2.3:39090", true, id), "local", false),
            "token-$id-$user", 1000, personalRoot = "/spaces/$user/files",
            server = ClientServerInfo(id, "device", "flashnas", "4.0.0", null, accessName = "service"),
        ))
        contents += row.scope
        return row
    }

    @Test fun forgottenServerDropsOnlyItsOwnCloudAddressAndInvalidatesItsRequests() {
        val endpoint = RuntimeCloudEndpoint()
        endpoint.accept(ClientServerInfo(device.deviceId, "device", "flashnas", "4", null, "https://server.invalid"))
        val before = endpoint.capture("https://app.invalid")
        endpoint.forget(peer.deviceId)
        before.checkCurrent()
        assertEquals("https://server.invalid", endpoint.resolve(""))
        endpoint.forget(device.deviceId)
        assertFails { before.checkCurrent() }
        assertEquals("https://app.invalid", endpoint.resolve("https://app.invalid"))
        assertFalse(endpoint.capture("").serverCloudConfigured)
    }

    @Test fun lateConnectionConsentCannotRecreateADataRowAfterForget() = runTest {
        val original = add()
        sessions.allowServerConnection(peer)
        val oldGrant = original.session.credential
        assertEquals(device, removal.confirm(removal.plan(device, null)).forgotten)
        suspend fun stale() {
            assertFailsWith<CancellationException> {
                sessions.allowServerConnection(device) { throw CancellationException("session_closed") }
            }
            assertEquals(0L, reopen().connectionAcquisitionRevision(device))
            assertEquals(1L, reopen().connectionAcquisitionRevision(peer))
        }
        stale()
        assertFalse(requireNotNull(index).contains(device.deviceId))
        val again = add()
        assertNotEquals(oldGrant, again.session.credential)
        stale()
        assertEquals(again, reopen().find(original.scope))
    }

    @Test fun cancelledPlanHasNoSideEffectsAndIncludesUnloadedAccounts() = runTest {
        val a = add(); val b = add("654321"); add(server = peer)
        val old = index
        val plan = removal.plan(device, null)
        assertEquals(setOf(a.scope, b.scope), plan.accounts.map { it.scope }.toSet())
        assertEquals(old, index); assertTrue(stopped.isEmpty()); assertEquals(3, tokens.size)
        assertEquals(3, contents.size); assertEquals(2, registry.size)
    }

    @Test fun singleAccountRetainsDeviceAndOtherIdentitiesAcrossRestart() = runTest {
        val a = add(); val b = add("654321"); val p = add(server = peer)
        val selected = sessions.selected()
        val first = removal.confirm(removal.plan(device, a.scope))
        assertNull(first.problem); assertNull(first.forgotten)
        assertEquals(setOf(a.scope), first.removed)
        assertEquals(selected, reopen().selected())
        assertEquals(setOf(b.scope, p.scope), contents)
        assertEquals(setOf(b.scope, p.scope), tokens.keys.map { it.first }.toSet())
        assertTrue(removal.confirm(removal.plan(device, b.scope)).problem == null)
        assertEquals(record, registry[device]); assertEquals("service", reopen().accessName(device))
        assertEquals(listOf(p.scope), reopen().accounts().map { it.scope })
        val empty = removal.plan(device, null)
        assertTrue(empty.accounts.isEmpty()); assertEquals(device, removal.confirm(empty).forgotten)
        assertNull(registry[device]); assertNull(reopen().accessName(device))
        assertEquals(listOf(device), erasedServers); assertEquals(other, registry[peer])
    }

    @Test fun wholeDevicePurgesCardsAccessRevisionAndSelectedWithoutFallback() = runTest {
        val p = add(server = peer); val a = add(); val b = add("654321")
        sessions.clearServerConnection(device)
        sessions.rememberCard(a.scope, buildJsonObject {
            put("deviceId", device.deviceId); put("name", "old name"); put("revision", 2)
            put("endpoints", JsonArray(emptyList())); put("manualAddresses", JsonArray(emptyList()))
        }) {}
        val result = removal.confirm(removal.plan(device, null))
        assertNull(result.problem); assertEquals(setOf(a.scope,b.scope), result.removed)
        val reopened = reopen()
        assertNull(reopened.selected()); assertEquals(listOf(p.scope), reopened.accounts().map { it.scope })
        assertEquals(setOf(p.scope), contents); assertNull(registry[device])
        assertFalse(requireNotNull(index).contains(device.deviceId))
        assertEquals(0L, reopened.connectionAcquisitionRevision(device))
        assertNull(reopened.accessName(device)); assertEquals("service", reopened.accessName(peer))
        assertEquals("token-nas-two-123456", reopened.token(p, 1))
    }

    @Test fun lateRefreshAndReauthenticationCannotReviveOrModifyReaddedScope() = runTest {
        val old = add(); val stale = removal.plan(device, null)
        assertNull(removal.confirm(stale).problem)
        assertFalse(sessions.renewGrant(old.scope, old.session.credential!!, 5000, null))
        assertFailsWith<ClientException> { sessions.rememberVerifiedServer(old.scope, old.session.credential!!, endpoint = old.endpoint) {} }
        assertTrue(reopen().accounts().isEmpty())
        registry[device] = record
        val fresh = add()
        assertNotEquals(fresh.session.credential, old.session.credential)
        assertFalse(sessions.renewGrant(old.scope, old.session.credential!!, 5000, null))
        assertEquals(LocalRemovalIssue.CHANGED, removal.confirm(stale).problem)
        assertEquals(fresh.session, reopen().selected()?.session)
        assertEquals(listOf(old.scope), stopped)
    }

    @Test fun confirmationDoesNotExpandToNewAccountsOrNewCredentials() = runTest {
        val first = add()
        val all = removal.plan(device, null); val one = removal.plan(device, first.scope)
        add("654321")
        assertEquals(LocalRemovalIssue.CHANGED, removal.confirm(all).problem)
        add()
        assertEquals(LocalRemovalIssue.CHANGED, removal.confirm(one).problem)
        assertTrue(stopped.isEmpty()); assertEquals(2, contents.size)
        assertEquals(2, tokens.size)
    }

    @Test fun riskOnAnyMemberStopsWholeBatchBeforeWritesAndLateStagingIsRechecked() = runTest {
        val a = add(); val b = add("654321")
        val plan = removal.plan(device, null); val before = index
        inspect = { if (it == b.scope) LocalRemovalIssue.UNCOMMITTED_FILES else null }
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, removal.confirm(plan).problem)
        assertEquals(before, index); assertTrue(stopped.isEmpty())
        inspect = { if (it in stopped) LocalRemovalIssue.UNCOMMITTED_FILES else null }
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, removal.confirm(plan).problem)
        assertEquals(setOf(a.scope,b.scope), contents); assertEquals(2, tokens.size)
    }

    @Test fun partialFailureKeepsRetryableLoginRequiredRow() = runTest {
        val a = add(); val b = add("654321")
        failure = b.scope
        val result = removal.confirm(removal.plan(device, null))
        assertEquals(LocalRemovalIssue.INCOMPLETE, result.problem); assertEquals(setOf(a.scope), result.removed)
        assertEquals(record, registry[device]); assertEquals(setOf(b.scope), contents)
        val failed = reopen().accounts().single()
        assertEquals(b.scope, failed.scope); assertNull(failed.session.credential)
        assertNull(reopen().selected()); assertTrue(tokens.isEmpty())
        failure = null; failUnlist = true
        assertEquals(LocalRemovalIssue.INCOMPLETE, removal.confirm(removal.plan(device, null)).problem)
        assertEquals(record, registry[device]); assertTrue(reopen().accounts().isEmpty())
        failUnlist = false
        assertEquals(device, removal.confirm(removal.plan(device, null)).forgotten)
        assertNull(registry[device])
    }

    @Test fun pendingUploadsAndUnmatchedOriginalsSurviveEvenWithCancelledOrMissingRows() {
        val scope = AccountScope(device, "123456")
        fun guard(state: TaskState) = LocalRemovalFiles(scope).also {
            it.accept(TaskRecord(TaskRef(scope, "1"), TaskRequest(scope,
                TaskPayload.Upload(ContentRef("source"), RemotePath("folder"), "file.txt"), "transfer"), state, 1))
        }
        for (state in TaskState.entries - setOf(TaskState.SUCCEEDED, TaskState.CANCELLED))
            assertTrue(guard(state).atRisk(emptySequence(), false), state.name)
        assertTrue(guard(TaskState.CANCELLED).atRisk(sequenceOf("source"), false))
        assertTrue(LocalRemovalFiles(scope).atRisk(sequenceOf("only-recording"), false))
        assertTrue(guard(TaskState.SUCCEEDED).atRisk(sequenceOf("different"), false))
        assertTrue(guard(TaskState.SUCCEEDED).atRisk(emptySequence(), true))
        assertFalse(guard(TaskState.SUCCEEDED).atRisk(sequenceOf("source"), false))
    }

    private fun pending(scope: AccountScope, rev: Long = 1) = RemovalTask(
        TaskRef(scope, "private-task"), rev, TaskState.WAITING_AUTHENTICATION, RemovalTaskKind.BACKUP,
        listOf("content://external/source"))

    @Test fun externalOriginalRequiresSeparateConsentAndNeverRequiresRemoteLogin() = runTest {
        val a = add()
        review = { LocalRemovalReview(tasks = setOf(pending(it))) }
        val plan = removal.plan(device, a.scope)
        assertEquals("task_consent", plan.reviewCode())
        assertEquals(mapOf("backups" to 1), plan.counts.single().diagnostics())
        assertTrue(plan.canRemove && plan.needsTaskConsent)
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, removal.confirm(plan).problem)
        assertTrue(stopped.isEmpty())
        assertNull(removal.confirm(plan, stopPending = true).problem)
        assertTrue(contents.isEmpty())
    }

    @Test fun aNewTaskOrAChangedRevisionInvalidatesStopConsent() = runTest {
        val a = add()
        var rev = 1L
        review = { LocalRemovalReview(tasks = setOf(pending(it, rev))) }
        val plan = removal.plan(device, null)
        rev++
        assertEquals(LocalRemovalIssue.CHANGED, removal.confirm(plan, stopPending = true).problem)
        assertTrue(stopped.isEmpty())
        assertEquals(a, reopen().find(a.scope))
    }

    @Test fun incompleteReadAndUnverifiedSourceNeverAuthorizeErasure() = runTest {
        add(); val b = add("987654")
        for (issue in listOf(LocalRemovalIssue.READ_FAILED, LocalRemovalIssue.SOURCE_UNAVAILABLE)) {
            review = {
                if (it == b.scope && issue == LocalRemovalIssue.READ_FAILED) error("unreadable")
                LocalRemovalReview(issue = issue.takeIf { _ -> it == b.scope })
            }
            val plan = removal.plan(device, null)
            assertFalse(plan.canRemove)
            assertEquals(issue, removal.confirm(plan, true).problem)
        }
        assertEquals(2, contents.size)
        assertTrue(stopped.isEmpty())
    }

    @Test fun aPrivateCopyIsNotConsentAndOnlyFreshCheckedCopiesCanBeRemoved() = runTest {
        val a = add(); val b = add("987654")
        var saved: String? = null
        val source = LocalOriginal("opaque", LocalOriginalKind.OFFLINE, 1, 2, "private-name")
        review = { if (it == b.scope) LocalRemovalReview(originals = setOf(source.copy(verifiedCopy = saved)))
            else LocalRemovalReview() }
        val first = removal.plan(device, null)
        assertEquals("save_required", first.reviewCode())
        assertEquals(mapOf("offline_files" to 1), first.counts.single { it.scope == b.scope }.diagnostics())
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, removal.confirm(first, true).problem)
        saved = "content://independent/unique"
        assertEquals(LocalRemovalIssue.CHANGED, removal.confirm(first, true).problem)
        val second = removal.plan(device, null)
        assertTrue(second.canRemove)
        assertEquals(1, second.counts.sumOf { it.saved })
        assertTrue(stopped.isEmpty())
        saved = null
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, removal.confirm(second).problem)
        assertEquals(setOf(a.scope, b.scope), contents)
    }

    @Test fun riskInLastAccountAfterDrainingStopsErasureOfEveryAccount() = runTest {
        val a = add(); val b = add("987654")
        review = { if (it == b.scope && stopped.size == 2) LocalRemovalReview(tasks = setOf(pending(it)))
            else LocalRemovalReview() }
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, removal.confirm(removal.plan(device, null)).problem)
        assertEquals(setOf(a.scope, b.scope), contents)
        assertEquals(2, reopen().accounts().size)
        assertEquals(2, tokens.size)
    }

    @Test fun onlyRebuildableAlbumRescansAreSafeToStop() {
        val scope = AccountScope(device, "123456")
        fun review(rev: String): LocalRemovalReview {
            val guard = LocalRemovalFiles(scope)
            guard.accept(TaskRecord(TaskRef(scope, "1"), TaskRequest(scope,
                TaskPayload.AlbumMetadataBackup("policy", "album", rev), "album"), TaskState.FAILED, 2))
            return LocalRemovalReview(tasks = guard.pending)
        }
        assertNull(review("rescan").blocker(true))
        assertEquals(LocalRemovalIssue.UNCOMMITTED_FILES, review("rescan").blocker(false))
        assertEquals(LocalRemovalIssue.SOURCE_UNAVAILABLE, review("edit").blocker(true))
    }

    @Test fun lockedEngineKeepsTheSameLoginForRetry() = runTest {
        val owner = add()
        failRelease = true
        val first = removal.confirm(removal.plan(device, owner.scope))
        assertEquals(LocalRemovalIssue.INCOMPLETE, first.problem)
        assertEquals(owner, reopen().find(owner.scope))
        assertEquals(setOf(owner.scope), contents)
        failRelease = false
        assertEquals(setOf(owner.scope), removal.confirm(removal.plan(device, owner.scope)).removed)
    }

    @Test fun unconfirmedDisconnectKeepsAccountAndLoginAndRequiresFreshConsent() = runTest {
        val owner = add()
        val another = add(server = peer)
        val link = com.hea.cli.mobile.miniapp.RemovalSyncLink("folder", "phone", "server", 3)
        review = { LocalRemovalReview(syncLinks = setOf(link)) }
        var attempts = 0
        disconnect = {
            assertEquals(owner, it)
            assertTrue(owner.scope in stopped)
            assertEquals(owner, reopen().find(owner.scope))
            if (++attempts == 1) error("offline")
        }
        val plan = removal.plan(device, owner.scope)
        assertTrue(plan.disconnectsSync(owner.scope))
        assertEquals(0, attempts)
        assertEquals(LocalRemovalIssue.SYNC_DISCONNECT, removal.confirm(plan).problem)
        assertEquals(owner, reopen().find(owner.scope))
        assertEquals(setOf(owner.scope, another.scope), contents)
        assertNull(removal.confirm(removal.plan(device, owner.scope)).problem)
        assertEquals(2, attempts)
        assertEquals(setOf(another.scope), contents)
        assertEquals(another, reopen().find(another.scope))
    }

    @Test fun changedSharedMembershipCancelsOldConsentBeforeAnythingIsStopped() = runTest {
        val owner = add()
        val other = add(server = peer)
        review = { LocalRemovalReview(syncBindings = "original set") }
        val consent = removal.plan(device, owner.scope)
        assertTrue(consent.canRemove)
        review = { LocalRemovalReview(syncBindings = "changed set") }
        assertEquals(LocalRemovalIssue.CHANGED, removal.confirm(consent).problem)
        assertTrue(stopped.isEmpty())
        assertEquals(setOf(owner.scope, other.scope), contents)
        assertEquals(owner, reopen().find(owner.scope))
        val result = removal.confirm(removal.plan(device, owner.scope))
        assertNull(result.problem)
        assertEquals(setOf(owner.scope), result.removed)
        assertEquals(other, reopen().find(other.scope))
    }

    @Test fun guestReleasePreservesAnchorAndUnknownOwnersAndRefusesBusyAnchor() {
        val a = AccountScope(device, "123456"); val b = AccountScope(peer, "123456")
        fun member(scope: AccountScope) = buildJsonObject {
            put("device", scope.server.deviceId); put("user", scope.userId); put("grant", "old")
        }
        val rows = buildJsonObject {
            put("a-1", buildJsonObject {
                put("anchor","a-1"); put("folderId","1")
                put("members", buildJsonObject { put("a-1",member(a)); put("b-1",member(b)) })
            })
            put("b-2",buildJsonObject { put("folderId","2") })
            put("b-3",buildJsonObject { put("path","external") })
            put("other", buildJsonObject { put("path","other") })
        }
        assertNull(releaseLocalBindings(rows, a, setOf("1")) { "a-$it" })
        val remaining = assertNotNull(releaseLocalBindings(rows, b, setOf("3")) { "b-$it" })
        assertEquals(setOf("a-1", "other"), remaining.keys)
        assertEquals(setOf("a-1"), remaining.getValue("a-1").jsonObject.getValue("members").jsonObject.keys)
        assertEquals(rows["other"], remaining["other"])
        assertEquals(setOf("other"), releaseLocalBindings(remaining, a, setOf("1")) { "a-$it" }?.keys)
    }

    @Test fun delayedDirectorySnapshotAndFailedRereadCannotRepublishRemovedRow() = runTest {
        val account = add().session.account
        val rows = listOf(KnownComputer(record, listOf(account)), KnownComputer(other, emptyList()))
        var reads = 0
        val holding = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val directory = SavedComputerDirectory(this, {
            when (++reads) {
                1 -> rows
                2 -> withContext(NonCancellable) { started.complete(Unit); holding.await(); rows }
                else -> error("directory unavailable")
            }
        }, { mapOf(account.scope to ClientAccountPresentation()) })
        directory.refresh(); yield()
        directory.refresh(); started.await()
        directory.afterRemoval(LocalRemovalResult(setOf(account.scope), device, emptySet(), null))
        holding.complete(Unit); yield()
        assertEquals(listOf(other), directory.state.value.computers.map { it.server })
        assertTrue(directory.state.value.presentations.isEmpty())
        assertTrue(directory.state.value.failed)
    }

    @Test fun callbacksFromOldAuthorizationCannotRejectOrResumeFreshLogin() = runTest {
        val gate = AccountAuthorization { 1L }; val scope = AccountScope(device, "123456")
        val previous = gate.activate(scope, "first")
        gate.forget(scope)
        assertNull(gate.states.value[scope])
        assertFailsWith<AuthorizationRequired> { gate.requireAccess(previous) }
        val next = gate.activate(scope, "second")
        assertFalse(gate.reject(previous))
        assertEquals(next, gate.states.value[scope]); gate.requireAccess(next)
    }
}
