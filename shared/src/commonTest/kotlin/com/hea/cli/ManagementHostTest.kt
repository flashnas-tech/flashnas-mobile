package com.hea.cli
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ManagementHostTest {
    private class Wire(val role:String="admin"):ManagementWire {
        val calls=mutableListOf<Triple<String,JsonObject,Boolean>>()
        override fun sha256(value:String)="digest:$value"
        override suspend fun call(method:String,params:JsonObject,mutation:Boolean):JsonObject {
            calls+=Triple(method,params,mutation)
            return Json.parseToJsonElement(when(method){
                "storage.spaces" -> """{"spaces":[{"spaceId":"sp_host_root","kind":"direct"},{"spaceId":"sp_user","kind":"personal"}]}"""
                "storage.scanSchedule", "storage.setScanSchedule" -> """{"defaultSeconds":300,"intervalSeconds":60,"internal":"ignored"}"""
                "users.me" -> """{"role":"$role"}"""
                "users.list" -> """{"users":[{"role":"member","userId":"abc123"}],"unassignedUserIds":["abc123"]}"""
                "users.configurePersonalSpace" -> """{"personalRoot":"/not-for-js/abc"}"""
                "users.preAuth" -> """{"algorithm":"challenge_v1","salt":"s","preAuthId":"c"}"""
                "users.sessions" -> """{"sessions":[{"sessionId":"current","current":true}]}"""
                "gateway.history" -> """{"items":[{"id":"t1","bytes":12},{"id":"t2","bytes":160572},{"id":"t3"},{"id":"t4","bytes":0}],"pagination":{"hasMore":true}}"""
                "search.query" -> """{"items":[{"kind":"transfer","transfer":{"id":"t1","direction":"download","target":{"albumId":"a1","name":"Family"},"bytes":12,"state":"completed"}}],"pagination":{"hasMore":true}}"""
                else -> "{}"
            }).jsonObject
        }
    }
    @Test fun sectionFailureRetainsOtherSectionButNeverSwallowsAuthentication()=runTest {
        var failure="service_unavailable"
        val wire=object:ManagementWire {
            override fun sha256(value:String)=value
            override suspend fun call(method:String,params:JsonObject,mutation:Boolean):JsonObject {
                if(method=="users.loginHistory")error(failure)
                return Json.parseToJsonElement("""{"sessions":[{"sessionId":"own","current":true}]}""").jsonObject
            }
        }
        val host=ManagementHost(wire)
        val params=buildJsonObject {put("method","management.loginDevices")}
        val result=host.invoke("rpc",params).jsonObject
        assertEquals(1,result["sessions"]!!.jsonArray.size)
        assertTrue(result["activityFailed"]!!.jsonPrimitive.boolean)
        assertFalse(result["sessionsFailed"]!!.jsonPrimitive.boolean)
        failure="authentication_required"
        assertFailsWith<IllegalStateException>{host.invoke("rpc",params)}
    }
    @Test fun scanScheduleIsScopedValidatedAndNonReplayable() = runTest {
        val wire = Wire()
        val host = ManagementHost(wire)
        suspend fun call(seconds: JsonElement) = host.invoke("rpc", buildJsonObject {
            put("method", "management.setScanSchedule"); put("intervalSeconds", seconds); put("userId", "other")
        })
        for (invalid in listOf(JsonPrimitive("1"), JsonPrimitive(0), JsonPrimitive(0.1), JsonPrimitive(31536001))) {
            assertFailsWith<IllegalArgumentException> { call(invalid) }
        }
        assertTrue(wire.calls.isEmpty())
        assertEquals(setOf("intervalSeconds","defaultSeconds"),call(JsonPrimitive(60)).jsonObject.keys)
        assertEquals(Triple("storage.setScanSchedule",buildJsonObject { put("intervalSeconds",60) },true),wire.calls.single())
        host.invoke("rpc",buildJsonObject { put("method","management.scanSchedule") })
        assertEquals(Triple("storage.scanSchedule",buildJsonObject {},false),wire.calls.last())
    }
    @Test fun deviceHistoryForwardsOnlyOwnedSessionFilter()=runTest {
        val wire=Wire();ManagementHost(wire).invoke("rpc",buildJsonObject {put("method","management.loginHistory");put("sessionId","own");put("userId","other");put("page",2)})
        assertEquals(setOf("sessionId","pagination"),wire.calls.last().second.keys)
        assertEquals("own",wire.calls.last().second["sessionId"]!!.jsonPrimitive.content)
    }
    @Test fun watchingUsesAuthorizedDirectPathAndCannotOverrideOwner() = runTest {
        val wire = Wire("member"); val host = ManagementHost(wire)
        val target = buildJsonObject { put("spaceId","sp_host_root");put("path","Pictures") }
        host.invoke("rpc", buildJsonObject { put("method","management.watchDirectory");put("target",target);put("userId","other") })
        val call=wire.calls.last()
        assertEquals("storage.watchDirectory",call.first);assertTrue(call.third)
        assertEquals(setOf("target"),call.second.keys);assertEquals(target,call.second["target"])
        assertFailsWith<IllegalArgumentException> {
            host.invoke("rpc",buildJsonObject { put("method","management.watchDirectory");put("target",buildJsonObject { put("spaceId","sp_user");put("path","") }) })
        }
        assertFailsWith<IllegalArgumentException> {
            host.invoke("rpc",buildJsonObject { put("method","management.watchDirectory");put("target",buildJsonObject { put("spaceId","sp_host_root");put("path","../private") }) })
        }
        host.invoke("rpc",buildJsonObject { put("method","management.watchedDirectories");put("userId","other") })
        assertTrue(wire.calls.last().second.isEmpty());assertFalse(wire.calls.last().third)
    }
    @Test fun memberCannotCreateOrListUsers()=runTest {
        val wire=Wire("member");val host=ManagementHost(wire)
        for(method in listOf("management.users","management.createUser","management.browseDirectories","management.assignPersonalSpace"))
            assertFailsWith<IllegalStateException>{host.invoke("rpc",buildJsonObject{put("method",method)})}
        assertTrue(wire.calls.all{it.first=="users.me"})
    }
    @Test fun creationUsesChallengeAndNeverTransmitsPlainPasswordOrRole()=runTest {
        val wire=Wire();ManagementHost(wire).invoke("rpc",buildJsonObject{put("method","management.createUser");put("userName","family");put("password","secret");put("role","admin")})
        val call=wire.calls.last();assertEquals("users.create",call.first);assertTrue(call.third)
        assertFalse("password" in call.second);assertFalse("role" in call.second)
        assertFalse("nickname" in call.second)
        assertEquals("digest:ssecret",call.second["passwordVerifier"]!!.jsonPrimitive.content)
    }
    @Test fun emptyNicknameIsOmittedAndNonEmptyNicknameIsTrimmed()=runTest {
        val wire=Wire()
        for (nickname in listOf("", "  ", "  家人  ")) {
            ManagementHost(wire).invoke("rpc",buildJsonObject {
                put("method","management.createUser");put("userName","family");put("password","secret");put("nickname",nickname)
            })
            assertEquals(nickname.trim().takeIf { it.isNotBlank() }, wire.calls.last().second["nickname"]?.jsonPrimitive?.content)
        }
    }
    @Test fun adminAssignsOnlyExplicitTargetAndNeverReplaysOrReturnsHostRoot()=runTest {
        val wire=Wire();val host=ManagementHost(wire)
        val listed=host.invoke("rpc",buildJsonObject { put("method","management.users") }).jsonObject
        assertTrue(listed.getValue("canAssignPersonalSpace").jsonPrimitive.boolean)
        assertEquals("abc123",listed.getValue("unassignedUserIds").jsonArray.single().jsonPrimitive.content)
        val path="""D:\家庭 资料"""
        host.invoke("rpc",buildJsonObject {
            put("method","management.browseDirectories");put("path",path);put("offset",100);put("userId","other")
        })
        assertEquals(Triple("storage.browseDirectories",buildJsonObject { put("path",path);put("offset",100) },false),wire.calls.last())
        fun assign(id:String?)=buildJsonObject {
            put("method","management.assignPersonalSpace");id?.let { put("userId",it) }
            put("parentRoot",path);put("directoryName","家人");put("role","admin")
        }
        for(id in listOf(null,"","bad/id")) assertFailsWith<IllegalArgumentException> { host.invoke("rpc",assign(id)) }
        val result=host.invoke("rpc",assign("abc123")).jsonObject
        assertEquals(buildJsonObject { put("assigned",true) },result)
        val write=wire.calls.single { it.third }
        assertEquals("users.configurePersonalSpace",write.first)
        assertEquals(buildJsonObject { put("userId","abc123");put("parentRoot",path);put("directoryName","家人") },write.second)
    }
    @Test fun currentSessionCannotBeRevokedThroughWebPage()=runTest {
        val wire=Wire();assertFailsWith<IllegalArgumentException>{ManagementHost(wire).invoke("rpc",buildJsonObject{put("method","management.revokeSession");put("sessionId","current")})}
        assertFalse(wire.calls.any{it.first=="users.revokeSession"})
    }
    @Test fun recordsDoNotAcceptArbitraryUserOverride()=runTest {
        val wire=Wire();ManagementHost(wire).invoke("rpc",buildJsonObject{put("method","management.loginHistory");put("userId","another");put("page",2)})
        val call=wire.calls.last();assertEquals("users.loginHistory",call.first);assertFalse("userId" in call.second);assertEquals(2,call.second["pagination"]!!.jsonObject["page"]!!.jsonPrimitive.int)
    }
    @Test fun gatewayHistoryAndSearchKeepCurrentUserAndAlbumTargets()=runTest {
        val wire=Wire();val host=ManagementHost(wire)
        val history=host.invoke("rpc",buildJsonObject { put("method","management.accessHistory");put("page",2);put("userId","other") }).jsonObject
        assertEquals(listOf("12 B","160.57 KB","—","0 B"), history["items"]!!.jsonArray.map { it.jsonObject["sizeText"]!!.jsonPrimitive.content })
        assertTrue(history["pagination"]!!.jsonObject["hasMore"]!!.jsonPrimitive.boolean)
        val call=wire.calls.last();assertEquals("gateway.history",call.first)
        assertEquals(setOf("pagination"),call.second.keys)
        assertEquals(2,call.second["pagination"]!!.jsonObject["page"]!!.jsonPrimitive.int)
        val result=host.invoke("rpc",buildJsonObject { put("method","management.accessHistory");put("text","Family");put("page",3);put("userId","other") }).jsonObject
        val search=wire.calls.last();assertEquals("search.query",search.first)
        assertEquals("transfers",search.second["scope"]!!.jsonPrimitive.content)
        assertFalse("userId" in search.second)
        assertEquals(3,search.second["pagination"]!!.jsonObject["page"]!!.jsonPrimitive.int)
        assertTrue(result["pagination"]!!.jsonObject["hasMore"]!!.jsonPrimitive.boolean)
        assertEquals("12 B",result["items"]!!.jsonArray[0].jsonObject["sizeText"]!!.jsonPrimitive.content)
        assertEquals("a1",result["items"]!!.jsonArray[0].jsonObject["target"]!!.jsonObject["albumId"]!!.jsonPrimitive.content)
    }
}
