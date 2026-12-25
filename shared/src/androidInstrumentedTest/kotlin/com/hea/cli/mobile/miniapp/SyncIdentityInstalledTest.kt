package com.hea.cli.mobile.miniapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SyncIdentityInstalledTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun mountNumberChangeRequiresMatchingMarkerAndInode() {
        val root=File(context.noBackupFilesDir,"sync-identity-${UUID.randomUUID()}").canonicalFile
        check(root.mkdir())
        try {
            val marker=File(root,".stfolder/flashnas-root");check(marker.parentFile!!.mkdir());marker.writeText("private-proof")
            val (stable,legacy)=AndroidSyncIdentity.read(context,root)
            assertTrue(stable.startsWith("volume:"))
            val changed="${legacy.substringBefore(':').toLong()+1}:${legacy.substringAfter(':')}"
            assertEquals(stable,AndroidSyncIdentity.verified(context,root,changed,"private-proof"))
            fun rejected(expected:String,proof:String?) {try {AndroidSyncIdentity.verified(context,root,expected,proof);fail("Unsafe identity accepted")}catch(_:IllegalStateException){}}
            rejected(changed,null);rejected(changed,"foreign-proof")
            rejected("1:${legacy.substringAfter(':').toLong()+1}","private-proof")
            rejected("volume:${UUID.randomUUID()}:${legacy.substringAfter(':')}","private-proof")
            marker.delete();rejected(changed,"private-proof");assertFalse(marker.exists())
        } finally {root.deleteRecursively()}
    }
    @Test fun uninitializedIntentAndStorageUuidAreStableAcrossAdapterRecreation() {
        val root=File(context.noBackupFilesDir,"sync-uninitialized-${UUID.randomUUID()}").canonicalFile
        check(root.mkdir())
        try {
            val (stable,legacy)=AndroidSyncIdentity.read(context,root)
            assertEquals(stable,AndroidSyncIdentity.verified(context,root,legacy,null))
            assertEquals(stable,AndroidSyncIdentity.verified(context,root,stable,null))
            assertFalse(File(root,".stfolder").exists())
            val detached=File(root.parentFile,root.name+"-detached")
            check(root.renameTo(detached));check(root.mkdir())
            try {try {AndroidSyncIdentity.verified(context,root,stable,null);fail("Replacement accepted")}catch(_:IllegalStateException){}}
            finally {detached.deleteRecursively()}
        } finally {root.deleteRecursively()}
    }
    @Test fun sharedStorageRegistryUpgradeIsDurable() {
        val root=File(android.os.Environment.getExternalStorageDirectory(),"Download/sync-identity-${UUID.randomUUID()}").canonicalFile
        check(root.mkdir())
        val registry=File(context.noBackupFilesDir,"sync-locations.json")
        val before=if(registry.exists())registry.readBytes() else null
        val owner="identity-test-${UUID.randomUUID()}";val folder="test"
        try {
            val locations=AndroidSyncLocations(context,owner)
            locations.bind(folder,root.path,false)
            val proof=File(root,".stfolder/flashnas-root");check(proof.parentFile!!.mkdir());proof.writeText("private-proof")
            val (stable,legacy)=AndroidSyncIdentity.read(context,root)
            val key=java.security.MessageDigest.getInstance("SHA-256").digest((owner+"\u0000"+folder).toByteArray()).joinToString(""){"%02x".format(it)}
            val rows=Json.parseToJsonElement(registry.readText()).jsonObject
            val binding=rows.getValue(key).jsonObject
            val changed="${legacy.substringBefore(':').toLong()+1}:${legacy.substringAfter(':')}"
            registry.writeText(JsonObject(rows+(key to JsonObject(binding+("identity" to JsonPrimitive(changed))))).toString())
            assertEquals(root,locations.verify(folder,"private-proof"))
            val restored=AndroidSyncLocations(context,owner)
            assertEquals(stable,restored.binding(folder)!!.getValue("identity").jsonPrimitive.content)
            assertEquals(root,restored.verify(folder,"private-proof"))
        } finally {
            if(before==null)registry.delete() else registry.writeBytes(before)
            root.deleteRecursively()
        }
    }
}
