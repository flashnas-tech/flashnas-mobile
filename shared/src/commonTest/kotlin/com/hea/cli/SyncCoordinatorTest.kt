package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.session.AuthorizationState
import com.hea.cli.common.session.AuthorizationStatus
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SyncCoordinatorTest {
    open class Native:SyncNative {
        var record:JsonObject?=null;var running=false;var applies=0;var starts=0;var scans=0
        override val available=true
        override val deviceName="phone"
        override fun newOperationId()="fixed-operation"
        override suspend fun saved()=record
        override suspend fun save(value:JsonObject){record=value}
        override suspend fun start():String{running=true;starts++;return "certificate"}
        override suspend fun apply(enrollment:JsonObject,paused:Boolean){applies++}
        override suspend fun status()=buildJsonObject{put("state",if(running)"waiting" else "engineUnavailable")}
        override suspend fun pause(paused:Boolean){running=!paused}
        override suspend fun scan(){scans++}
        override suspend fun stop(){running=false}
        override suspend fun files(path:String,page:Int)=buildJsonObject{}
        override suspend fun importFile()=buildJsonObject{}
        override suspend fun exportFile(path:String)=buildJsonObject{}
        override suspend fun removeFile(path:String)=buildJsonObject{}
    }
    private val status=buildJsonObject{put("available",true);put("revision",1);put("location",buildJsonObject{put("spaceId","sp_user");put("path","Sync")})}
    private val enrollment=buildJsonObject{put("enrollmentId","e");put("folderId","f");put("serverDeviceId","server");put("revision",2)}
    private fun sample(state: String, connected: Boolean = true, other: Boolean? = null) = buildJsonObject {
        put("folderId","f"); put("revision", 3); put("available",true); put("state",state)
        put("pendingFiles",0); put("pendingBytes",0)
        put("devices",buildJsonArray {
            add(buildJsonObject { put("enrollmentId","e"); put("connected",connected) })
            if (other != null) add(buildJsonObject { put("enrollmentId","other"); put("connected",other) })
        })
    }
    private open inner class ProgressNative : Native() {
        var saves = 0
        var reads = 0
        var locations = 0
        var samples = 0
        var miss = false
        init { record = buildJsonObject { put("enrollment",enrollment); put("paused",false) } }
        override suspend fun saved(): JsonObject? { reads++; return record }
        override suspend fun save(value: JsonObject) { saves++; record = value }
        override suspend fun location(): JsonObject { locations++; return buildJsonObject { put("localPath","Photos") } }
        override suspend fun status(): JsonObject {
            samples++
            if (miss) error("missed_sample")
            return buildJsonObject {
                put("state","upToDate"); put("connectionPath","direct")
                put("sendItems",0); put("receiveItems",0); put("pendingFiles",0); put("pendingBytes",0)
            }
        }
    }
    private val guest = AccountScope(ServerIdentity("nas-b"), "user")
    private inner class SharedNative : ProgressNative(), SharedSyncNative, SyncSummaryNative {
        var bulk: suspend () -> Unit = {}
        var installs = 0
        var pathProbes = 0
        var extra = emptyList<SyncSample>()
        var currentFolders = emptySet<JsonElement>()
        override suspend fun configureShared(ticket: String, request: JsonObject, wire: AccessWire) = error("unexpected")
        override suspend fun shared(id: String?) = true
        override suspend fun hasSharedWork() = true
        override suspend fun invalidateMember(scope: AccountScope) {}
        override suspend fun prepareRefresh(force: Boolean) = object : SharedRefresh {
            override suspend fun read() { bulk() }
            override suspend fun install(): Boolean { installs++; return true }
            override suspend fun additionalSamples(current: Set<JsonElement>): List<SyncSample> {
                currentFolders = current
                return extra
            }
        }
        override suspend fun summaryStatus() = super.status()
        override suspend fun status(): JsonObject { pathProbes++; return super.status() }
    }

    @Test fun slowSharedReadNeverOwnsTheSelectedFolderOrInstallsAfterInvalidation() = runTest {
        for (action in listOf("pause", "invalidate", "stop", "session", "cancel")) {
            val native = SharedNative()
            var current = true
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            native.bulk = { entered.complete(Unit); release.await() }
            val sync = SyncCoordinator(AccessWire { _,_,_ -> error("old_sample") },native,{ check(current) })
            val reading = async { runCatching { sync.summary() } }
            entered.await()
            withTimeout(1000) {
                when (action) {
                    "pause" -> sync.folder("f").pause(true)
                    "invalidate" -> sync.invalidateMember(guest)
                    "stop" -> sync.suspendEngine()
                    "session" -> current = false
                    "cancel" -> reading.cancelAndJoin()
                }
            }
            release.complete(Unit)
            when (action) {
                "cancel" -> assertTrue(reading.isCancelled)
                "session" -> assertTrue(reading.await().isFailure)
                else -> assertEquals(JsonPrimitive("waiting"),reading.await().getOrThrow()["state"])
            }
            assertEquals(0,native.installs)
            assertEquals(0,native.samples)
        }
    }

    @Test fun selectedLoginWithNoFoldersDoesNotOwnAnotherMembersUpToDateStatus() = runTest {
        val native = SharedNative()
        val original = native.record
        native.record = null
        fun actor(scope: AccountScope) = SyncParticipant(AuthorizationStatus(scope, 1, AuthorizationState.ALLOWED),
            "NAS", "same-name")
        val login = actor(AccountScope(ServerIdentity("nas-c"), "empty-user"))
        val first = actor(AccountScope(ServerIdentity("nas-a"), "user"))
        val second = actor(guest)
        val local = native.summaryStatus()
        fun member(actor: SyncParticipant, scope: AccountScope = actor.grant.scope) =
            SyncSample(local, enrollment, MemberObservation(scope, actor) { sample("upToDate") })
        val sync = SyncCoordinator(AccessWire { method, _, mutation ->
            assertEquals("sync.list", method)
            assertFalse(mutation)
            buildJsonObject { put("folders", JsonArray(listOf(sample("upToDate")))) }
        }, native) {}
        native.extra = listOf(member(second), member(first), member(first))
        assertTrue(sync.hasEnabledFolders()) // the original scheduling policy still admits shared work
        val foreign = sync.windowSummary()
        assertEquals(JsonPrimitive("upToDate"), foreign.status["state"])
        assertEquals(listOf(first, second), foreign.participants(login))
        assertEquals(setOf("joined", "state"), foreign.status.keys)
        assertEquals(foreign.status, sync.summary())
        native.record = original
        assertEquals(listOf(login, first, second), sync.windowSummary().participants(login))
        native.record = JsonObject(requireNotNull(original) + ("paused" to JsonPrimitive(true)))
        native.extra = listOf(member(second))
        assertEquals(listOf(second), sync.windowSummary().participants(login))
        val missing = SyncSample(buildJsonObject { put("state", "waiting") }, buildJsonObject {})
        native.extra = listOf(missing, member(first, guest))
        val unverified = sync.windowSummary()
        assertEquals(JsonPrimitive("waiting"), unverified.status["state"])
        assertTrue(unverified.participants(login).isEmpty())
    }

    @Test fun lateSharedObservationCannotReuseVerifiedIdentities() = runTest {
        val native = SharedNative()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        native.bulk = { entered.complete(Unit); release.await() }
        val sync = SyncCoordinator(AccessWire { _,_,_ -> error("old_sample") },native) {}
        val pending = async { sync.windowSummary() }
        entered.await()
        sync.invalidateMember(guest)
        release.complete(Unit)
        val stale = pending.await()
        assertFalse(stale.local)
        assertTrue(stale.members.isEmpty())
        assertEquals(JsonPrimitive("waiting"), stale.status["state"])
    }

    @Test fun sharedCompletionNeedsEveryAccountAndNeverPublishesTheirCounters() = runTest {
        val native = SharedNative()
        val local = native.summaryStatus()
        var reads = 0
        var lists = 0
        var reply: JsonObject? = sample("upToDate")
        val sync = SyncCoordinator(AccessWire { method,_,mutation ->
            assertEquals("sync.list",method); assertFalse(mutation); lists++
            buildJsonObject { put("folders",JsonArray(listOf(sample("upToDate")))) }
        },native,{})
        // Different NAS may legitimately assign identical folder/enrollment IDs.
        val first = SyncSample(local,enrollment,MemberObservation(guest) {
            reads++; reply ?: error("member_unavailable")
        })
        val second = SyncSample(local,enrollment,MemberObservation(AccountScope(guest.server,"second")) {
            sample("upToDate")
        })
        native.extra = listOf(first,second)
        suspend fun verify(expected: String) {
            val before = native.reads
            val notice = sync.summary()
            assertEquals(JsonPrimitive(true),notice["joined"])
            assertEquals(JsonPrimitive(expected),notice["state"])
            assertEquals(setOf("joined","state"),notice.keys)
            assertEquals(before + 1,native.reads)
            assertEquals(0,native.locations)
            assertEquals(0,native.pathProbes)
            assertEquals(0,native.saves)
        }
        verify("upToDate")
        assertEquals(setOf<JsonElement>(JsonPrimitive("f")),native.currentFolders)
        val wrong = buildJsonObject { put("enrollmentId","foreign"); put("connected",true) }
        for (invalid in listOf(null,sample("waiting"),sample("upToDate",false),sample("upToDate",other=true),
            JsonObject(sample("upToDate") - "pendingBytes"),
            JsonObject(sample("upToDate") + ("devices" to JsonArray(listOf(wrong)))),
            JsonObject(sample("upToDate") + ("revision" to JsonPrimitive(2))))) {
            reply = invalid
            verify("waiting")
        }
        reply = sample("scanning")
        verify("scanning")
        reply = sample("syncing")
        verify("syncing")
        reply = JsonObject(sample("upToDate") + ("revision" to JsonPrimitive(12)))
        verify("upToDate")
        reply = sample("upToDate")
        verify("waiting")
        assertEquals(reads,lists)
        native.record = null
        val priorLists = lists
        reply = JsonObject(sample("upToDate") + ("revision" to JsonPrimitive(12)))
        verify("upToDate")
        assertTrue(native.currentFolders.isEmpty())
        native.extra = listOf(first.copy(local=JsonObject(local + ("pendingBytes" to JsonPrimitive(2)))))
        verify("waiting")
        val previous = reads
        native.extra = listOf(first.copy(local=buildJsonObject { put("state","scanning") }))
        verify("scanning")
        assertEquals(previous,reads)
        assertEquals(priorLists,lists)
    }

    @Test fun pauseOrDisconnectStopsTheNextDedicatedReadAndDropsLateCompletion() = runTest {
        for (blockList in listOf(true,false)) {
            val native = SharedNative()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var reads = 0
            val sync = SyncCoordinator(AccessWire { _,_,_ ->
                if (blockList) { entered.complete(Unit); release.await() }
                buildJsonObject { put("folders",JsonArray(listOf(sample("upToDate")))) }
            },native,{})
            val entry = SyncSample(native.summaryStatus(),enrollment,MemberObservation(guest) {
                reads++; entered.complete(Unit); release.await(); sample("upToDate")
            })
            native.extra = listOf(entry,entry)
            val result = async { sync.summary() }
            entered.await()
            withTimeout(1000) { sync.invalidateMember(guest) }
            release.complete(Unit)
            assertEquals(JsonPrimitive("waiting"),result.await()["state"])
            assertEquals(if (blockList) 0 else 1,reads)
        }
    }

    @Test fun invalidListCannotObserveEvenTheFirstRowOrConfirmTheSummary() = runTest {
        val native = ProgressNative().apply { running = true }
        val healthy = JsonObject(sample("upToDate") + ("revision" to JsonPrimitive(9)))
        val absent = JsonObject(healthy + mapOf("state" to JsonPrimitive("waiting"), "devices" to JsonArray(emptyList())))
        var reply = buildJsonObject {}
        val wire = AccessWire { method, _, mutation ->
            assertEquals("sync.list",method); assertFalse(mutation)
            reply
        }
        val sync = SyncCoordinator(wire,native,{})
        val host = SyncHost(wire,sync)
        val list = buildJsonObject { put("method","sync.list") }
        fun batch(vararg rows: JsonElement) = buildJsonObject { put("folders",JsonArray(rows.toList())) }
        for (invalid in listOf(batch(absent,healthy),batch(healthy,absent),batch(absent,JsonNull),
            batch(absent,JsonObject(healthy - "folderId")),
            batch(absent,JsonObject(healthy + ("folderId" to JsonPrimitive("bad/name")))),
            batch(absent,JsonObject(healthy + ("folderId" to JsonPrimitive(123)))),
            JsonObject(batch(absent) + ("error" to JsonPrimitive("unavailable"))),
            JsonObject(batch(absent) + ("available" to JsonPrimitive(false))))) {
            reply = invalid
            val before = native.reads
            assertFailsWith<IllegalStateException> { host.invoke("rpc",list) }
            assertEquals(before,native.reads)
            assertTrue(native.running)
            assertEquals(0,native.saves)
            assertEquals(JsonPrimitive("waiting"),sync.summary()["state"])
            assertEquals(enrollment,native.record?.get("enrollment"))
        }
        reply = batch(healthy)
        assertEquals(JsonPrimitive("upToDate"),sync.summary()["state"])
        // Neither older observations nor a contradictory absence at the same
        // revision can forget the registration or announce a stale completion.
        for (revision in listOf(3,9)) {
            reply = batch(JsonObject(absent + ("revision" to JsonPrimitive(revision))))
            host.invoke("rpc",list)
            assertTrue(native.running)
            assertEquals(0,native.saves)
        }
        reply = batch(sample("upToDate"))
        assertEquals(JsonPrimitive("waiting"),host.invoke("rpc",list).jsonObject.getValue("folders")
            .jsonArray.single().jsonObject.getValue("local").jsonObject["state"])
        assertEquals(JsonPrimitive("waiting"),sync.summary()["state"])
        reply = batch(JsonObject(absent + ("revision" to JsonPrimitive(10))))
        host.invoke("rpc",list)
        assertFalse(native.running)
        assertNull(native.record?.get("enrollment"))
        assertEquals(1,native.saves)
    }

    @Test fun unavailableOrMalformedDirectoryDoesNotRemoveOrConfirmAMember() = runTest {
        val native = ProgressNative().apply { running = true }
        val absent = JsonObject(sample("waiting") + ("devices" to JsonArray(emptyList())))
        val connected = sample("waiting",other=false)
        var detail = absent
        val wire = AccessWire { method, params, mutation ->
            assertEquals("sync.status",method); assertFalse(mutation)
            assertEquals(setOf("folderId"),params.keys)
            detail
        }
        val sync = SyncCoordinator(wire,native,{})
        val host = SyncHost(wire,sync)
        val params = buildJsonObject { put("method","sync.status"); put("folderId","f") }
        val other = buildJsonObject { put("enrollmentId","other"); put("connected",false) }
        for (invalid in listOf("error","applying","rootUnavailable","engineUnavailable","disabled","unknown","upToDate").map {
            JsonObject(absent + ("state" to JsonPrimitive(it)))
        } + listOf(JsonObject(absent - "state"), JsonObject(absent + ("error" to JsonPrimitive("invalid"))),
            JsonObject(connected + ("error" to JsonPrimitive("invalid"))),
            JsonObject(absent + ("devices" to JsonArray(listOf(other,other)))),
            JsonObject(absent + ("devices" to JsonArray(listOf(JsonNull)))),
            JsonObject(connected + ("devices" to JsonArray(connected.getValue("devices").jsonArray + other))),
            JsonObject(connected + ("devices" to JsonArray(connected.getValue("devices").jsonArray + JsonNull))),
            JsonObject(connected + ("devices" to JsonArray(connected.getValue("devices").jsonArray +
                buildJsonObject { put("enrollmentId","x");put("connected","true") }))))) {
            detail = invalid
            val state = host.invoke("rpc",params).jsonObject.getValue("local").jsonObject["state"]
            assertNotEquals(JsonPrimitive("upToDate"),state)
            assertTrue(native.running)
            assertEquals(0,native.saves)
            assertEquals(enrollment,native.record?.get("enrollment"))
        }
    }

    @Test fun completionNeedsTheSameLiveEnrollmentAndNasObservation() = runTest {
        val native = ProgressNative()
        var snapshot = sample("scanning")
        var reads = 0
        val sync = SyncCoordinator(AccessWire { method, _, mutation ->
            assertEquals("sync.list",method); assertFalse(mutation); reads++
            buildJsonObject { put("folders",JsonArray(listOf(snapshot))) }
        },native,{})
        val folder = sync.folder("f")
        val checking = folder.observedStatus(snapshot)
        assertEquals(JsonPrimitive("scanning"),checking["state"])
        assertEquals(JsonPrimitive("direct"),checking["connectionPath"])
        assertFalse("sendItems" in checking)
        assertEquals(1,native.reads); assertEquals(1,native.samples); assertEquals(1,native.locations)
        assertEquals(JsonPrimitive("waiting"),sync.localFolders().single().jsonObject["state"])
        assertEquals(0,reads)
        assertEquals(JsonPrimitive("scanning"),sync.summary()["state"])
        assertEquals(1,reads)
        assertEquals(3,native.reads); assertEquals(3,native.samples); assertEquals(2,native.locations)
        snapshot = sample("upToDate")
        assertEquals(JsonPrimitive("upToDate"),sync.summary()["state"])
        assertEquals(JsonPrimitive("waiting"),folder.observedStatus(sample("waiting"))["state"])
        assertEquals(JsonPrimitive("waiting"),folder.observedStatus(sample("upToDate",connected=false))["state"])
        for (key in listOf("pendingFiles", "pendingBytes", "revision", "devices")) {
            assertEquals(JsonPrimitive("waiting"),folder.observedStatus(JsonObject(snapshot - key))["state"],key)
        }
        for (change in listOf("pendingFiles" to JsonPrimitive("0"), "pendingBytes" to JsonPrimitive(-1),
            "revision" to JsonPrimitive(1), "available" to JsonPrimitive(false))) {
            assertEquals(JsonPrimitive("waiting"),folder.observedStatus(JsonObject(snapshot + change))["state"])
        }
        snapshot = JsonObject(snapshot + ("pendingBytes" to JsonPrimitive(5)))
        val transferring = sync.summary()
        assertEquals(JsonPrimitive("syncing"),transferring["state"])
        assertFalse("pendingFiles" in transferring)
        snapshot = JsonObject(snapshot + mapOf("folderId" to JsonPrimitive("other"), "devices" to JsonArray(emptyList())))
        assertFailsWith<IllegalStateException> { folder.observedStatus(snapshot) }
        assertEquals(JsonPrimitive("waiting"),sync.summary()["state"])
        assertEquals(enrollment,native.record?.get("enrollment"))
        val before = reads
        native.miss = true
        assertEquals(JsonPrimitive("waiting"),sync.summary()["state"])
        assertEquals(before,reads)
        native.record = null
        assertEquals(JsonPrimitive("disabled"),sync.summary()["state"])
        assertEquals(JsonPrimitive(false),folder.observedStatus(sample("upToDate"))["joined"])
        assertEquals(0,native.saves)
    }

    @Test fun otherPhonesNeverProveOrMaskCompletionAcrossListDetailAndNotice() = runTest {
        val native = ProgressNative()
        var aggregate = sample("waiting", other = false)
        var member: JsonObject? = null
        var queries = 0
        var confirmations = 0
        val wire = AccessWire { method, params, mutation ->
            assertFalse(mutation)
            when {
                method == "sync.list" -> {
                    assertTrue(params.isEmpty()); queries++
                    buildJsonObject { put("folders",JsonArray(listOf(aggregate))) }
                }
                method == "sync.status" && params.keys == setOf("folderId") -> {
                    assertEquals(JsonPrimitive("f"),params["folderId"]); queries++; aggregate
                }
                else -> {
                    assertEquals("sync.status",method)
                    assertEquals(JsonObject(enrollment - "revision"),params)
                    confirmations++
                    member ?: error("old_server")
                }
            }
        }
        val sync = SyncCoordinator(wire,native,{})
        val host = SyncHost(wire,sync)
        suspend fun verify(state: String, extra: Boolean) {
            val start = confirmations
            val before = queries
            val reads = native.reads
            val locations = native.locations
            val list = host.invoke("rpc",buildJsonObject { put("method","sync.list") }).jsonObject
            val detail = host.invoke("rpc",buildJsonObject { put("method","sync.status"); put("folderId","f") }).jsonObject
            val entry = list.getValue("folders").jsonArray.single().jsonObject
            assertEquals(aggregate,entry["server"])
            assertEquals(entry,detail)
            val local = detail.getValue("local").jsonObject
            assertEquals(JsonPrimitive(state),local["state"])
            val notice = sync.summary()
            assertEquals(JsonPrimitive(state),notice["state"])
            if (state != "upToDate") {
                assertFalse("pendingFiles" in notice)
                assertFalse("sendItems" in local)
                assertFalse("receiveItems" in local)
            }
            assertEquals(before + 3,queries)
            assertEquals(start + (if (extra) 3 else 0),confirmations)
            assertEquals(reads + 3,native.reads)
            assertEquals(locations + 2,native.locations)
            assertEquals(0,native.saves)
            assertEquals(enrollment,native.record?.get("enrollment"))
        }
        for (other in listOf(true,false)) for (state in listOf("waiting","syncing")) {
            aggregate = sample(state,other=other)
            member = sample("upToDate")
            verify("upToDate",true)
            for (invalid in listOf(null, sample("waiting"), sample("upToDate",false), sample("upToDate",other=other),
                JsonObject(sample("upToDate") - "pendingBytes"),
                JsonObject(sample("upToDate") - "revision"),
                JsonObject(sample("upToDate") + ("revision" to JsonPrimitive(2))),
                JsonObject(sample("upToDate") + ("revision" to JsonPrimitive("3"))),
                JsonObject(sample("upToDate") + ("error" to JsonPrimitive("unavailable"))),
                JsonObject(sample("upToDate") + ("folderId" to JsonPrimitive("other"))),
                JsonObject(sample("upToDate") + ("devices" to JsonArray(listOf(buildJsonObject {
                    put("enrollmentId","stale");put("connected",true)
                })))))) {
                member = invalid
                verify("waiting",true)
            }
            member = sample("syncing")
            verify("syncing",true)
        }
        member = sample("upToDate")
        aggregate = sample("waiting",connected=false,other=true)
        verify("waiting",false)
        aggregate = sample("scanning",other=false)
        verify("scanning",false)
        aggregate = JsonObject(sample("waiting",other=false) + ("pendingFiles" to JsonPrimitive(1)))
        verify("syncing",false)
        aggregate = sample("upToDate",other=true)
        verify("upToDate",false)
    }

    @Test fun slowListOrMemberCannotBlockPauseOrPublishLateCompletion() = runTest {
        for (channel in listOf("summary-list", "summary-member", "detail-member")) {
            val native = ProgressNative()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val aggregate = sample("waiting", other=false)
            val sync = SyncCoordinator(AccessWire { method, _, _ ->
                if (method == "sync.list" && channel != "summary-list") {
                    buildJsonObject { put("folders",JsonArray(listOf(aggregate))) }
                } else {
                    entered.complete(Unit); release.await()
                    if (method == "sync.list") buildJsonObject { put("folders",JsonArray(listOf(sample("upToDate")))) }
                    else sample("upToDate")
                }
            },native,{})
            val folder = sync.folder("f")
            val request = async { runCatching {
                if (channel == "detail-member") folder.observedStatus(aggregate) else sync.summary()
            } }
            entered.await()
            withTimeout(1000) { folder.pause(true) }
            release.complete(Unit)
            val result = request.await()
            if (channel == "detail-member") assertTrue(result.isFailure) else {
                assertEquals(JsonPrimitive("waiting"),result.getOrThrow()["state"])
                assertFalse("pendingFiles" in result.getOrThrow())
            }
            assertEquals(JsonPrimitive("paused"),sync.summary()["state"])
            assertEquals(1,native.samples)
            assertEquals(JsonPrimitive("waiting"),folder.pause(false)["state"])
            assertEquals(JsonPrimitive("waiting"),folder.scan()["state"])
            assertEquals(JsonPrimitive("waiting"),folder.join()["state"])
        }
    }

    @Test fun staleSessionOrCancelledMemberDoesNotAffectReopenedAccount() = runTest {
        for (cancel in listOf(true,false)) {
            var generation = 1
            val native = ProgressNative()
            val sync = SyncCoordinator(AccessWire { _,_,_ ->
                if (cancel) throw CancellationException("closed")
                generation = 3
                sample("upToDate")
            }, native, { check(generation == 1) })
            val failure = runCatching { sync.folder("f").observedStatus(sample("waiting",other=true)) }.exceptionOrNull()
            if (cancel) assertIs<CancellationException>(failure) else assertIs<IllegalStateException>(failure)
            assertEquals(0,native.saves)
            assertEquals(enrollment,native.record?.get("enrollment"))
        }
    }

    @Test fun upgradeRegistersOriginalEnrollmentOnceAndOldNasReceivesOriginalContract()=runTest {
        val native=object : Native(){override val mobileId="stable"}
        native.record=buildJsonObject{put("enrollment",enrollment);put("paused",false)}
        val capable=JsonObject(status + mapOf("state" to JsonPrimitive("waiting"), "folderId" to JsonPrimitive("f"), "revision" to JsonPrimitive(2), "supportsMobileIdentity" to JsonPrimitive(true),
            "devices" to buildJsonArray{add(buildJsonObject{put("enrollmentId","e")})}))
        val writes=mutableListOf<JsonObject>()
        val sync=SyncCoordinator(AccessWire{method,params,_->
            when(method){
                "sync.status" -> capable
                "sync.identifyMobile" -> {writes+=params;buildJsonObject{put("registered",true)}}
                else -> error(method)
            }
        },native,{})
        sync.resume();sync.resume()
        assertEquals("e",writes.single()["enrollmentId"]?.jsonPrimitive?.content)
        assertEquals("stable",writes.single()["mobileId"]?.jsonPrimitive?.content)
        assertEquals(enrollment,native.record?.get("enrollment"))
        for (modern in listOf(false,true)){
            native.record=null
            val join=SyncCoordinator(AccessWire{method,params,_->
                if(method=="sync.status") { if(modern)capable else status }
                else { assertEquals(modern,params.containsKey("mobileId")); enrollment }
            },native,{})
            join.join()
        }
    }
    @Test fun responseLossRetriesSameIntentAndStopsUnpairedEngine()=runTest {
        val native=Native();val sent=mutableListOf<JsonObject>();var fail=true
        val sync=SyncCoordinator(AccessWire{method,params,_->if(method=="sync.status")status else {sent+=params;if(fail){fail=false;error("timeout")};enrollment}},native,{})
        assertFailsWith<IllegalStateException>{sync.join()};assertFalse(native.running)
        assertNotNull(native.record?.get("pending"));assertEquals(0,native.applies)
        sync.join();assertEquals(sent[0],sent[1]);assertEquals(1,native.applies)
        assertEquals(true,sync.status()["joined"]?.jsonPrimitive?.boolean)
    }
    @Test fun engineRollbackPreservesTheFirstFailureAndRetriesOnlyTheSavedEnrollment() = runTest {
        for (action in listOf("new", "resume", "join", "scan", "continue")) {
            val failure = if (action == "scan") CancellationException("cancelled") else IllegalStateException("apply")
            val rollback = IllegalStateException("stop")
            var stops = 0
            var registrations = 0
            var failing = true
            val native = object : Native() {
                override suspend fun apply(enrollment: JsonObject, paused: Boolean) {
                    assertEquals(this@SyncCoordinatorTest.enrollment, enrollment)
                    if (failing) throw failure
                    super.apply(enrollment, paused)
                }
                override suspend fun stop() {
                    super.stop()
                    stops++
                    throw rollback
                }
            }
            if (action != "new") native.record = buildJsonObject {
                put("enrollment", enrollment)
                put("paused", action == "continue")
            }
            val sync = SyncCoordinator(AccessWire { method, _, _ ->
                when (method) {
                    "sync.status" -> status
                    "sync.enroll" -> { registrations++; enrollment }
                    else -> error("unexpected call")
                }
            }, native, {})
            val actual = assertFailsWith<Exception> {
                when (action) {
                    "resume" -> sync.resume()
                    "scan" -> sync.scan()
                    "continue" -> sync.pause(false)
                    else -> sync.join()
                }
            }
            assertSame(failure, actual)
            // Coroutine stack-trace recovery can copy the exception crossing withContext.
            val cleanup = assertIs<IllegalStateException>(actual.suppressedExceptions.single())
            assertEquals(rollback.message, cleanup.message)
            assertTrue(cleanup === rollback || cleanup.cause === rollback)
            assertEquals(1, stops)
            assertFalse(native.running)
            assertEquals(enrollment, native.record?.get("enrollment"))
            assertEquals(0, native.scans)
            failing = false
            sync.resume()
            assertTrue(native.running)
            assertEquals(1, native.applies)
            assertEquals(if (action == "new") 1 else 0, registrations)
        }
    }
    @Test fun pauseSurvivesLifecycleAndScanCannotOverrideIt()=runTest {
        val native=Native();native.record=buildJsonObject{put("enrollment",enrollment);put("paused",false)}
        val sync=SyncCoordinator(AccessWire{_,_,_->status},native,{})
        sync.resume();sync.pause(true);val starts=native.starts
        sync.resume();assertEquals(starts,native.starts);assertFalse(native.running)
        assertEquals("paused",sync.status()["state"]?.jsonPrimitive?.content)
        assertFailsWith<IllegalStateException>{sync.scan()};assertEquals(0,native.scans)
        sync.pause(false);assertTrue(native.running)
    }
    @Test fun failedRemoteRevokeNeverClaimsStoppedOrRejoins()=runTest {
        val native=Native();native.record=buildJsonObject{put("enrollment",enrollment);put("paused",false)};native.running=true
        val sync=SyncCoordinator(AccessWire{method,_,_->if(method=="sync.status")status else error("offline")},native,{})
        assertFailsWith<IllegalStateException>{sync.leave()};assertFalse(native.running)
        assertNotNull(native.record?.get("pendingRevoke"));sync.resume();assertFalse(native.running)
        assertFailsWith<IllegalStateException>{sync.join()}
    }
    @Test fun leavingWhileNasOfflineStaysStoppedAfterRestart()=runTest {
        val native=Native();native.record=buildJsonObject{put("enrollment",enrollment);put("paused",false)}
        val sync=SyncCoordinator(AccessWire{_,_,_->error("offline")},native,{})
        assertFailsWith<IllegalStateException>{sync.leave()}
        sync.resume();assertFalse(native.running)
        assertFailsWith<IllegalStateException>{sync.pause(false)}
        assertFailsWith<IllegalStateException>{sync.join()}
    }
    @Test fun failedStatusBeforePairingStopsEngine()=runTest {
        val native=Native();val sync=SyncCoordinator(AccessWire{_,_,_->error("offline")},native,{})
        assertFailsWith<IllegalStateException>{sync.join()};assertFalse(native.running)
    }
    @Test fun remoteRevocationStopsEngineButUnavailableSnapshotDoesNotForgetPairing()=runTest {
        val native=Native();native.record=buildJsonObject{put("enrollment",enrollment);put("paused",false)};native.running=true
        val sync=SyncCoordinator(AccessWire{_,_,_->status},native,{})
        sync.observeServer(buildJsonObject{put("available",false);put("devices",JsonArray(emptyList()))})
        assertTrue(native.running);assertNotNull(native.record?.get("enrollment"))
        for (revision in listOf(JsonPrimitive(1),JsonPrimitive("3"),JsonNull)) {
            sync.observeServer(buildJsonObject { put("folderId","f"); put("available",true); put("revision",revision); put("devices",JsonArray(emptyList())) })
            assertTrue(native.running); assertNotNull(native.record?.get("enrollment"))
        }
        sync.observeServer(buildJsonObject{put("available",true);put("revision",3);put("devices",JsonArray(emptyList()))})
        assertTrue(native.running); assertNotNull(native.record?.get("enrollment"))
        sync.observeServer(buildJsonObject{put("folderId","f");put("available",true);put("state","waiting");put("revision",3);put("devices",JsonArray(emptyList()))})
        assertFalse(native.running);assertNull(native.record?.get("enrollment"))
    }
    @Test fun scopeChangeBeforeEnrollmentReplyNeverAppliesTrust()=runTest {
        val native=Native();var active=true
        val sync=SyncCoordinator(AccessWire{method,_,_->if(method=="sync.status")status else{active=false;enrollment}},native,{check(active){"session_closed"}})
        assertFailsWith<IllegalStateException>{sync.join()};assertEquals(0,native.applies);assertFalse(native.running)
    }
    @Test fun rejectedJoinCanBeRetriedButTimeoutKeepsOriginalIntent()=runTest {
        val native=Native();var conflict=true;val sent=mutableListOf<JsonObject>()
        val sync=SyncCoordinator(AccessWire{method,params,_->
            if(method=="sync.status")JsonObject(status+("revision" to JsonPrimitive(if(conflict)1 else 3)))
            else {sent+=params;if(conflict){conflict=false;throw SyncRevisionConflict()};enrollment}
        },native,{})
        assertFailsWith<SyncRevisionConflict>{sync.join()};assertFalse(native.running)
        assertNull(native.record?.get("pending"))
        sync.resume();assertFalse(native.running)
        sync.join();assertEquals(3,sent.last().getValue("expectedRevision").jsonPrimitive.int)
    }
    @Test fun revokeConflictKeepsStoppedAndRetriesWithFreshRevision()=runTest {
        val native=Native();native.record=buildJsonObject{put("enrollment",enrollment);put("paused",false)}
        var revision=2;var rejected=true;val requests=mutableListOf<JsonObject>()
        val sync=SyncCoordinator(AccessWire{method,params,_->
            if(method=="sync.status")JsonObject(status+("revision" to JsonPrimitive(revision)))
            else {requests+=params;if(rejected){rejected=false;revision=3;throw SyncRevisionConflict()};status}
        },native,{})
        assertFailsWith<SyncRevisionConflict>{sync.leave()};sync.resume();assertFalse(native.running)
        assertNull(native.record?.get("pendingRevoke"));assertNotNull(native.record?.get("leaving"))
        sync.leave();assertEquals(3,requests.last().getValue("expectedRevision").jsonPrimitive.int)
        assertNull(native.record?.get("enrollment"))
    }
    @Test fun pausedJoinCannotRestartEngine()=runTest {
        val native=Native();native.record=buildJsonObject{put("enrollment",enrollment);put("paused",true)}
        val sync=SyncCoordinator(AccessWire{_,_,_->status},native,{})
        sync.join();assertFalse(native.running);assertEquals(0,native.applies)
    }


    class MultiNative: Native() {
        var selected=""
        val records=mutableMapOf<String,JsonObject>()
        val active=mutableSetOf<String>()
        var operations=0
        override suspend fun select(folderId:String?) {selected=folderId ?: ""}
        override suspend fun folders()=records.keys.toList()
        override suspend fun saved()=records[selected]
        override suspend fun save(value:JsonObject){records[selected]=value}
        override fun newOperationId()="operation-${++operations}"
        override suspend fun apply(enrollment:JsonObject,paused:Boolean){active+=selected}
        override suspend fun stop(){active-=selected}
        override suspend fun shutdown(){active.clear()}
        override suspend fun status()=buildJsonObject{put("state",if(selected in active)"waiting" else "engineUnavailable")}
    }
    @Test fun coldStartChecksIntentWithoutQueryingTheStoppedEngine()=runTest {
        val native = object : Native() { override suspend fun status():JsonObject = error("engine not running") }
        val sync = SyncCoordinator(AccessWire { _,_,_ -> error("no network") },native,{})
        assertFalse(sync.hasEnabledFolders())
        native.record = buildJsonObject { put("enrollment",enrollment); put("paused",false) }
        assertTrue(sync.hasEnabledFolders())
        for (change in listOf(mapOf("paused" to JsonPrimitive(true)), mapOf("leaving" to JsonPrimitive("op")), mapOf("pendingRevoke" to JsonPrimitive("op")))) {
            native.record = JsonObject(mapOf("enrollment" to enrollment) + change)
            assertFalse(sync.hasEnabledFolders())
        }
    }
    @Test fun phoneLocationRejoinPreservesExplicitChoiceAndPauseAcrossUpgrade() = runTest {
        val path = "/phone/old"
        val marker = "1d64dae9-5a61-4f33-a982-18b9503fcccb"
        val native = object : Native() {
            override val mobileId = "stable-phone"
            var bound = false
            var serial = 0
            override fun newOperationId() = "op-${++serial}"
            override suspend fun folders() = if (record == null) emptyList() else listOf("f")
            override suspend fun location() = buildJsonObject {
                put("locationBound", bound)
                if (bound) put("localPath",path)
            }
            override suspend fun setLocation(path: String, acceptExisting: Boolean, previousMarker: String?): JsonObject {
                require(path == "/phone/old" && !acceptExisting && previousMarker == marker)
                bound = true
                return location()
            }
            override suspend fun start(): String { check(bound); return super.start() }
        }
        val mutations = mutableListOf<Pair<String,JsonObject>>()
        val wire = AccessWire { method, params, _ ->
            assertEquals(JsonPrimitive("f"), params["folderId"])
            assertFalse(params.toString().contains(path) || params.toString().contains(marker))
            if (method != "sync.status") mutations += method to params
            when (method) {
                "sync.status" -> JsonObject(status + mapOf("folderId" to JsonPrimitive("f"),
                    "supportsMobileIdentity" to JsonPrimitive(true)))
                "sync.enroll" -> enrollment
                "sync.revoke" -> buildJsonObject {}
                else -> error(method)
            }
        }
        fun open() = SyncCoordinator(wire, native, {})
        val first = open().folder("f")
        assertFailsWith<IllegalArgumentException> { first.setLocation(path, true, null) }
        assertTrue(mutations.isEmpty())
        first.setLocation(path, false, marker)
        first.join()
        first.pause(true)
        val restarted = open()
        restarted.resume()
        val same = restarted.folder("f")
        assertEquals(JsonPrimitive("paused"), same.status()["state"])
        assertEquals(JsonPrimitive(path), same.status()["localPath"])
        assertEquals(JsonPrimitive(true), same.status()["joined"])
        assertFalse(native.running)
        assertEquals(1, mutations.size)
        same.pause(false)
        assertTrue(native.running)
        same.leave()
        assertFalse(native.running)
        val next = open()
        next.resume()
        val original = next.folder("f")
        assertEquals(JsonPrimitive(false), original.status()["joined"])
        assertEquals(JsonPrimitive(path), original.status()["localPath"])
        assertFalse(native.running)
        original.join()
        assertTrue(native.running)
        assertEquals(listOf("sync.enroll", "sync.revoke", "sync.enroll"), mutations.map { it.first })
        assertEquals(3, mutations.map { it.second["operationId"] }.distinct().size)
        assertTrue(mutations.filter { it.first == "sync.enroll" }.all { it.second["mobileId"] == JsonPrimitive("stable-phone") })
    }

    @Test fun foldersJoinPauseLeaveAndResumeIndependently()=runTest {
        val native=MultiNative();val requests=mutableListOf<Pair<String,JsonObject>>()
        val sync=SyncCoordinator(AccessWire{method,p,_->
            requests+=method to p
            val folder=p.getValue("folderId").jsonPrimitive.content
            if(method=="sync.enroll")JsonObject(enrollment+mapOf("folderId" to JsonPrimitive(folder),"enrollmentId" to JsonPrimitive("e-$folder")))
            else JsonObject(status+("folderId" to JsonPrimitive(folder)))
        },native,{})
        val a=sync.folder("a");val b=sync.folder("b")
        a.join();b.join();assertEquals(setOf("a","b"),native.active)
        a.pause(true);assertEquals(setOf("b"),native.active)
        sync.suspendEngine();sync.resume();assertEquals(setOf("b"),native.active)
        assertEquals("paused",a.status()["state"]?.jsonPrimitive?.content)
        a.leave();assertEquals(setOf("b"),native.active)
        assertFalse(a.status().getValue("joined").jsonPrimitive.boolean)
        assertTrue(b.status().getValue("joined").jsonPrimitive.boolean)
        assertEquals("a",requests.last{it.first=="sync.revoke"}.second.getValue("folderId").jsonPrimitive.content)
    }
    @Test fun revokingOneFolderDoesNotRemoveOtherMemberships()=runTest {
        val native=MultiNative()
        for(id in listOf("a","b"))native.records[id]=buildJsonObject{put("enrollment",JsonObject(enrollment+("folderId" to JsonPrimitive(id))));put("paused",false)}
        val sync=SyncCoordinator(AccessWire{_,_,_->status},native,{})
        sync.resume();sync.folder("a").observeServer(buildJsonObject{put("folderId","a");put("state","waiting");put("available",true);put("revision",3);put("devices",JsonArray(emptyList()))})
        assertEquals(setOf("b"),native.active)
        assertNotNull(native.records["b"]?.get("enrollment"));assertNull(native.records["a"]?.get("enrollment"))
    }
}
