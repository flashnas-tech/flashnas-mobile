package com.hea.cli

import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SyncHostTest {
    @Test fun sharingNeedsNativeSelectionConsentAndBothCapabilities() = runTest {
        val ticket = "a".repeat(32)
        var modern = false
        var configured = 0
        val sent = mutableListOf<JsonObject>()
        val native = object : SyncCoordinatorTest.Native(), SharedSyncNative {
            override suspend fun configureShared(ticket: String, request: JsonObject, wire: AccessWire): JsonObject {
                assertEquals("a".repeat(32),ticket)
                assertEquals(setOf("operationId","location","expectedRevision","acceptExistingFiles"),request.keys)
                configured++
                return buildJsonObject { put("folderId","same") }
            }
            override suspend fun shared(id: String?) = id == "same"
            override suspend fun prepareRefresh(force: Boolean) = object : SharedRefresh {
                override suspend fun read() {}
                override suspend fun install() = false
            }
            override suspend fun hasSharedWork() = false
            override suspend fun invalidateMember(scope: com.hea.cli.common.scope.AccountScope) {}
        }
        val wire = AccessWire { method, params, mutation ->
            when(method) {
                "sync.capability" -> buildJsonObject {
                    assertFalse(mutation)
                    put("installed",true); put("canReviewRoot",true); put("canJoinMobileFolder",modern)
                }
                "sync.status" -> buildJsonObject {
                    put("available",true); put("folderId","same"); put("location",buildJsonObject {}); put("revision",1)
                }
                "sync.enroll" -> {
                    assertTrue(mutation)
                    sent += params
                    if (sent.size == 1) error("response_lost")
                    buildJsonObject { put("folderId","same"); put("enrollmentId","new") }
                }
                else -> error(method)
            }
        }
        val host = SyncHost(wire,SyncCoordinator(wire,native,{}))
        val params = buildJsonObject {
            put("method","sync.configure"); put("operationId","configure"); put("location",JsonNull)
            put("expectedRevision",0); put("acceptExistingFiles",true)
            put("sharedTicket",ticket); put("confirmPropagation",true)
        }
        assertFailsWith<IllegalArgumentException> { host.invoke("rpc",JsonObject(params-"confirmPropagation")) }
        for (field in listOf("folderId","mobileFolderId","owner","path"))
            assertFailsWith<IllegalArgumentException> { host.invoke("rpc",JsonObject(params+(field to JsonPrimitive("other")))) }
        assertFailsWith<IllegalStateException> { host.invoke("rpc",params) }
        assertEquals(0,configured)
        modern = true
        assertEquals(JsonPrimitive(true),host.invoke("rpc",params).jsonObject["joinPending"])
        val join = buildJsonObject { put("method","sync.localJoin"); put("folderId","same") }
        assertFailsWith<IllegalArgumentException> { host.invoke("rpc",join) }
        val retry = JsonObject(join+("confirmPropagation" to JsonPrimitive(true)))
        modern = false
        assertFailsWith<IllegalStateException> { host.invoke("rpc",retry) }
        assertEquals(1,sent.size)
        modern = true
        host.invoke("rpc",retry)
        assertEquals(1,configured)
        assertEquals(2,sent.size)
        assertEquals(sent.first(),sent.last())
        assertEquals(JsonPrimitive("same"),sent.first()["folderId"])
    }
    @Test fun aParentIsScopedToTheSelectedFolderAndConsumedOnce() = runTest {
        var count = 0
        var picked = 0
        var selected: String? = null
        val native = object : SyncCoordinatorTest.Native() {
            override suspend fun select(folderId: String?) { selected = folderId }
            override suspend fun creationParent(path: String, page: Int, requestPermission: Boolean): JsonObject {
                assertEquals("photos", selected)
                return buildJsonObject { put("parentTicket", "picker-" + ++picked) }
            }
            override suspend fun createDirectory(path: String, name: String): JsonObject {
                assertEquals("photos", selected)
                assertEquals("picker-$picked", path)
                assertEquals("Trips", name)
                count++
                return buildJsonObject { put("path", "/phone/Trips") }
            }
        }
        val wire = AccessWire { _, _, _ -> error("Local paths must not reach the server") }
        val host = SyncHost(wire, SyncCoordinator(wire, native, {}))
        suspend fun pick(id: String? = "photos") = host.invoke("rpc", buildJsonObject {
            put("method", "sync.localDirectories"); if (id != null) put("folderId", id)
            put("forCreation", true); put("requestPermission", true); put("page", 1); put("path", "")
        }).jsonObject.getValue("parentTicket").jsonPrimitive.content
        suspend fun create(ticket: String, id: String = "photos", name: String? = "Trips") = host.invoke("rpc", buildJsonObject {
            put("method", "sync.localCreateDirectory"); put("folderId", id); put("path", ticket)
            if (name == null) put("cancel", true) else put("name", name)
        })
        assertFails { pick(null) }
        assertFails { create("/phone") }
        val first = pick()
        val next = pick()
        assertFails { create(first) }
        assertFails { create(next, "other") }
        create(next, name = null)
        assertFails { create(next) }
        for (bad in listOf("", ".", "..", "a/b", "a\\b", ".stfolder", "a:b", "x\u0000", "x".repeat(129), "文".repeat(100)))
            assertFails { create(pick(), name = bad) }
        assertEquals(0, count)
        val last = pick()
        assertEquals(JsonPrimitive("/phone/Trips"), create(last).jsonObject["path"])
        assertFails { create(last) }
        assertEquals(1, count)
        assertFalse(native.running)
    }

    @Test fun phoneLocationStaysLocalAndFolderScoped() = runTest {
        var chosen="";var selected:String?=null
        val native=object:SyncCoordinatorTest.Native(){
            override suspend fun select(folderId:String?){selected=folderId}
            override suspend fun setLocation(path:String,acceptExisting:Boolean, previousMarker:String?):JsonObject {
                assertEquals("photos",selected);assertTrue(acceptExisting);chosen=path
                return buildJsonObject{put("localPath",path);put("locationBound",true)}
            }
            override suspend fun location()=buildJsonObject{put("locationSupported",true);if(chosen.isNotEmpty())put("localPath",chosen)}
        }
        val wire=AccessWire{_,_,_->error("Phone path must not reach NAS")}
        val host=SyncHost(wire,SyncCoordinator(wire,native,{}))
        val params=buildJsonObject{put("method","sync.localSetLocation");put("folderId","photos");put("path","/storage/emulated/0/Documents");put("acceptExistingFiles",true)}
        host.invoke("rpc",params)
        assertEquals("/storage/emulated/0/Documents",chosen)
        assertFailsWith<IllegalArgumentException>{host.invoke("rpc",JsonObject(params.filterKeys{it!="folderId"}))}
        assertFailsWith<IllegalArgumentException>{host.invoke("rpc",JsonObject(params+("owner" to JsonPrimitive("other"))))}
        assertFalse(native.running)
    }
    @Test fun phoneLocationErrorsRemainActionableThroughBridge()=runTest {
        val bridge=MiniBridge("sync","scope",{"scope"},object:MiniHost{
            override suspend fun invoke(operation:String,params:JsonObject):JsonElement=error("sync_location_overlap")
        })
        val r=bridge.handle("""{"id":"location","operation":"rpc","params":{"method":"sync.localDirectories"}}""")
        assertEquals("sync_location_overlap",Json.parseToJsonElement(r).jsonObject.getValue("error").jsonObject.getValue("code").jsonPrimitive.content)
    }
    @Test fun missingNativeEngineCannotReportJoined() = runTest {
        val calls = mutableListOf<String>()
        val host = SyncHost(AccessWire { method, _, _ -> calls += method; buildJsonObject { put("revision", 0) } }, UnavailableSyncDevice)
        val status = host.invoke("rpc", buildJsonObject { put("method", "sync.status") }).jsonObject
        assertFalse(status.getValue("local").jsonObject.getValue("available").jsonPrimitive.boolean)
        assertFailsWith<IllegalStateException> { host.invoke("rpc", buildJsonObject { put("method", "sync.localJoin") }) }
        assertEquals(listOf("sync.status"), calls)
    }
    @Test fun bridgeCannotInjectOwnerOrEngineControls() = runTest {
        var calls = 0
        val host = SyncHost(AccessWire { _, _, _ -> calls++; buildJsonObject {} }, UnavailableSyncDevice)
        for (method in listOf("sync.enroll", "system.config", "users.list")) {
            assertFailsWith<IllegalArgumentException> { host.invoke("rpc", buildJsonObject { put("method", method) }) }
        }
        assertFailsWith<IllegalArgumentException> { host.invoke("rpc", buildJsonObject {
            put("method", "sync.configure"); put("operationId", "op"); put("expectedRevision",0)
            put("location",JsonNull);put("acceptExistingFiles",false);put("owner","other")
        }) }
        assertEquals(0,calls)
    }
    @Test fun reviewAndConfirmationAreSeparateAndHaveStrictInputs() = runTest {
        val calls = mutableListOf<Pair<String,Boolean>>()
        var support = false
        val host = SyncHost(AccessWire { method, _, mutation ->
            calls += method to mutation
            buildJsonObject { put("installed",true); if (support) put("canReviewRoot",true) }
        }, UnavailableSyncDevice)
        suspend fun capability() = host.invoke("rpc", buildJsonObject { put("method","sync.capability") })
            .jsonObject.getValue("rootReview").jsonPrimitive.boolean
        assertFalse(capability())
        support = true
        assertTrue(capability())
        val inspect = buildJsonObject {
            put("method","sync.reviewRoot"); put("operationId","op-42")
            putJsonObject("location") { put("spaceId","personal"); put("path","Photos") }
        }
        host.invoke("rpc", inspect)
        val confirmed = buildJsonObject {
            for ((key,value) in inspect) put(key,value)
            put("method","sync.configure"); put("expectedRevision",0)
            put("acceptExistingFiles",true); put("reuseProof","a".repeat(64))
        }
        host.invoke("rpc",confirmed)
        for (extra in listOf("owner", "folderId", "sessionId")) {
            assertFailsWith<IllegalArgumentException> { host.invoke("rpc",JsonObject(inspect + (extra to JsonPrimitive("other")))) }
        }
        for (invalid in listOf("reuseProof" to JsonPrimitive("short"),"acceptExistingFiles" to JsonPrimitive(false),
            "expectedRevision" to JsonPrimitive(1), "owner" to JsonPrimitive("other"))) {
            assertFailsWith<IllegalArgumentException> { host.invoke("rpc",JsonObject(confirmed + invalid)) }
        }
        assertEquals(listOf("sync.capability" to false, "sync.capability" to false,
            "sync.reviewRoot" to false, "sync.configure" to true), calls)
    }
    @Test fun ambiguousMutationIsNotAutomaticallyRepeated() = runTest {
        var attempts = 0
        val host = SyncHost(AccessWire { _, _, mutation -> assertTrue(mutation); attempts++; error("timeout") }, UnavailableSyncDevice)
        assertFailsWith<IllegalStateException> { host.invoke("rpc", buildJsonObject {
            put("method","sync.control");put("operationId","op");put("expectedRevision",1);put("operation","pause")
        }) }
        assertEquals(1,attempts)
    }
}
