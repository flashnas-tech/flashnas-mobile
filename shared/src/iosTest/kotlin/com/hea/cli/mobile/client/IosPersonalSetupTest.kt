package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** IOS-FN-08. The shared write stages may only see a read accepted by the same iOS account. */
class IosPersonalSetupTest {
    private val scope = AccountScope(ServerIdentity("server-a"), "user-a")
    private val generation = "session-a"
    private val target = PersonalSetupTarget.Existing("/Volumes/家庭/100%20 ")

    private fun response(device: String = scope.server.deviceId, user: String = scope.userId,
                         needChangePassword: Boolean = false, root: String? = target.root) = fields(
        "session" to fields("expiresAt" to 9999999999999L),
        "context" to fields(
            "server" to fields("deviceId" to device),
            "user" to fields("userId" to user, "needChangePassword" to needChangePassword, "nickname" to "Alice"),
            "personalRoot" to root,
        ),
    )

    @Test fun onlyVerifiedDisplayChangesMayContinueAnExistingSetup() {
        val original = ClientSession("server-a", "user-a", "owner",
            ClientEndpoint("http://127.0.0.1", true, "server-a"), generation, offline = false)
        val refreshed = original.copy(presentation = ClientAccountPresentation("Alice", "Home"))
        assertTrue(original.sameSetupSession(refreshed))
        for (changed in listOf(
            refreshed.copy(deviceId = "server-b"),
            refreshed.copy(userId = "user-b"),
            refreshed.copy(userName = "another"),
            refreshed.copy(generation = "session-b"),
            refreshed.copy(candidate = original.candidate.copy(address = "http://127.0.0.2")),
            refreshed.copy(offline = true),
            refreshed.copy(passwordChangeRequired = true),
        )) assertFalse(original.sameSetupSession(changed))
    }

    @Test fun validatedContextIsReturnedOnlyAfterTheGrantIsAccepted() = runTest {
        val events = mutableListOf<String>()
        val result = response()
        val api = ServerAccountApi { method, _, replay ->
            assertEquals(ReplaySafety.READ_ONLY, replay)
            assertEquals(ServerContract.REFRESH_SESSION, method)
            events += "read"
            result
        }
        val context = readIosSetupContext({ events += "guard" }, { api.verifiedSession(scope) }) {
            assertEquals(result, it)
            events += "accepted"
        }
        assertEquals(listOf("guard", "read", "guard", "accepted", "guard"), events)
        assertEquals(result.obj("context"), context)
    }

    @Test fun differentAccountAndPasswordChangeNeverReachGrantStorage() = runTest {
        for ((result, code) in listOf(
            response(device = "server-b") to "identity_mismatch",
            response(user = "user-b") to "identity_mismatch",
            response(needChangePassword = true) to "password_change_required",
        )) {
            val api = ServerAccountApi { _, _, _ -> result }
            val failure = assertFailsWith<ClientException> {
                readIosSetupContext({}, { api.verifiedSession(scope) }) { error("unexpected accept") }
            }
            assertEquals(code, failure.code)
        }
    }

    @Test fun staleSessionCannotStartReading() = runTest {
        assertFailsWith<CancellationException> {
            readIosSetupContext({ throw CancellationException("session_changed") },
                { error("unexpected read") }, { error("unexpected accept") })
        }
    }

    @Test fun switchDuringVerificationRejectsTheStaleResponse() = runTest {
        var current = true
        assertFailsWith<CancellationException> {
            readIosSetupContext({ if (!current) throw CancellationException("session_changed") },
                { current = false; response() }, { error("unexpected accept") })
        }
    }

    @Test fun switchDuringGrantStorageCannotMarkNewAccountReady() = runTest {
        var current = true
        assertFailsWith<CancellationException> {
            readIosSetupContext({ if (!current) throw CancellationException("session_changed") },
                { response() }, { current = false })
        }
    }

    @Test fun confirmedWritesAreNotRepeatedWhenSavingTheVerifiedGrantFails() = runTest {
        val setup = PersonalSetupProgress()
        val calls = mutableListOf<String>()
        var canSave = false
        val api = ServerAccountApi { method, params, replay ->
            calls += method
            if (method == ServerContract.REFRESH_SESSION) {
                assertEquals(ReplaySafety.READ_ONLY, replay)
                response()
            } else {
                assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
                if (method == ServerContract.CONFIGURE_PERSONAL_SPACE) {
                    assertEquals(fields("existingRoot" to target.root), params)
                }
                fields()
            }
        }
        suspend fun complete() = setup.complete(scope, generation, api, target, "Alice") {
            readIosSetupContext({}, { api.verifiedSession(scope) }, { if (!canSave) fail("storage_failed") })
        }
        assertFailsWith<ClientException> { complete() }
        assertTrue(setup.awaitingRefresh(scope, generation))
        assertFalse(setup.awaitingRefresh(scope, "session-b"))
        assertEquals(target, setup.lockedTarget(scope, generation))
        canSave = true
        complete()
        assertEquals(listOf(ServerContract.UPDATE_PROFILE, ServerContract.CONFIGURE_PERSONAL_SPACE,
            ServerContract.REFRESH_SESSION, ServerContract.REFRESH_SESSION), calls)
        assertFalse(setup.awaitingRefresh(scope, generation))
    }

    @Test fun lostFolderReceiptUsesTheVerifiedRootAndDoesNotWriteAgain() = runTest {
        val setup = PersonalSetupProgress()
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, _, _ ->
            calls += method
            when (method) {
                ServerContract.CONFIGURE_PERSONAL_SPACE -> fail("network_failed")
                ServerContract.REFRESH_SESSION -> response()
                else -> error(method)
            }
        }
        var accepted: JsonObject? = null
        setup.complete(scope, generation, api, target, null) {
            readIosSetupContext({}, { api.verifiedSession(scope) }, { accepted = it })
        }
        assertEquals(response(), accepted)
        assertEquals(listOf(ServerContract.CONFIGURE_PERSONAL_SPACE, ServerContract.REFRESH_SESSION), calls)
        assertFalse(setup.awaitingRefresh(scope, generation))
    }
}
