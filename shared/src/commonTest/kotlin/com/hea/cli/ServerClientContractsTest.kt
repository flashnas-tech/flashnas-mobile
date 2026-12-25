package com.hea.cli

import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.backup.recreateRemovedSourceAlbum
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

/** New server fixtures deliberately coexist with legacy iOS fixtures during Android-first migration. */
class ServerClientContractsTest {
    @Test fun directoryStatsUseExplicitRefreshAndKeepUnknownDistinctFromZero() = runTest {
        val flags=mutableListOf<Boolean>()
        val api=ServerAccountApi { method, params, replay ->
            assertEquals("storage.stat_ext",method)
            assertEquals(com.hea.cli.common.routing.ReplaySafety.READ_ONLY,replay)
            assertEquals(JsonArray(listOf(JsonPrimitive("directory"))),params["include"])
            flags += params.getValue("refresh").jsonPrimitive.boolean
            if(flags.size==1) fields("file" to fields()) else fields("directory" to fields("size" to 0))
        }
        assertNull(api.directorySize("/spaces/sp_user/files/Docs"))
        assertEquals(0L,api.directorySize("/spaces/sp_user/files/Docs",true))
        assertEquals(listOf(false,true),flags)
        val node=decodeServerNode(fields("name" to "Docs","kind" to "directory",
            "location" to fields("spaceId" to "sp_user","path" to "Docs"),"times" to fields(),"childCount" to 2))
        assertEquals(2L,node.childCount)
        assertNull(node.sizeBytes)
    }

    @Test fun accountRoleRequiresAnExplicitValidServerValueAndPreservesReadFailure() = runTest {
        for ((wire, expected) in listOf("admin" to ClientAccountRole.ADMIN, "member" to ClientAccountRole.MEMBER)) {
            val api = ServerAccountApi { method, params, replay ->
                assertEquals("users.me", method); assertEquals(fields(), params)
                assertEquals(com.hea.cli.common.routing.ReplaySafety.READ_ONLY, replay)
                fields("role" to wire)
            }
            assertEquals(expected, api.currentRole())
        }
        for (response in listOf(fields(), fields("role" to "unknown"), fields("role" to true), fields("role" to JsonNull))) {
            assertEquals("invalid_response", assertFailsWith<ClientException> {
                ServerAccountApi { _, _, _ -> response }.currentRole()
            }.code)
        }
        assertEquals("permission_denied", assertFailsWith<ClientException> {
            ServerAccountApi { _, _, _ -> throw ClientException("permission_denied") }.currentRole()
        }.code)
        assertFailsWith<CancellationException> {
            ServerAccountApi { _, _, _ -> throw CancellationException("retired") }.currentRole()
        }
    }

    private fun favoriteRow(id: String, space: String, path: String, kind: String = "file") = fields(
        "itemId" to id, "kind" to kind, "name" to path.substringAfterLast('/'),
        "location" to fields("spaceId" to space, "path" to path), "times" to fields())
    private fun favoritePage(rows: List<JsonObject>, more: Boolean) = fields(
        "files" to JsonArray(rows), "pagination" to fields("hasMore" to more))
    private fun favoritesFixture(calls: MutableList<Int>, response: suspend (Int) -> JsonObject) = ServerAccountApi { method, params, replay ->
        assertEquals("storage.favorites", method)
        assertEquals(com.hea.cli.common.routing.ReplaySafety.READ_ONLY, replay)
        val page = params.getValue("pagination").jsonObject.getValue("page").jsonPrimitive.int
        assertEquals(fields("pagination" to fields("page" to page, "perPage" to 100)), params)
        calls += page
        response(page)
    }
    @Test fun fileFavoritesRefreshPreservesFullReferencesAndLoadedWindow() = runTest {
        val calls = mutableListOf<Int>()
        val rows = listOf(favoriteRow("dir", "sp_user", "Docs", "directory"),
            favoriteRow("p", "sp_user", "same.txt"), favoriteRow("u", "sp_public", "same.txt"),
            favoriteRow("d", "sp_host_c", "same.txt"))
        val api = favoritesFixture(calls) { page -> favoritePage(when(page) {
            1 -> rows.take(2); 2 -> listOf(rows[2]); 3 -> listOf(rows[3]); else -> error("unloaded page")
        }, true) }
        val result = api.refreshFileFavorites(3)
        assertEquals(listOf(1, 2, 3), calls); assertEquals(3, result.page); assertTrue(result.hasMore)
        assertEquals(listOf("/spaces/sp_user/files/Docs", "/spaces/sp_user/files/same.txt",
            "/spaces/sp_public/files/same.txt", "/spaces/sp_host_c/files/same.txt"), result.items.map { it.path.value })
        assertEquals(com.hea.cli.fs.FsNodeKind.DIRECTORY, result.items.first().kind)
        assertTrue(result.items.all { it.favorite })
    }
    @Test fun fileFavoritesRefreshStopsAtEndAndRejectsPartialFailure() = runTest {
        val calls = mutableListOf<Int>()
        var denied = true
        var short = false
        val api = favoritesFixture(calls) { page ->
            if(page == 2 && denied) throw ClientException("permission_denied")
            favoritePage(listOf(favoriteRow("$page", "sp_user", "$page.txt")), !(short && page == 2))
        }
        assertEquals("permission_denied", assertFailsWith<ClientException> { api.refreshFileFavorites(3) }.code)
        assertEquals(listOf(1, 2), calls)
        denied = false; calls.clear()
        assertEquals(3, api.refreshFileFavorites(3).items.size); assertEquals(listOf(1, 2, 3), calls)
        short = true; calls.clear()
        val shortened = api.refreshFileFavorites(3)
        assertEquals(listOf(1, 2), calls); assertEquals(2, shortened.page); assertFalse(shortened.hasMore)
        calls.clear()
        val empty = favoritesFixture(calls) { favoritePage(emptyList(), false) }.refreshFileFavorites(3)
        assertEquals(listOf(1), calls); assertEquals(1, empty.page); assertFalse(empty.hasMore); assertTrue(empty.items.isEmpty())
    }
    @Test fun fileFavoritesRefreshRejectsNonProgressAndCancellation() = runTest {
        val calls = mutableListOf<Int>()
        val empty = favoritesFixture(calls) { favoritePage(emptyList(), true) }
        assertEquals("invalid_response", assertFailsWith<ClientException> { empty.refreshFileFavorites(3) }.code)
        assertEquals(listOf(1), calls); calls.clear()
        val repeated = favoritesFixture(calls) { favoritePage(listOf(favoriteRow("a", "sp_user", "a.txt")), true) }
        assertEquals("invalid_response", assertFailsWith<ClientException> { repeated.refreshFileFavorites(3) }.code)
        assertEquals(listOf(1, 2), calls); calls.clear()
        val entered = CompletableDeferred<Unit>()
        val hold = CompletableDeferred<JsonObject>()
        val cancellable = favoritesFixture(calls) { page ->
            if(page == 2) { entered.complete(Unit); hold.await() }
            else favoritePage(listOf(favoriteRow("a", "sp_user", "a.txt")), true)
        }
        val result = async { cancellable.refreshFileFavorites(3) }
        entered.await(); result.cancel()
        assertFailsWith<CancellationException> { result.await() }
        assertEquals(listOf(1, 2), calls)
    }

    @Test fun documentsKeepsDirectorySortHiddenAndPaginationContract() = runTest {
        val path = "/spaces/sp_user/files/Work%20"
        for (field in listOf("name", "modifiedAt", "size", "extension")) {
            for (first in listOf(true, false)) for (descending in listOf(false, true)) {
                val options = com.hea.cli.fs.FsListOptions(page = 3, pageSize = 2, includeHidden = true,
                    sortBy = field, descending = descending, foldersFirst = first)
                val expected = fields("target" to fields("spaceId" to "sp_user", "path" to "Work%20"),
                    "showHidden" to true,
                    "sort" to JsonArray(listOf(fields("field" to field, "order" to if (descending) "desc" else "asc"))),
                    "directoryOrder" to if (first) "first" else "mixed",
                    "pagination" to fields("page" to 3, "perPage" to 2))
                assertEquals(expected, ServerContract.directory(path, options))
                var calls = 0
                val api = ServerAccountApi { method, params, replay ->
                    calls++
                    assertEquals("storage.readdir", method)
                    assertEquals(com.hea.cli.common.routing.ReplaySafety.READ_ONLY, replay)
                    assertEquals(JsonObject(expected + ("filter" to fields("categories" to JsonArray(listOf(JsonPrimitive("document")))))), params)
                    fields("files" to JsonArray(emptyList()), "pagination" to fields("hasMore" to false))
                }
                val result = api.documents(path, 3, options = options)
                assertTrue(result.items.isEmpty()); assertFalse(result.hasMore); assertEquals(1, calls)
            }
        }
    }

    @Test fun spaceCatalogKeepsStructuredReadOnlyRootsAndProjectsWithoutAnotherRead() = runTest {
        fun space(id: String, name: String, kind: String, writable: Boolean, roots: List<String>) =
            fields("spaceId" to id, "name" to name, "kind" to kind, "writable" to writable,
                "roots" to JsonArray(roots.map(::JsonPrimitive)))
        val response = fields("spaces" to JsonArray(listOf(
            space("sp_user", "Mine", "personal", true, listOf("")),
            space("sp_public", "Shared", "public", false, listOf("")),
            space("sp_host_c", "Archive C", "direct", false, listOf("A/B", "C%20")),
            space("sp_future", "Future", "future", false, emptyList()))))
        var reads = 0
        val api = ServerAccountApi { method, params, replay ->
            reads++; assertEquals("storage.spaces", method); assertTrue(params.isEmpty())
            assertEquals(com.hea.cli.common.routing.ReplaySafety.READ_ONLY, replay)
            response
        }
        val catalog = api.spaceCatalog()
        assertEquals(1, reads)
        assertEquals(4, catalog.spaces.size)
        assertEquals(listOf(ClientSpaceKind.PERSONAL, ClientSpaceKind.PUBLIC, ClientSpaceKind.DIRECT, null), catalog.spaces.map { it.kind })
        assertEquals(listOf("A/B", "C%20"), catalog.spaces[2].roots)
        assertNull(catalog.spaces[3].kind)
        val expected = listOf(ClientSpaceRoot("/spaces/sp_user/files", "Mine", true),
            ClientSpaceRoot("/spaces/sp_public/files", "Shared", false),
            ClientSpaceRoot("/spaces/sp_host_c/files/A/B", "Archive C / A / B", false, true),
            ClientSpaceRoot("/spaces/sp_host_c/files/C%20", "Archive C / C%20", false, true))
        assertEquals(expected, catalog.roots()); assertEquals(1, reads)
        assertEquals(expected, api.spaces()); assertEquals(2, reads)
    }

    @Test fun malformedSpaceCatalogDoesNotBecomeAnEmptyRootGrant() = runTest {
        val valid = fields("spaceId" to "sp_user", "name" to "Mine", "kind" to "personal", "writable" to false,
            "roots" to JsonArray(listOf(JsonPrimitive(""))))
        val invalidRows = listOf(JsonObject(valid - "roots"), JsonObject(valid - "spaceId"),
            JsonObject(valid + ("spaceId" to JsonPrimitive("sp_user/files/injected"))),
            JsonObject(valid + ("roots" to JsonArray(listOf(JsonNull)))),
            JsonObject(valid + ("roots" to JsonArray(listOf(JsonPrimitive(42))))),
            JsonObject(valid + ("roots" to JsonArray(listOf(JsonPrimitive("../other"))))),
            JsonObject(valid + ("writable" to JsonPrimitive("true"))))
        val responses = invalidRows.map { fields("spaces" to JsonArray(listOf(it))) } +
            listOf(fields(), fields("spaces" to JsonArray(listOf(valid, valid))))
        for (response in responses) {
            var calls = 0
            val api = ServerAccountApi { _, _, _ -> calls++; response }
            assertEquals("invalid_response", assertFailsWith<ClientException> { api.spaceCatalog() }.code)
            assertEquals(1, calls)
        }
    }

    @Test fun createdDirectoryUsesValidatedReceiptWithoutReplayingMalformedSuccess() = runTest {
        val parent = "/spaces/sp_user/files/Folder"
        fun receipt(name: String = "Actual", relative: String = "Folder/Actual", kind: String = "directory") =
            fields("itemId" to "created-id", "name" to name, "kind" to kind,
                "location" to fields("spaceId" to "sp_user", "path" to relative), "times" to fields())
        var response = receipt()
        var sends = 0
        val api = ServerAccountApi { method, params, replay ->
            sends++
            assertEquals("storage.mkdir", method)
            assertEquals("Requested", params.text("name"))
            assertEquals("fail", params.text("conflict"))
            assertEquals(com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE, replay)
            response
        }
        val actual = api.createDestination(parent, "Requested")
        assertEquals("Actual", actual.name)
        assertEquals("$parent/Actual", actual.path.value)
        assertEquals("created-id", actual.id)
        assertEquals(com.hea.cli.fs.FsNodeKind.DIRECTORY, actual.kind)
        assertEquals(actual, api.mkdir("$parent/Requested"))
        for (invalid in listOf(receipt(kind = "file"), receipt(kind = "symlink"), receipt(kind = "unknown"),
            receipt(name = ""), receipt(name = "Wrong"), receipt(relative = "Other/Actual"),
            receipt(relative = "Folder/../Actual"), fields())) {
            response = invalid
            val before = sends
            val error = assertFailsWith<ClientException> { api.createDestination(parent, "Requested") }
            assertEquals("invalid_response", error.code)
            assertFalse(FileBatchOperations.isDefiniteFailure(error.code))
            assertEquals(before + 1, sends)
        }
    }

    @Test fun manualNamesRejectConflictsWithoutReplayingOrRewritingTheName() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val api = ServerAccountApi { method, params, replay ->
            calls += method to params
            assertEquals(com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE, replay)
            assertEquals("fail", params.text("conflict"))
            throw ClientException("already_exists")
        }
        val parent = "/spaces/sp_user/files/Folder"
        assertEquals("already_exists", assertFailsWith<ClientException> { api.createDestination(parent,"Existing") }.code)
        assertEquals("already_exists", assertFailsWith<ClientException> { api.rename("$parent/Old","Existing") }.code)
        assertEquals("already_exists", assertFailsWith<ClientException> { api.mkdir("$parent/Existing") }.code)
        assertEquals(listOf("storage.mkdir","storage.rename","storage.mkdir"), calls.map { it.first })
        assertTrue(calls.all { it.second.text("name") == "Existing" })
        for(name in listOf("", "..", "child/name", "child\\name", "bad\nname")) {
            assertEquals("invalid_file_name", assertFailsWith<ClientException> { api.createDestination(parent,name) }.code)
            assertEquals("invalid_file_name", assertFailsWith<ClientException> { api.rename("$parent/Old",name) }.code)
        }
        assertEquals(3,calls.size)
    }
    @Test fun removedSourceRecreationRequiresExplicitManualTrigger() = runTest {
        val source = fields("deviceId" to "phone", "platform" to "android", "sourceAlbumId" to "camera", "name" to "Camera")
        val sent = mutableListOf<Boolean>()
        val api = ServerAccountApi { method, params, _ ->
            assertEquals("gallery.syncSource", method)
            sent += params["recreateRemoved"]!!.jsonPrimitive.boolean
            fields("albumId" to "album")
        }
        api.syncSource(source,"/spaces/sp_user/files/Backup")
        for(trigger in com.hea.cli.mobile.backup.BackupTrigger.entries)
            api.syncSource(source,"/spaces/sp_user/files/Backup",recreateRemoved = trigger.recreateRemovedSourceAlbum)
        assertEquals(listOf(false,true,false,false,false),sent)
    }
    @Test fun backupSourceBindingCarriesProfileWithoutChangingSourceFacts() = runTest {
        val source = fields("deviceId" to "phone", "platform" to "android", "sourceAlbumId" to "camera", "name" to "Camera")
        val profile = com.hea.cli.mobile.backup.BackupProfile("Phone", "work")
        val api = ServerAccountApi { method, params, _ ->
            assertEquals("gallery.syncSource",method)
            assertEquals(source,params["source"])
            assertEquals("work",params["backupProfile"]!!.jsonObject["tag"]!!.jsonPrimitive.content)
            assertEquals("photoLibrary",params["backupProfile"]!!.jsonObject["backupType"]!!.jsonPrimitive.content)
            fields("albumId" to "custom")
        }
        assertEquals("custom",api.syncSource(source,"/spaces/sp_user/files/Work",profile = profile))
    }
    @Test fun trashActorSnapshotRequiresFieldsAndPreservesNames() = runTest {
        val valid = fields("userId" to "actor-a", "userName" to "alice", "nickname" to " 小林 🌿 ")
        suspend fun decode(actor: JsonElement?): ClientTrashActorSnapshot {
            val row = fields("trashId" to "entry", "original" to fields("path" to "a.txt"))
            val api = ServerAccountApi { method, _, _ ->
                assertEquals(ServerContract.TRASH_LIST, method)
                fields("items" to JsonArray(listOf(JsonObject(row + (actor?.let { mapOf("deletedBy" to it) } ?: emptyMap())))),
                    "pagination" to fields("hasMore" to false))
            }
            return api.trash("sp_public", 1).first.single().deletedBy
        }
        assertEquals(" 小林 🌿 ", decode(valid).displayName)
        assertEquals("actor-a", decode(valid).userId)
        assertEquals("alice", decode(JsonObject(valid + ("nickname" to JsonPrimitive("")))).displayName)
        val malformed = mutableListOf<JsonElement?>(null, JsonNull, JsonPrimitive("actor-a"))
        for(key in listOf("userId", "userName", "nickname")) {
            malformed += JsonObject(valid - key)
            malformed += JsonObject(valid + (key to JsonNull))
            malformed += JsonObject(valid + (key to JsonPrimitive(42)))
        }
        for(key in listOf("userId", "userName")) malformed += JsonObject(valid + (key to JsonPrimitive(" ")))
        for(value in malformed) assertEquals("invalid_response", assertFailsWith<ClientException> { decode(value) }.code)
    }
    @Test fun trashSnapshotLoadsBeforeDeletingAndExcludesSystemEntries() = runTest {
        val calls = mutableListOf<String>()
        val api = ServerAccountApi { method, params, replay ->
            calls += method
            if(method == ServerContract.TRASH_LIST) {
                assertEquals("sp_user", params.text("spaceId"))
                val page = params.obj("pagination").number("page")
                fields("items" to JsonArray(listOf(fields("trashId" to "entry$page", "original" to fields("path" to "a"), "deletedBy" to fields("userId" to "u", "userName" to "alice", "nickname" to "Alice"),
                    "systemTrash" to (page == 2L)))), "pagination" to fields("hasMore" to (page == 1L)))
            } else {
                assertEquals(ServerContract.TRASH_DELETE, method)
                assertEquals("entry1", params.text("trashId"))
                assertEquals(com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE, replay)
                fields()
            }
        }
        val snapshot = api.trashDeletionSnapshot("sp_user")
        assertEquals(2, calls.size)
        assertEquals(listOf("entry1"), snapshot.map { it.id })
        api.deleteTrash(snapshot.single())
        assertEquals(3, calls.size)
        assertFails { api.deleteTrash(ClientTrashEntry("system", "", "", ClientTrashActorSnapshot("u", "alice", "Alice"), null, true)) }
        assertEquals(3, calls.size)
    }
    @Test fun trashSnapshotRejectsRepeatedPagesBeforeAnyDelete() = runTest {
        var reads = 0
        val api = ServerAccountApi { method, _, _ ->
            assertEquals(ServerContract.TRASH_LIST, method)
            reads++
            fields("items" to JsonArray(listOf(fields("trashId" to "same", "original" to fields("path" to "a"), "deletedBy" to fields("userId" to "u", "userName" to "alice", "nickname" to "Alice")))),
                "pagination" to fields("hasMore" to true))
        }
        assertFails { api.trashDeletionSnapshot("sp_user") }
        assertEquals(2, reads)
    }
    @Test fun searchUsesServerScopeAndPages() = runTest {
        val calls = mutableListOf<JsonObject>()
        val api = ServerAccountApi { method, params, _ ->
            assertEquals("search.query", method)
            calls += params
            fields("items" to JsonArray(emptyList()), "pagination" to fields("hasMore" to (calls.size == 1)))
        }
        api.searchNames(" hello ", "/spaces/sp_user/files/Docs", null)
        assertEquals(2, calls.size)
        assertEquals("hello", calls.first().text("text"))
        assertEquals("files", calls.first().text("scope"))
        assertEquals("Docs", calls.first().obj("directory").text("path"))
        assertEquals(2L, calls.last().obj("pagination").number("page"))
        calls.clear()
        api.searchNames("photo", null, "album1")
        assertEquals("media", calls.first().text("scope"))
        assertEquals("album1", calls.first().text("albumId"))
    }
    @Test fun albumCardsUseSummaryWithoutFetchingEachAlbum() = runTest {
        var requests = 0
        val api = ServerAccountApi { method, _, _ ->
            requests++
            assertEquals("gallery.list", method)
            fields("albums" to JsonArray(listOf(fields("albumId" to "album", "name" to "Camera", "mediaCount" to 250,
                "coverFile" to fields("itemId" to "photo", "name" to "photo.jpg", "kind" to "file", "times" to fields(),
                    "location" to fields("spaceId" to "sp_user", "path" to "Camera/photo.jpg"),
                    "media" to fields("image" to fields("dimensions" to fields("width" to 1920, "height" to 1080))))),
                fields("albumId" to "empty", "name" to "Empty", "mediaCount" to 0))),
                "pagination" to fields("hasMore" to false))
        }
        val result = api.albums(1)
        assertEquals(1, requests)
        assertEquals(250, result.items.first().count)
        assertEquals("photo", result.items.first().cover?.id)
        assertEquals(1920, result.items.first().cover?.width)
        assertEquals(1080, result.items.first().cover?.height)
        assertNull(result.items.last().cover)
    }
    @Test fun favoriteUsesExistingContractAndPreservesMediaFlag() = runTest {
        val api = ServerAccountApi { method, params, safety ->
            assertEquals("gallery.favorite", method)
            assertEquals("photo", params.obj("target").text("itemId"))
            assertTrue(params.flag("favorite"))
            assertEquals(com.hea.cli.common.routing.ReplaySafety.NON_REPLAYABLE, safety)
            fields("changed" to 1)
        }
        api.favorite("/spaces/sp_user/items/photo", true)
        val node = decodeServerNode(fields("favorite" to true, "file" to fields("itemId" to "photo", "kind" to "file", "name" to "photo.jpg", "times" to fields(),
            "location" to fields("spaceId" to "sp_user", "path" to "photo.jpg"))))
        assertTrue(node.favorite)
    }
    private class Wire(private val reply: (String, JsonObject) -> JsonObject) : ClientWire {
        val calls = mutableListOf<String>()
        override suspend fun rpc(endpoint: String, method: String, params: JsonObject, token: String?): JsonObject {
            assertEquals("https://nas/api/v1/rpc", endpoint)
            calls += method
            return reply(method, params)
        }
        override fun origin(address: String, local: Boolean) = address
        override fun hash(value: String) = "hash($value)"
        override fun uuid() = "generation"
    }
    @Test fun changedServerStopsBeforePasswordChallenge() = runTest {
        val wire = Wire { _, _ -> fields("server" to fields("deviceId" to "other")) }
        val error = assertFailsWith<ClientException> {
            ServerClientProtocol(wire).login(ClientEndpoint("https://nas", false, "expected"), "alice", "secret", emptyMap())
        }
        assertEquals("identity_mismatch", error.code)
        assertEquals(listOf("facade.bootstrap"), wire.calls)
    }
    @Test fun importedCardAtReassignedAddressStopsLoginAndRegistrationAtBootstrap() = runTest {
        val link = NAS_LINK + "IAEIb3JpZ2luYWwESG9tZQAxC2h0dHBzOi8vbmFzMBxY6w"
        val wire = Wire { _, _ -> fields("server" to fields("deviceId" to "replacement")) }
        val target = importedServer(readImportedFields(link).imported!!.raw, wire::origin, "test")
        val candidate = target.candidates.single()
        val client = ServerClientProtocol(wire)
        assertEquals("identity_mismatch", assertFailsWith<ClientException> {
            client.login(candidate, "alice", "secret", emptyMap())
        }.code)
        assertEquals("identity_mismatch", assertFailsWith<ClientException> {
            client.register(candidate, "alice", "secret")
        }.code)
        assertEquals(listOf(ServerContract.BOOTSTRAP, ServerContract.BOOTSTRAP), wire.calls)
    }
    @Test fun loginUsesFacadeAndPreservesPasswordChangeGateAndExpiry() = runTest {
        val wire = Wire { method, params -> when(method) {
            "facade.bootstrap" -> fields("server" to fields("deviceId" to "nas"))
            "users.preAuth" -> {
                assertEquals("login", params.text("purpose"))
                fields("algorithm" to "challenge_v1", "salt" to "salt", "challenge" to "nonce", "preAuthId" to "challenge")
            }
            "facade.login" -> {
                assertFalse(params.containsKey("password"))
                assertEquals("hash(noncehash(saltsecret))", params.text("clientProof"))
                assertEquals("bearer", params.text("sessionTransport"))
                assertEquals("16",params.obj("deviceInfo").text("osVersion"))
                assertEquals(setOf("deviceId","osVersion"),params.obj("deviceInfo").keys)
                fields("session" to fields("accessToken" to "token", "expiresAt" to 5000),
                    "context" to fields("server" to fields("deviceId" to "nas", "updatePlan" to "test", "displayName" to "My PC"),
                        "user" to fields("userId" to "a7k2m9", "userName" to "alice", "nickname" to "Alice 昵称", "needChangePassword" to true)))
            }
            else -> error(method)
        } }
        val result = ServerClientProtocol(wire).login(ClientEndpoint("https://nas", false, null), "alice", "secret", mapOf("deviceId" to "phone", "osVersion" to "16", "untrustedExtra" to "ignored"))
        assertTrue(result.session.passwordChangeRequired)
        assertEquals(5000L, result.expiresAt)
        assertEquals("a7k2m9", result.session.userId)
        assertEquals("test", result.server?.updatePlanBadge)
        assertEquals("My PC", result.server?.displayName)
        assertEquals("Alice 昵称", result.nickname)
        assertEquals("Alice 昵称", result.session.displayName)
        assertEquals("My PC", result.session.presentation.serverName)
    }
    @Test fun onlyTestUpdatePlanHasBadgeIndependentOfIdentity() {
        for ((updatePlan, badge) in listOf("stable" to null, "test" to "test", "beta" to null, "" to null)) {
            val info = decodeClientServerInfo(fields("deviceId" to "nas", "updatePlan" to updatePlan))
            assertEquals(badge, info.updatePlanBadge)
            assertEquals("nas", info.deviceId)
        }
        assertNull(decodeClientServerInfo(fields("deviceId" to "nas")).updatePlanBadge)
        assertNull(decodeClientServerInfo(fields("deviceId" to "nas", "updatePlan" to null)).updatePlanBadge)
        assertNull(decodeClientServerInfo(fields("deviceId" to "nas", "channel" to "test")).updatePlanBadge)
    }
    @Test fun aSelectedTailcatRouteMayProbeAndLoginButNeverCreateAnAccount() = runTest {
        val endpoint = ClientEndpoint("https://nas", false, "nas",
            transport = com.hea.cli.protocol.common.EndpointTransport.TAILCAT)
        var initialized = false
        val wire = Wire { _, _ -> fields("server" to fields("deviceId" to "nas"),
            "setup" to fields("initialized" to initialized, "registrationAllowed" to !initialized)) }
        val api = ServerClientProtocol(wire)
        val probe = api.bootstrap(endpoint)
        assertEquals("nas", probe.server.deviceId)
        assertEquals("registration_disabled", assertFailsWith<ClientException> { probe.forSelectedRoute() }.code)
        assertEquals("registration_disabled", assertFailsWith<ClientException> { api.register(endpoint,"a","secret") }.code)
        assertEquals(listOf("facade.bootstrap"), wire.calls)
        assertEquals("identity_mismatch", assertFailsWith<ClientException> {
            api.bootstrap(endpoint.copy(expectedDeviceId = "different")).forSelectedRoute()
        }.code)
        assertEquals(ClientConnectionStep.REGISTER, api.bootstrap(ClientEndpoint("https://nas", false, "nas")).forSelectedRoute().step)
        initialized = true
        assertEquals(ClientConnectionStep.LOGIN, api.bootstrap(endpoint).forSelectedRoute().step)
    }

    @Test fun registrationDisabledDoesNotSendPasswordVerifier() = runTest {
        val wire = Wire { _, _ -> fields("server" to fields("deviceId" to "nas"), "setup" to fields("initialized" to true, "registrationAllowed" to false)) }
        val error = assertFailsWith<ClientException> { ServerClientProtocol(wire).register(ClientEndpoint("https://nas", false, null), "a", "secret", "/data/alice") }
        assertEquals("registration_disabled", error.code)
        assertEquals(listOf("facade.bootstrap"), wire.calls)
    }
    @Test fun bootstrapSelectsOnboardingStepAndPinsDeviceIdentity() = runTest {
        for ((initialized, allowed, step) in listOf(
            Triple(false, true, ClientConnectionStep.REGISTER),
            Triple(true, false, ClientConnectionStep.LOGIN),
            Triple(false, false, ClientConnectionStep.SETUP_UNAVAILABLE),
        )) {
            val wire = Wire { _, _ -> fields("server" to fields("deviceId" to "nas", "updatePlan" to "test"),
                "setup" to fields("initialized" to initialized, "registrationAllowed" to allowed)) }
            val result = ServerClientProtocol(wire).bootstrap(ClientEndpoint("https://nas", false, null))
            assertEquals(step, result.step)
            assertEquals("nas", result.candidate.expectedDeviceId)
            assertEquals("test", result.server.updatePlanBadge)
            assertEquals(listOf("facade.bootstrap"), wire.calls)
        }
    }
    @Test fun trialNoticeOnlyForEligibleFlashNasRegistration() = runTest {
        suspend fun setupFor(brand: String, flag: Any?, initialized: Boolean = false, days: Any? = 7): ClientConnectionSetup {
            val wire = Wire { _, _ -> fields("server" to fields("deviceId" to "nas", "brandId" to brand),
                "setup" to fields("initialized" to initialized, "registrationAllowed" to !initialized,
                    "trialOnPersonalSpace" to flag, "trialDays" to days)) }
            return ServerClientProtocol(wire).bootstrap(ClientEndpoint("https://nas", false, null))
        }
        suspend fun notice(brand: String, flag: Any?, initialized: Boolean = false): Boolean {
            val setup = setupFor(brand, flag, initialized)
            assertEquals(if (setup.trialOnPersonalSpace) 7 else null, setup.trialDays)
            return setup.trialOnPersonalSpace
        }
        for (invalid in listOf(null, 0, -1, "30", true, Int.MAX_VALUE)) {
            val unknown = setupFor("flashnas", true, days = invalid)
            assertTrue(unknown.trialOnPersonalSpace)
            assertNull(unknown.trialDays)
        }
        assertTrue(notice("flashnas", true))
        assertFalse(notice("flashnas", true, initialized = true))
        assertFalse(notice("flashnas", null))
        assertFalse(notice("flashnas", "true"))
        assertFalse(notice("other", true))
    }
    @Test fun invalidSetupDoesNotBecomeARegistrationForm() {
        for (setup in listOf(fields(), fields("initialized" to false),
            fields("initialized" to "false", "registrationAllowed" to true),
            fields("initialized" to true, "registrationAllowed" to true))) {
            val error = assertFailsWith<ClientException> {
                decodeClientConnectionSetup(ClientEndpoint("https://nas", false, null),
                    fields("server" to fields("deviceId" to "nas"), "setup" to setup))
            }
            assertEquals("invalid_response", error.code)
        }
    }
    @Test fun registrationChecksIdentityBeforeSendingCredentials() = runTest {
        val wire = Wire { _, _ -> fields("server" to fields("deviceId" to "other"),
            "setup" to fields("initialized" to false, "registrationAllowed" to true)) }
        val error = assertFailsWith<ClientException> {
            ServerClientProtocol(wire).register(ClientEndpoint("https://nas", false, "nas"), "alice", "secret", "/data/alice")
        }
        assertEquals("identity_mismatch", error.code)
        assertEquals(listOf("facade.bootstrap"), wire.calls)
    }
    @Test fun registrationDoesNotSendInitializationFields() = runTest {
        for (root in listOf("/Volumes/Data/个人空间", "D:\\Users\\个人空间")) {
            for (nickname in listOf("  Alice 昵称  ", " ")) {
                val wire = Wire { method, params -> when (method) {
                    "facade.bootstrap" -> fields("server" to fields("deviceId" to "nas"),
                        "setup" to fields("initialized" to false, "registrationAllowed" to true))
                    "users.preAuth" -> {
                        assertEquals("register", params.text("purpose"))
                        fields("algorithm" to "challenge_v1", "salt" to "salt", "preAuthId" to "challenge")
                    }
                    "users.register" -> {
                        assertFalse(params.containsKey("personalSpace"))
                        assertEquals("alice", params.text("userName"))
                        assertEquals(JsonNull, params["nickname"])
                        assertEquals("hash(saltsecret)", params.text("passwordVerifier"))
                        assertFalse(params.containsKey("password"))
                        fields()
                    }
                    else -> error(method)
                } }
                ServerClientProtocol(wire).register(ClientEndpoint("https://nas", false, "nas"),
                    "alice", "secret", root, nickname = nickname)
                assertEquals(listOf("facade.bootstrap", "users.preAuth", "users.register"), wire.calls)
            }
        }
    }
    @Test fun registrationRechecksSetupAfterFormWasOpened() = runTest {
        var initialized = false
        val wire = Wire { method, _ ->
            assertEquals("facade.bootstrap", method)
            fields("server" to fields("deviceId" to "nas"),
                "setup" to fields("initialized" to initialized, "registrationAllowed" to !initialized))
        }
        val protocol = ServerClientProtocol(wire)
        val form = protocol.bootstrap(ClientEndpoint("https://nas", false, null))
        assertEquals(ClientConnectionStep.REGISTER, form.step)
        initialized = true
        val error = assertFailsWith<ClientException> { protocol.register(form.candidate, "alice", "secret", "/data/alice") }
        assertEquals("registration_disabled", error.code)
        assertEquals(listOf("facade.bootstrap", "facade.bootstrap"), wire.calls)
    }
    @Test fun logicalPathRetainsPercentUnicodeAndSupportsItemIds() {
        val target = ServerContract.target("/spaces/sp_a7k2m9/files/旅行/100% #1.jpg")
        assertEquals("旅行/100% #1.jpg", target.text("path"))
        assertEquals("/spaces/sp_a7k2m9/files/旅行/100% #1.jpg", ServerContract.path(target))
        assertEquals("item1", ServerContract.target("/spaces/sp_host_root/items/item1").text("itemId"))
        assertEquals("", ServerContract.target("/spaces/sp_a7k2m9/files").text("path"))
        for (path in listOf("/spaces/sp_a/files/../secret", "/spaces/sp_a/items/item/child", "/fc/files/alice", "https://other/secret"))
            assertFailsWith<ClientException> { ServerContract.target(path) }
    }
    @Test fun galleryRowsUseFileLocationAndUtcMilliseconds() {
        val node = decodeServerNode(fields("favorite" to true, "file" to fields(
            "location" to fields("spaceId" to "sp_a7k2m9", "path" to "Pictures/a.jpg"),
            "name" to "a.jpg", "kind" to "file", "itemId" to "item", "size" to 123456,
            "times" to fields("modifiedAt" to 1729000000000L), "revision" to "r1",
            "format" to fields("mimeType" to "image/jpeg"))))
        assertEquals("/spaces/sp_a7k2m9/files/Pictures/a.jpg", node.path.value)
        assertEquals("1729000000000", node.modifiedAt)
        assertEquals("r1", node.revision)
        assertTrue(ServerContract.more(fields("pagination" to fields("hasMore" to true))))
    }
}
