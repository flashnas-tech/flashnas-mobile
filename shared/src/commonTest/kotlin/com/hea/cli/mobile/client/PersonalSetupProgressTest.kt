package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PersonalSetupProgressTest {
    private val scope = AccountScope(ServerIdentity("server-a"), "owner")
    private val target = PersonalSetupTarget.Existing("/Volumes/数据 %20 ")
    private fun context(root: String? = null, nickname: String = "Ada", who: AccountScope = scope) = fields(
        "server" to fields("deviceId" to who.server.deviceId),
        "user" to fields("userId" to who.userId, "nickname" to nickname),
        "personalRoot" to root,
    )

    @Test fun confirmedWritesAndLostReadsOnlyRefreshTheSameSession() = runTest {
        val setup = PersonalSetupProgress()
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, _, replay ->
            assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
            calls += method
            fields()
        }
        assertFailsWith<ClientException> {
            setup.complete(scope, "one", api, target, " Ada ") { fail("network_failed") }
        }
        assertTrue(setup.awaitingRefresh(scope, "one"))
        assertEquals(target, setup.lockedTarget(scope, "one"))
        assertNull(setup.lockedTarget(scope, "two"))
        assertNull(setup.lockedTarget(scope.copy(userId = "other"), "one"))
        assertNull(setup.lockedTarget(scope.copy(server = ServerIdentity("server-b")), "one"))
        assertFailsWith<ClientException> { setup.complete(scope, "one", api, target, null) { context() } }
        assertTrue(setup.awaitingRefresh(scope, "one"))
        setup.complete(scope, "one", api, target, null) { context(target.root) }
        assertNull(setup.lockedTarget(scope, "one"))
        assertEquals(listOf(ServerContract.UPDATE_PROFILE, ServerContract.CONFIGURE_PERSONAL_SPACE), calls)
    }

    @Test fun lostDirectoryReplyCannotRebindOrReplayTheNickname() = runTest {
        val setup = PersonalSetupProgress()
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, params, _ ->
            calls += method
            if (method == ServerContract.CONFIGURE_PERSONAL_SPACE) {
                assertEquals(fields("existingRoot" to target.root), params)
                if (calls.size == 2) fail("network_failed")
            }
            fields()
        }
        assertFailsWith<ClientException> {
            setup.complete(scope, "one", api, target, "Ada") { fail("network_failed") }
        }
        assertTrue(setup.awaitingRefresh(scope, "one"))
        assertFailsWith<ClientException> { setup.complete(scope, "one", api, target, "Ada") { context() } }
        assertTrue(setup.awaitingRefresh(scope, "one"))
        assertEquals(target, setup.lockedTarget(scope, "one"))
        for (other in listOf(PersonalSetupTarget.Existing(target.root.trim()), PersonalSetupTarget.Create(target.root, "name"))) {
            assertFailsWith<ClientException> { setup.complete(scope, "one", api, other, "Ada") { error("wrong target") } }
        }
        assertEquals(2, calls.size)
        setup.complete(scope, "one", api, target, "Ada") { context(target.root) }
        assertEquals(listOf(ServerContract.UPDATE_PROFILE, ServerContract.CONFIGURE_PERSONAL_SPACE), calls)
    }

    @Test fun lostNicknameReplyIsCheckedBeforeAnyDirectoryIsSent() = runTest {
        for (matches in listOf(true, false)) {
            val setup = PersonalSetupProgress()
            val calls = mutableListOf<String>()
            val api = ServerAccountApi { method, _, _ -> calls += method; fail("network_failed") }
            val work: suspend () -> Unit = {
                setup.complete(scope, "one", api, PersonalSetupTarget.Create("/parent", "user"), "Ada") {
                    calls += "read"
                    if (calls.size == 2) context(nickname = if (matches) "Ada" else "previous") else context("/parent/user")
                }
            }
            if (matches) work() else assertFailsWith<ClientException> { work() }
            val afterName = if (matches) listOf(ServerContract.CONFIGURE_PERSONAL_SPACE, "read") else emptyList()
            assertEquals(listOf(ServerContract.UPDATE_PROFILE, "read") + afterName, calls)
        }
    }

    @Test fun duplicateAndLateSubmissionsCannotAdvanceOrClearAnotherSession() = runTest {
        val setup = PersonalSetupProgress()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, _, _ ->
            calls += method
            started.complete(Unit)
            release.await()
            fields()
        }
        val first = async { setup.complete(scope, "one", api, target, "Ada") { error("stale read") } }
        started.await()
        val duplicate = assertFailsWith<ClientException> {
            setup.complete(scope, "one", api, target, "Ada") { error("duplicate read") }
        }
        assertEquals("busy", duplicate.code)
        setup.clear()
        val next = PersonalSetupTarget.Create("/new", "bob")
        assertFailsWith<ClientException> {
            setup.complete(scope, "two", ServerAccountApi { _, _, _ -> fields() }, next, null) { fail("network_failed") }
        }
        release.complete(Unit)
        assertFailsWith<CancellationException> { first.await() }
        assertEquals(listOf(ServerContract.UPDATE_PROFILE), calls)
        assertEquals(next, setup.lockedTarget(scope, "two"))
        assertTrue(setup.awaitingRefresh(scope, "two"))
    }

    @Test fun cancellationAndMismatchedReadCannotFinishOrWriteForAnotherIdentity() = runTest {
        val setup = PersonalSetupProgress()
        val api = ServerAccountApi { _, _, _ -> throw CancellationException("session_changed") }
        assertFailsWith<CancellationException> {
            setup.complete(scope, "one", api, target, null) { error("cancelled session") }
        }
        val error = assertFailsWith<ClientException> {
            setup.complete(scope, "one", api, target, null) { context(target.root, who = scope.copy(userId = "other")) }
        }
        assertEquals("identity_mismatch", error.code)
        assertTrue(setup.awaitingRefresh(scope, "one"))
        setup.complete(scope, "two", ServerAccountApi { _, _, _ -> fields() }, target, null) { context(target.root) }
        assertNull(setup.lockedTarget(scope, "one"))
    }
}
