package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class BackupRecoveryApiTest {
    @Test fun malformedResponseCannotBecomeMissing()=runTest {
        for(value in listOf(fields(),fields("upload" to false),fields("upload" to fields("state" to "receiving")))) {
            val api=ServerAccountApi { _,_,_->value }
            assertFailsWith<ClientException> {api.recoverBackup("/spaces/sp_user/files/a.jpg",4,"hash","album")}
        }
        assertNull(ServerAccountApi { _,_,_->fields("upload" to JsonNull) }.recoverBackup("/spaces/sp_user/files/a.jpg",4,"hash","album"))
    }
    @Test fun recoveryAddsRequestedAlbumAndPropagatesAssociationFailure()=runTest {
        for(failAssociation in listOf(false,true)) {
            val calls=mutableListOf<String>()
            val api=ServerAccountApi {method,params,_->
                calls+=method
                if(method=="storage.recoverBackup") fields("upload" to fields("state" to "completed","result" to fields(
                    "file" to fields("itemId" to "item","location" to fields("spaceId" to "sp_user","path" to "a.jpg")),
                    "album" to fields("albumId" to "old","state" to "added"))))
                else {assertEquals("gallery.add",method);assertEquals("new",params["albumId"]?.jsonPrimitive?.content)
                    if(failAssociation) throw ClientException("unavailable")
                    fields("changed" to 1)
                }
            }
            if(failAssociation) assertFailsWith<ClientException> {api.recoverBackup("/spaces/sp_user/files/a.jpg",4,"hash","new")}
            else assertEquals("new",api.recoverBackup("/spaces/sp_user/files/a.jpg",4,"hash","new")?.get("result")?.jsonObject?.get("album")?.jsonObject?.get("albumId")?.jsonPrimitive?.content)
            assertEquals(listOf("storage.recoverBackup","gallery.add"),calls)
        }
    }
}
