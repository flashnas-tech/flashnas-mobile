package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.client.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class BackupBatchVerificationTest {
    private val scope = AccountScope(ServerIdentity("nas"), "alice")
    private val policy = PhotoBackupSettings(setOf("photos"), automatic=true).policy(scope, RemotePath("/spaces/sp_alice/files/backup"))
    private fun items(n: Int) = (0 until n).map { BackupItem(LocalContentRef("id$it"), "r1", "$it.jpg", 4) }
    private val catalog = object: BackupCatalog {
 override suspend fun baseline(key:String)=Outcome.Success(false)
 override suspend fun completeBaseline(key:String)=Outcome.Success(Unit)
        override val scope = this@BackupBatchVerificationTest.scope
        override suspend fun find(policyId:String, source:LocalContentRef) = Outcome.Success<BackupMapping?>(null)
        override suspend fun save(mapping:BackupMapping) = error("unused")
        override suspend fun list(policyId:String, page:PageRequest) = error("unused")
    }
    @Test fun realBatchAdapterBoundsRequestsAndNeverEnumeratesRemoteAlbum() = runTest {
        val counts=mutableListOf<Int>()
        val api=ServerAccountApi { method, params, _ ->
            assertEquals("gallery.verifyBackup", method)
            val input=params.getValue("items").jsonArray
            counts+=input.size
            fields("items" to JsonArray(input.mapIndexed { index,raw ->
                fields("member" to true,"file" to fields("itemId" to "remote-${counts.size}-$index",
                    "location" to raw.jsonObject.getValue("expectedPath"),"kind" to "file","size" to 4,"times" to fields(),"name" to "photo.jpg"))
            }))
        }
        val result=assertIs<Outcome.Success<List<RemoteBackupProbe>>>(verifyBackupBatch(api,policy,items(251),catalog){"album"}).value
        assertEquals(listOf(100,100,51),counts)
        assertEquals(251,result.size)
        assertTrue(result.all { it.exists && it.remoteSizeBytes==4L })
    }
    @Test fun plannerUsesBatchInsteadOfIndividualProbes() = runTest {
        var batches=0
        val probe=object:BackupRemoteProbe {
            override val scope=this@BackupBatchVerificationTest.scope
            override suspend fun probe(policy:BackupPolicy,item:BackupItem):Outcome<RemoteBackupProbe> = error("per-item probe forbidden")
            override suspend fun probeBatch(policy:BackupPolicy,items:List<BackupItem>):Outcome<List<RemoteBackupProbe>> {
                batches++;return Outcome.Success(items.map {RemoteBackupProbe(true,true,remoteSizeBytes=4)})
            }
        }
        val result=assertIs<Outcome.Success<BackupPlan>>(DefaultBackupPlanner(scope).plan(policy,items(100),probe)).value
        assertEquals(1,batches);assertEquals(100,result.skipped);assertTrue(result.tasks.isEmpty())
    }
    @Test fun malformedBatchCannotBeTreatedAsMissingFiles() = runTest {
        val api=ServerAccountApi { _,_,_->fields("items" to JsonArray(emptyList())) }
        assertFailsWith<ClientException> { verifyBackupBatch(api,policy,items(1),catalog){"album"} }
        val denied=ServerAccountApi { _,_,_->throw ClientException("permission_denied") }
        assertEquals("permission_denied",assertFailsWith<ClientException> {verifyBackupBatch(denied,policy,items(1),catalog){"album"}}.code)
        val probe=object:BackupRemoteProbe {
            override val scope=this@BackupBatchVerificationTest.scope
            override suspend fun probe(policy:BackupPolicy,item:BackupItem):Outcome<RemoteBackupProbe> = error("unused")
            override suspend fun probeBatch(policy:BackupPolicy,items:List<BackupItem>) = Outcome.Success(emptyList<RemoteBackupProbe>())
        }
        assertIs<Outcome.Failure>(DefaultBackupPlanner(scope).plan(policy,items(1),probe))
    }
    @Test fun onlyPersistedIdentityCanRepairMissingMembership() = runTest {
        val item=items(1).single()
        val mapping=BackupMapping(scope,policy.id,item.source,item.revision,"existing",RemotePath("/spaces/sp_alice/files/backup/0.jpg"),0)
        val mapped=object:BackupCatalog by catalog {
            override suspend fun find(policyId:String,source:LocalContentRef)=Outcome.Success<BackupMapping?>(mapping)
        }
        val calls=mutableListOf<String>()
        val api=ServerAccountApi { method,params,_ ->
            calls+=method
            if(method=="gallery.add") {
                assertEquals("album",params.text("albumId"))
                fields("changed" to 1)
            } else {
                assertEquals("gallery.verifyBackup",method)
                fields("items" to JsonArray(listOf(fields("member" to false,"file" to fields(
                    "itemId" to "existing","name" to "renamed.jpg","kind" to "file","size" to 4,"times" to fields(),
                    "location" to fields("spaceId" to "sp_alice","path" to "renamed.jpg"))))))
            }
        }
        assertIs<Outcome.Success<*>>(verifyBackupBatch(api,policy,listOf(item),mapped){"album"})
        assertEquals(listOf("gallery.verifyBackup","gallery.add"),calls)
        calls.clear()
        assertFailsWith<ClientException> {verifyBackupBatch(api,policy,listOf(item),catalog){"album"}}
        assertEquals(listOf("gallery.verifyBackup"),calls)
    }
}
