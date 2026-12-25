package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.common.routing.ReplaySafety
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PersonalSetupTest {
    @Test fun existingRootIsPreservedAndNeverFallsBackToCreatingAChild() = runTest {
        for (raw in listOf("/Volumes/数据/100%20 ", "\\\\?\\C:\\家庭\\相册")) {
            val calls = mutableListOf<String>()
            val api = ServerAccountApi { method, params, replay ->
                assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
                calls += method
                if (method == ServerContract.UPDATE_PROFILE) {
                    assertEquals(fields("nickname" to "Alice"), params)
                    fields()
                } else {
                    assertEquals(fields("existingRoot" to raw), params)
                    throw ClientException("invalid_params")
                }
            }
            assertFailsWith<ClientException> { api.initializeExisting(" ", "Alice") }
            assertTrue(calls.isEmpty())
            assertFailsWith<ClientException> { api.initializeExisting(raw, " Alice ") }
            assertEquals(listOf(ServerContract.UPDATE_PROFILE, ServerContract.CONFIGURE_PERSONAL_SPACE), calls)
        }
    }

    @Test fun nonemptyNicknameIsWrittenBeforeSpaceAndEmptyNicknameSkipsOnlyProfile() = runTest {
        val methods = mutableListOf<String>()
        val api = ServerAccountApi { method, params, safety ->
            methods += method
            assertEquals(ReplaySafety.NON_REPLAYABLE, safety)
            when (method) {
                "users.updateProfile" -> assertEquals("神农", params.text("nickname"))
                "users.configurePersonalSpace" -> {
                    assertEquals("/Users/example/Downloads", params.text("parentRoot"))
                    assertEquals("innost", params.text("directoryName"))
                }
                else -> error(method)
            }
            fields()
        }
        api.initialize("/Users/example/Downloads", "innost", " 神农 ")
        assertEquals(listOf("users.updateProfile", "users.configurePersonalSpace"), methods)
        methods.clear()
        api.initialize("/Users/example/Downloads", "innost", " ")
        assertEquals(listOf("users.configurePersonalSpace"), methods)
    }

    @Test fun deniedProfileDoesNotCreateSpaceOrHideEntitlementReason() = runTest {
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, _, _ ->
            calls += method
            throw clientRpcFailure("1002", "ENTITLEMENT_REQUIRED")
        }
        val error = assertFailsWith<ClientException> { api.initialize("/Users/example/Downloads", "innost", "神农") }
        assertEquals("entitlement_required", error.code)
        assertEquals(listOf("users.updateProfile"), calls)
    }

    @Test fun nativeDisplayNeverRewritesBrowseOrInitializeRequests() = runTest {
        for (raw in listOf("\\\\?\\C:\\数据 %20", "\\\\?\\UNC\\NAS\\Share\\资料")) {
            val methods = mutableListOf<String>()
            val api = ServerAccountApi { method, params, _ ->
                methods += method
                when (method) {
                    ServerContract.BROWSE_DIRECTORIES -> {
                        assertEquals(raw, params.text("path"))
                        fields("path" to raw, "directories" to kotlinx.serialization.json.buildJsonArray {})
                    }
                    ServerContract.CONFIGURE_PERSONAL_SPACE -> {
                        assertEquals(raw, params.text("parentRoot"))
                        fields()
                    }
                    else -> error(method)
                }
            }
            val listing = api.browseDirectories(raw)
            assertNotEquals(raw, SpacePaths.nativeDisplay(requireNotNull(listing.path)))
            assertEquals(raw, listing.path)
            api.initialize(requireNotNull(listing.path), "innost", null)
            assertEquals(listOf(ServerContract.BROWSE_DIRECTORIES, ServerContract.CONFIGURE_PERSONAL_SPACE), methods)
        }
    }
}
