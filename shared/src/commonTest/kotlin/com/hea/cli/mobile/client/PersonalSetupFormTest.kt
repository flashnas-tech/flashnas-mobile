package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class PersonalSetupFormTest {
    private val owner = AccountScope(ServerIdentity("computer"), "first")
    private val reserved = PersonalSpaceSuggestion.Reserved("/home/pi", "photos")
    private val approved = PersonalSetupLocation("/home/pi", "photos")
    private val wrong = approved.copy(name = "demo")
    private val create = ServerContract.CONFIGURE_PERSONAL_SPACE
    private val browse = ServerContract.BROWSE_DIRECTORIES
    private val refresh = ServerContract.REFRESH_SESSION
    private val hintRequest = fields("path" to null, "offset" to 0, "includePersonalSpaceSuggestion" to true)
    private val denial = fields("code" to "PERMISSION_DENIED", "canReselectPersonalSpace" to true)
    private fun hint(parent: Any? = approved.parent, name: Any? = approved.name) =
        fields("personalSpaceSuggestion" to fields("status" to "reserved", "parentRoot" to parent, "directoryName" to name))
    private fun context(root: Any? = null, scope: AccountScope = owner, role: String = "admin", auth: String = "authenticated") =
        fields("personalRoot" to root, "authentication" to fields("state" to auth),
            "server" to fields("deviceId" to scope.server.deviceId),
            "user" to fields("userId" to scope.userId, "role" to role, "needChangePassword" to false, "nickname" to "Ada"))

    private fun PersonalSetupProgress.page(edited: PersonalSetupLocation? = null, hint: PersonalSpaceSuggestion? = reserved) =
        PersonalSetupFormState("demo", edited, hint, status(owner, "one"))

    private suspend fun PersonalSetupProgress.click(form: PersonalSetupFormState, api: ServerAccountApi, nickname: String? = null) {
        assertTrue(form.canContinue)
        val value = form.location
        val target = if (value.existing) PersonalSetupTarget.Existing(value.parent)
            else PersonalSetupTarget.Create(value.parent, value.name)
        complete(owner, "one", api, target, nickname, refreshOnly = form.refreshOnly) { api.verifiedSession(owner).obj("context") }
    }

    @Test fun firstPageUsesReservedNameAndWaitsForExplicitConfirmation() = runTest {
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, params, safety ->
            calls += method
            assertEquals(if (method == create) ReplaySafety.NON_REPLAYABLE else ReplaySafety.READ_ONLY, safety)
            when (method) {
                browse -> { assertEquals(hintRequest, params); hint() }
                create -> { assertEquals(fields("parentRoot" to "/home/pi", "directoryName" to "photos"), params); fields() }
                refresh -> { assertEquals(fields(), params); fields("context" to context(approved.preview)) }
                else -> error(method)
            }
        }
        val progress = PersonalSetupProgress()
        val page = progress.page(hint = api.personalSpaceSuggestion())
        assertEquals(reserved, page.hint)
        assertTrue(page.editable)
        assertFalse(page.refreshOnly)
        assertEquals(approved, page.location)
        assertEquals("/home/pi/photos", page.location.preview)
        assertEquals(approved, page.location.select("/home/pi/photos", reserved))
        assertEquals(approved, page.location.select("/home/pi/photos/", reserved))
        assertEquals(approved.copy(parent = "/home/pi/photos-2"), page.location.select("/home/pi/photos-2", reserved))
        assertEquals(listOf(browse), calls)
        progress.click(page, api)
        assertEquals(listOf(browse, create, refresh), calls)
        assertNull(progress.status(owner, "one"))
    }

    @Test fun missingOldOrInvalidHintsNeverClaimThereIsNoReservation() = runTest {
        val progress = PersonalSetupProgress()
        val missing = fields("suggestedRoot" to "/unrelated")
        for (value in listOf(missing, fields("personalSpaceSuggestion" to null), hint("relative"), hint("/home/../root"),
            hint("/home//pi"), hint("\\\\?\\invalid"), hint("C:\\bad/parent"), hint("C:relative"),
            hint(name = "../escape"), hint(name = "two/levels"), hint(name = "two\\levels"), hint(name = "\n"),
            hint(name = "."), hint(name = 22), hint(null), fields("personalSpaceSuggestion" to fields("status" to "unknown")))) {
            assertEquals(PersonalSpaceSuggestion.Unknown, decodePersonalSpaceSuggestion(value))
        }
        val none = decodePersonalSpaceSuggestion(fields("personalSpaceSuggestion" to fields("status" to "notReserved")))
        assertEquals(PersonalSpaceSuggestion.NotReserved, none)
        for (state in listOf(PersonalSpaceSuggestion.Unknown, none)) {
            val form = progress.page(hint = state)
            assertEquals(PersonalSetupLocation("", "demo"), form.location)
            assertTrue(form.editable)
            assertFalse(form.canContinue)
        }
        val api = ServerAccountApi { method, params, safety ->
            assertEquals(browse, method)
            assertEquals(ReplaySafety.READ_ONLY, safety)
            if (params == hintRequest) fail("invalid_params")
            assertEquals(fields("path" to "/home/pi", "offset" to 0), params)
            fields("path" to "/home/pi", "directories" to JsonArray(emptyList()))
        }
        assertFailsWith<ClientException> { api.personalSpaceSuggestion() }
        assertEquals("/home/pi", api.browseDirectories("/home/pi").path)
    }

    @Test fun manualChoiceOverridesLateHintsIncludingImportAndNativePaths() {
        val progress = PersonalSetupProgress()
        for (location in listOf(wrong, approved, approved.copy(parent = "/manual"), approved.copy(name = ""),
            PersonalSetupLocation("/home/pi/photos", "demo", existing = true))) {
            val page = progress.page(edited = location)
            assertNull(page.hint)
            assertEquals(location, page.location)
            if (location.existing) {
                assertEquals(location, location.select(location.parent, reserved))
                assertEquals(location.parent, location.preview)
            }
        }
        assertEquals("/photos", approved.copy(parent = "/").preview)
        val windows = approved.copy(parent = "\\\\?\\UNC\\disk\\share\\")
        assertEquals("\\\\disk\\share\\photos", windows.preview)
        assertEquals("\\\\?\\UNC\\disk\\share\\", windows.parent)
        val unc = assertIs<PersonalSpaceSuggestion.Reserved>(decodePersonalSpaceSuggestion(hint(windows.parent)))
        assertEquals(windows, approved.select("\\\\disk\\share\\photos\\", unc))
        assertEquals(windows, progress.page(hint = unc).location)
        assertEquals("D:\\photos", progress.page(hint = decodePersonalSpaceSuggestion(hint("D:\\"))).location.preview)
        for (name in listOf("", "..", ".", "a/b", "a\\b")) assertFalse(progress.page(approved.copy(name = name)).canContinue)
    }

    @Test fun onlyTypedPreWriteRefusalOfTheCurrentRequestCounts() {
        fun envelope(code: Any, data: Any?) = fields("jsonrpc" to "2.0", "id" to "id",
            "error" to fields("code" to code, "data" to data))
        val allowed = envelope(1002, denial)
        validateNasRpcEnvelope(allowed, "id")
        assertTrue(allowsPersonalSpaceReselection(create, allowed))
        assertFailsWith<ClientException> { validateNasRpcEnvelope(allowed, "other") }
        for (method in listOf(browse, refresh, ServerContract.UPDATE_PROFILE)) assertFalse(allowsPersonalSpaceReselection(method, allowed))
        for (code in listOf(1005, 1008, 403, "1002")) assertFalse(allowsPersonalSpaceReselection(create, envelope(code, denial)))
        for (data in listOf(null, fields(), fields("code" to "PERMISSION_DENIED"), fields("canReselectPersonalSpace" to true),
            fields("code" to "PERMISSION_DENIED", "canReselectPersonalSpace" to "true"),
            fields("code" to "PERMISSION_DENIED", "canReselectPersonalSpace" to false),
            fields("code" to "PERMISSION_DENIED", "canReselectPersonalSpace" to true, "reason" to "ENTITLEMENT_REQUIRED"))) {
            assertFalse(allowsPersonalSpaceReselection(create, envelope(1002, data)))
        }
    }

    @Test fun samePageReselectNeedsFreshOwnerAndAnotherExplicitClickWithoutRepeatingNickname() = runTest {
        val progress = PersonalSetupProgress()
        val calls = mutableListOf<String>()
        var created = false
        val api = ServerAccountApi { method, params, _ ->
            calls += method
            when (method) {
                ServerContract.UPDATE_PROFILE -> { assertEquals(fields("nickname" to "Ada"), params); fields() }
                create -> {
                    if (params == fields("parentRoot" to "/home/pi", "directoryName" to "demo")) throw PersonalSpaceWriteRefused()
                    assertEquals(fields("parentRoot" to "/home/pi", "directoryName" to "photos"), params)
                    created = true
                    fields()
                }
                refresh -> fields("context" to context(if (created) approved.preview else null))
                else -> error(method)
            }
        }
        val error = assertFailsWith<ClientException> { progress.click(progress.page(wrong), api, "Ada") }
        assertEquals("personal_space_reselect", error.code)
        val refused = progress.page()
        assertEquals(wrong, refused.location)
        assertTrue(refused.reselect && refused.editable)
        assertFalse(refused.canContinue || refused.refreshOnly)
        assertNull(refused.hint)
        assertFailsWith<ClientException> { progress.click(PersonalSetupProgress().page(wrong), api, "Ada") }
        val corrected = progress.page(edited = approved)
        assertTrue(corrected.canContinue && corrected.editable)
        assertEquals(listOf(ServerContract.UPDATE_PROFILE, create, refresh), calls)
        progress.click(corrected, api, "Ada")
        assertEquals(listOf(ServerContract.UPDATE_PROFILE, create, refresh, create, refresh), calls)
        assertNull(progress.status(owner, "one"))
    }

    @Test fun uncertainResultEvenAfterEmptyReadsOnlyRefreshesTheOriginalLocation() = runTest {
        for (outcome in listOf("permission_denied", "network_failed", "conflict", "no_receipt", "acknowledged")) {
            val progress = PersonalSetupProgress()
            var writes = 0
            var reads = 0
            val api = ServerAccountApi { method, _, _ ->
                when (method) {
                    create -> { writes++; if (outcome == "acknowledged") fields() else fail(outcome) }
                    refresh -> {
                        reads++
                        if (reads == 1) fail("network_failed")
                        fields("context" to context(if (reads == 4) approved.preview else null))
                    }
                    else -> error(method)
                }
            }
            assertFailsWith<ClientException> { progress.click(progress.page(), api) }
            repeat(2) {
                val check = progress.page(edited = wrong)
                assertEquals(approved, check.location)
                assertTrue(check.refreshOnly && check.canContinue)
                assertFalse(check.reselect || check.editable)
                assertFailsWith<ClientException> { progress.click(check, api) }
            }
            val stale = progress.page()
            progress.click(stale, api)
            assertNull(progress.status(owner, "one"))
            assertFailsWith<ClientException> { progress.click(stale, api) }
            assertEquals(1, writes)
            assertEquals(4, reads)
        }
    }

    @Test fun failedOrInconclusiveRecheckKeepsEvenExplicitRefusalLocked() = runTest {
        val progress = PersonalSetupProgress()
        val invalid = listOf(context(""), context(root = true), JsonObject(context() - "personalRoot"),
            context(role = "member"), context(auth = "anonymous"), context(scope = owner.copy(userId = "second")),
            context(scope = owner.copy(server = ServerIdentity("other"))))
        var reads = 0
        var writes = 0
        val api = ServerAccountApi { method, _, _ ->
            when (method) {
                create -> { writes++; throw PersonalSpaceWriteRefused() }
                refresh -> {
                    if (++reads == 1) fail("network_failed")
                    fields("context" to (invalid.getOrNull(reads - 2) ?: context()))
                }
                else -> error(method)
            }
        }
        repeat(1 + invalid.size) {
            assertFailsWith<ClientException> { progress.click(progress.page(), api) }
            assertTrue(progress.page().refreshOnly)
            assertFalse(progress.page().editable)
        }
        val stale = progress.page()
        assertEquals("personal_space_reselect", assertFailsWith<ClientException> { progress.click(stale, api) }.code)
        assertTrue(progress.page().reselect)
        assertFailsWith<ClientException> { progress.click(stale, api) }
        assertEquals(1, writes)
    }

    @Test fun anImportOrAlreadyCompletedSetupNeverOffersReselection() = runTest {
        for (existing in listOf(true, false)) {
            val progress = PersonalSetupProgress()
            val api = ServerAccountApi { method, params, _ ->
                when (method) {
                    create -> {
                        if (existing) assertEquals(fields("existingRoot" to approved.parent), params)
                        throw PersonalSpaceWriteRefused()
                    }
                    refresh -> fields("context" to context(if (existing) null else approved.preview))
                    else -> error(method)
                }
            }
            val page = progress.page(approved.copy(existing = existing))
            if (existing) {
                assertFailsWith<ClientException> { progress.click(page, api) }
                assertTrue(progress.page().refreshOnly)
            } else {
                progress.click(page, api)
                assertNull(progress.status(owner, "one"))
            }
            assertFalse(progress.page().reselect)
        }
    }

    @Test fun aRecheckFromAClosedSessionCannotUnlockAnotherAccountOrGeneration() = runTest {
        val progress = PersonalSetupProgress()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val api = ServerAccountApi { method, _, _ ->
            if (method == create) throw PersonalSpaceWriteRefused()
            started.complete(Unit)
            resume.await()
            fields("context" to context())
        }
        val old = async { progress.click(progress.page(wrong), api) }
        started.await()
        assertNull(progress.status(owner.copy(userId = "other"), "one"))
        assertNull(progress.status(owner, "two"))
        progress.clear()
        val target = PersonalSetupTarget.Create(approved.parent, approved.name)
        assertFailsWith<ClientException> {
            progress.complete(owner, "two", ServerAccountApi { _, _, _ -> fields() }, target, null) { fail("network_failed") }
        }
        resume.complete(Unit)
        assertFailsWith<CancellationException> { old.await() }
        assertNull(progress.status(owner, "one"))
        assertEquals(PersonalSetupStatus(approved, refreshOnly = true, canReselect = false), progress.status(owner, "two"))
    }
}
