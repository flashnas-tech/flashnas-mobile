package com.hea.cli

import com.hea.cli.mobile.miniapp.syncProgress
import kotlinx.serialization.json.*
import kotlin.test.*

class SyncProgressTest {
    private fun folder(state:String="idle",items:Long=0,bytes:Long=0,errors:Long=0)=buildJsonObject {
        put("state",state);put("needTotalItems",items);put("needBytes",bytes);put("errors",errors)
        put("sequence", 1); put("globalTotalItems", 2000); put("needDeletes", 0)
    }
    private fun peer(items:Long=0,bytes:Long=0,deletes:Long=0,percent:Double=100.0)=buildJsonObject {
        put("needItems",items);put("needBytes",bytes);put("needDeletes",deletes);put("completion",percent);put("remoteState","valid");put("sequence",10);put("globalItems",2000)
    }
    private fun JsonObject.state()=getValue("state").jsonPrimitive.content
    @Test fun receivingCountsFromAnIndexedFolder(){
        for(state in listOf("syncing","sync-waiting","sync-preparing")){
            val result=syncProgress(folder(state,1871,7368495807),peer(),true,false)
            assertEquals(1871L,result.getValue("receiveItems").jsonPrimitive.long)
            assertEquals(0L,result.getValue("sendItems").jsonPrimitive.long)
            assertEquals(if(state in listOf("scanning","scan-waiting"))"scanning" else "syncing",result.state())
        }
    }
    @Test fun incompleteIndexesDoNotImplyTheWholeLibraryNeedsTransfer() {
        for (local in listOf("scanning", "scan-waiting")) {
            val result = syncProgress(folder(local, 1871, 4096), peer(), true, false)
            assertEquals(JsonNull, result["receiveItems"])
            assertFalse("pendingFiles" in result)
        }
        for (incomplete in listOf(mapOf("sequence" to JsonPrimitive(0)), mapOf("remoteState" to JsonPrimitive("unknown")))) {
            val result = syncProgress(folder(), JsonObject(peer(1871, 4096) + incomplete), true, false)
            assertEquals(JsonNull, result["sendItems"])
            assertFalse("pendingFiles" in result)
        }
        val empty = JsonObject(peer() + mapOf("sequence" to JsonPrimitive(0), "globalItems" to JsonPrimitive(0)))
        assertEquals("upToDate", syncProgress(folder(), empty, true, false).state())
    }
    @Test fun sendingIsNotReportedAsZeroOrComplete(){
        val result=syncProgress(folder(),peer(1871,7368495807,percent=13.5),true,false)
        assertEquals("syncing",result.state());assertEquals(1871L,result.getValue("sendItems").jsonPrimitive.long)
        assertEquals(1871L,result.getValue("pendingFiles").jsonPrimitive.long)
    }
    @Test fun bidirectionalAndDeletesRemainSeparate(){
        val result=syncProgress(folder("syncing",5,200),peer(8,500,2,70.0),true,false)
        assertEquals(5L,result.getValue("receiveItems").jsonPrimitive.long)
        assertEquals(8L,result.getValue("sendItems").jsonPrimitive.long)
        assertEquals(13L,result.getValue("pendingFiles").jsonPrimitive.long)
        assertEquals("syncing",syncProgress(folder(),peer(deletes=1),true,false).state())
    }
    @Test fun missingAndNegativeCountsAreUnknown(){
        val result=syncProgress(buildJsonObject{put("state","idle")},null,true,false)
        assertEquals(JsonNull,result["receiveItems"]);assertEquals(JsonNull,result["sendItems"])
        assertFalse("pendingFiles" in result);assertNotEquals("upToDate",result.state())
        assertEquals(JsonNull,syncProgress(folder(items=-1),peer(),true,false)["receiveItems"])
    }
    @Test fun disconnectCannotReuseStalePeerCompletion(){
        val result=syncProgress(folder(),peer(),false,false)
        assertEquals("waiting",result.state());assertEquals(JsonNull,result["sendItems"])
    }
    @Test fun bothIndexesAndEveryZeroMustBeExplicit() {
        val empty = JsonObject(folder() + mapOf("sequence" to JsonPrimitive(0), "globalTotalItems" to JsonPrimitive(0)))
        assertEquals("upToDate", syncProgress(empty, peer(), true, false).state())
        for (field in listOf("sequence", "needDeletes", "needTotalItems", "needBytes", "errors")) {
            for (value in listOf(null, JsonNull, JsonPrimitive("0"), JsonPrimitive(-1))) {
                val sample = if (value == null) JsonObject(folder() - field) else JsonObject(folder() + (field to value))
                assertNotEquals("upToDate", syncProgress(sample, peer(), true, false).state(), field)
            }
        }
        for (field in listOf("sequence", "needDeletes", "needItems", "needBytes", "completion", "remoteState")) {
            val sample = JsonObject(peer() - field)
            assertNotEquals("upToDate", syncProgress(folder(), sample, true, false).state(), field)
        }
        for (change in listOf("sequence" to 0, "needDeletes" to 1, "needBytes" to 1)) {
            val sample = JsonObject(folder() + (change.first to JsonPrimitive(change.second)))
            val result = syncProgress(sample, peer(), true, false)
            assertNotEquals("upToDate", result.state())
            assertEquals(JsonNull, result["receiveItems"])
            assertFalse("pendingFiles" in result)
        }
        for (sample in listOf(peer(bytes = 1), peer(deletes = 1), peer(percent = 99.99),
            JsonObject(peer() + ("completion" to JsonPrimitive("100"))))) {
            assertNotEquals("upToDate", syncProgress(folder(), sample, true, false).state())
        }
        for (state in listOf("scanning","scan-waiting","syncing","sync-preparing","sync-waiting","unknown"))
            assertNotEquals("upToDate", syncProgress(folder(state), peer(), true, false).state())
    }
    @Test fun pausedErrorAndCompleteRequireCorrectEvidence(){
        assertEquals("paused",syncProgress(folder(items=4),peer(),true,true).state())
        assertEquals("error",syncProgress(folder(errors=1),peer(),true,false).state())
        assertEquals("upToDate",syncProgress(folder(),peer(),true,false).state())
    }
}
