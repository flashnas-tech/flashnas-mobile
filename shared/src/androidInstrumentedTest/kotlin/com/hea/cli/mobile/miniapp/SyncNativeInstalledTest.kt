package com.hea.cli.mobile.miniapp

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.common.storage.*
import com.hea.cli.common.logging.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Isolated instrumentation package. Requires the pinned native library in this APK. */
@RunWith(AndroidJUnit4::class)
class SyncNativeInstalledTest {
    /** Repeat after uninstalling only the test APK. The runner compares per-run digests. */
    @Test fun scopedMobileIdentityAcrossInstallations(): Unit = runBlocking {
        val args=InstrumentationRegistry.getArguments()
        val nonce=args.getString("identityChallenge") ?: return@runBlocking
        require(UUID.fromString(nonce).toString()==nonce)
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val base=File(context.noBackupFilesDir,"mobile-identity-fixture")
        fun engine(server:String, user:String): AndroidSyncNative {
            val scope=AccountScope(ServerIdentity(server),user)
            fun path(name:String)=StorageLocation(File(base,"$server/$user/$name").absolutePath)
            val storage=AccountStorage(scope,path("root"),path("metadata"),path("db"),path("offline"),
                path("up"),path("down"),path("media"),path("cache"),path("tmp"))
            return AndroidSyncNative(context,storage,Logger("sync.test",LogSink{}),{error("no UI")},{})
        }
        val native=engine("nas","alice")
        val stable=requireNotNull(native.mobileId)
        assertNotEquals(stable,engine("nas","bob").mobileId)
        assertNotEquals(stable,engine("other","alice").mobileId)
        fun proof(value:String)=java.security.MessageDigest.getInstance("SHA-256")
            .digest((nonce+value).encodeToByteArray()).joinToString(""){"%02x".format(it)}
        try {
            val cert=native.start()
            val result=android.os.Bundle().apply {
                putString("scopeProof",proof(stable));putString("engineProof",proof(cert))
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(2,result)
        } finally { native.shutdown() }
    }
    @Test fun bidirectionalWithIsolatedNas():Unit=runBlocking {
        val endpoint=InstrumentationRegistry.getArguments().getString("syncFixture")
        org.junit.Assume.assumeTrue("Explicit isolated NAS fixture required",!endpoint.isNullOrEmpty())
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.noBackupFilesDir,"sync-pair-test-${UUID.randomUUID()}")
        val scope=AccountScope(ServerIdentity("sync-test"),"alice")
        fun location(name:String)=StorageLocation(File(root,name).absolutePath)
        val locations=AccountStorage(scope,location("account"),location("metadata"),location("db"),location("offline"),location("up"),location("down"),location("media"),location("cache"),location("tmp"))
        val tailcat=if(InstrumentationRegistry.getArguments().getString("syncTailcat")=="true") {
            val material=Json.parseToJsonElement(File(context.cacheDir,"tailcat-peer.json").readText()).jsonObject
            val captured=AccountScope(ServerIdentity("nas"),"alice")
            com.hea.cli.mobile.network.AndroidTailcatAccount(captured,
                load={com.hea.cli.mobile.client.TailcatConnection(captured,material.getValue("httpPort").jsonPrimitive.int,material.getValue("address").jsonPrimitive.content,material.getValue("syncPort").jsonPrimitive.int)},
                requireNetwork={},ensureCurrent={},syncPort=material.getValue("syncPort").jsonPrimitive.int)
        } else null
        var activeTailcat=tailcat
        val native=AndroidSyncNative(context,locations,Logger("sync.test",LogSink{}),{error("no UI")},{},syncAccount={activeTailcat})
        fun request(route:String,body:JsonObject?=null):JsonObject {
            val connection=java.net.URL(endpoint+route).openConnection() as java.net.HttpURLConnection
            connection.connectTimeout=5_000;connection.readTimeout=10_000
            if(body!=null){connection.requestMethod="POST";connection.doOutput=true;connection.setRequestProperty("Content-Type","application/json");connection.outputStream.use{it.write(body.toString().toByteArray())}}
            return connection.inputStream.bufferedReader().use{Json.parseToJsonElement(it.readText()).jsonObject}.also{connection.disconnect()}
        }
        suspend fun awaitContent(file:File,expected:String?) {
            kotlinx.coroutines.withTimeout(60_000) {
                while(true) {
                    // The engine may atomically replace the file between stat and open.
                    val matches=if(expected==null)!file.exists() else try {
                        file.readText()==expected
                    } catch(_:java.io.FileNotFoundException) { false }
                    if(matches)break
                    kotlinx.coroutines.delay(200)
                }
            }
        }
        try {
            val chosen=File(android.os.Environment.getExternalStorageDirectory(),"Download/flashnas-sync-test-${UUID.randomUUID()}");check(chosen.mkdirs())
            val oldMarker=File(chosen,".stfolder/flashnas-root")
            check(oldMarker.parentFile!!.mkdir())
            val original=UUID.randomUUID().toString()
            oldMarker.writeText(original)
            val notes=File(chosen,"existing.md")
            notes.writeText("existing notes")
            native.select("android-fixture")
            val offered=native.directories(chosen.canonicalPath,1,false).getValue("previousMarker").jsonPrimitive.content
            assertEquals(original,offered)
            for(unconfirmed in listOf(null, UUID.randomUUID().toString())){
                try {native.setLocation(chosen.canonicalPath,true,unconfirmed);fail("Marker needs explicit matching confirmation")}
                catch(e:IllegalStateException){assertEquals("sync_foreign_root",e.message)}
                assertFalse(native.location().getValue("locationBound").jsonPrimitive.boolean)
            }
            native.setLocation(chosen.canonicalPath,false,offered)
            val device=native.start()
            assertEquals(original,oldMarker.readText())
            assertEquals("existing notes",notes.readText())
            val enrollment=request("/enroll",buildJsonObject{put("deviceId",device)})
            native.save(buildJsonObject{put("enrollment",enrollment);put("paused",false)})
            native.apply(enrollment,false)
            if(tailcat!=null) {
                assertEquals(listOf("dynamic"),enrollment.getValue("addresses").jsonArray.map{it.jsonPrimitive.content})
                val xml=File(locations.root.value,"sync/config/config.xml").readText()
                assertTrue(xml.contains("tcp://127.0.0.1:"))
                assertFalse(native.saved().toString().contains("127.0.0.1"))
            }
            val files=File(native.location().getValue("localPath").jsonPrimitive.content)
            awaitContent(File(files,"from-nas.txt"),"initial NAS")
            if(tailcat!=null) {
                val path=native.status().getValue("connectionPath").jsonPrimitive.content
                assertTrue("Bridge must use observed Tailcat path, was $path",path in setOf("tailcatIpv4","tailcatIpv6","tailcatRelay"))
                request("/transport",buildJsonObject{put("path",path)})
            }
            if (InstrumentationRegistry.getArguments().getString("indexRestart") == "true") {
                request("/index-files", buildJsonObject {})
                kotlinx.coroutines.withTimeout(240_000) {
                    while (files.list()?.count { it.startsWith("index-") } != 1000 ||
                        native.status()["state"]?.jsonPrimitive?.content != "upToDate") kotlinx.coroutines.delay(300)
                }
                fun indexSnapshot(): List<String> {
                    val dbFile = File(locations.root.value, "sync/database/index-v2").listFiles()!!.single {
                        it.name.startsWith("folder.") && it.extension == "db"
                    }
                    return android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.path, null,
                        android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                        fun rows(sql: String) = db.rawQuery(sql, null).use { cursor ->
                            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                        }
                        val count = rows("SELECT COUNT(*) FROM files").single().toInt()
                        assertTrue(count >= 1000)
                        val ids = rows("SELECT index_id FROM indexids ORDER BY device_idx")
                        assertTrue(ids.isNotEmpty())
                        ids + rows("SELECT MAX(sequence) FROM files")
                    }
                }
                native.shutdown()
                val previous = indexSnapshot()
                assertEquals(device, native.start())
                val xml = File(locations.root.value, "sync/config/config.xml").readText()
                assertFalse(xml.contains(enrollment.getValue("serverDeviceId").jsonPrimitive.content))
                native.shutdown()
                assertEquals(previous, indexSnapshot())
                val coordinator = SyncCoordinator(AccessWire { _,_,_ -> error("no miniapp RPC") }, native) {}
                assertTrue(coordinator.hasEnabledFolders())
                coordinator.resume()
                kotlinx.coroutines.withTimeout(60_000) {
                    while (native.status()["state"]?.jsonPrimitive?.content != "upToDate") kotlinx.coroutines.delay(300)
                }
                for (i in 0 until 1000) assertEquals(i.toString(), File(files, "index-$i.txt").readText())
            }
            File(files,"from-phone.txt").writeText("Android bytes")
            native.scan()
            kotlinx.coroutines.withTimeout(60_000){while(request("/status")["phoneReceived"]?.jsonPrimitive?.boolean!=true)kotlinx.coroutines.delay(300)}
            request("/change",buildJsonObject{})
            awaitContent(File(files,"from-nas.txt"),"NAS changed after Android upload")
            File(files,"from-nas.txt").delete();native.scan()
            kotlinx.coroutines.withTimeout(60_000){while(request("/status")["nasDeleted"]?.jsonPrimitive?.boolean!=true)kotlinx.coroutines.delay(300)}
            if(InstrumentationRegistry.getArguments().getString("syncLargeMiB")=="512") {
                val bytes=512L*1024*1024
                fun hash(file:File):String {
                    val digest=java.security.MessageDigest.getInstance("SHA-256")
                    file.inputStream().use { input ->
                        val buffer=ByteArray(128*1024)
                        while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}
                    }
                    return digest.digest().joinToString(""){"%02x".format(it)}
                }
                val started=android.os.SystemClock.elapsedRealtime()
                val expected=request("/large",buildJsonObject{}).getValue("sha256").jsonPrimitive.content
                val received=File(files,"large-from-nas.bin")
                kotlinx.coroutines.withTimeout(300_000){while(received.length()!=bytes)kotlinx.coroutines.delay(300)}
                assertEquals(expected,hash(received))
                val downloaded=android.os.SystemClock.elapsedRealtime()
                val staged=File(files,".syncthing.large-from-phone.tmp")
                staged.outputStream().use { output ->
                    val buffer=ByteArray(128*1024);val random=java.util.Random(20261203)
                    repeat(4096){random.nextBytes(buffer);output.write(buffer)}
                }
                val sent=File(files,"large-from-phone.bin");assertTrue(staged.renameTo(sent))
                val sentHash=hash(sent);native.scan()
                kotlinx.coroutines.withTimeout(300_000) {
                    while(true){val remote=request("/large-received",buildJsonObject{});if(remote["ready"]?.jsonPrimitive?.boolean==true){assertEquals(sentHash,remote.getValue("sha256").jsonPrimitive.content);break};kotlinx.coroutines.delay(500)}
                }
                val uploaded=android.os.SystemClock.elapsedRealtime()
                request("/large-finish",buildJsonObject {put("bytesEachDirection",bytes);put("downloadSha256",expected);put("uploadSha256",sentHash);put("downloadMillis",downloaded-started);put("uploadMillis",uploaded-downloaded)})
                // Keep the process idle, then stop the real engine; external RSS sampling
                // distinguishes retained Go heap from an engine that failed to terminate.
                kotlinx.coroutines.delay(10_000);native.shutdown();kotlinx.coroutines.delay(10_000)
            }
            native.shutdown()
            // Keep paired state and native index; simulate the pre-upgrade dev/inode
            // record with a different mount device number on the next launch.
            val accountRoot=File(locations.root.value,"sync").canonicalFile
            val bindingFile=File(accountRoot,"folders/android-fixture/root-binding.json")
            val binding=Json.parseToJsonElement(bindingFile.readText()).jsonObject
            val stat=android.system.Os.stat(files.path)
            val oldIdentity="${stat.st_dev+1}:${stat.st_ino}"
            bindingFile.writeText(JsonObject(binding+("identity" to JsonPrimitive(oldIdentity))).toString())
            val registry=File(context.noBackupFilesDir,"sync-locations.json")
            val records=Json.parseToJsonElement(registry.readText()).jsonObject
            val registryKey=java.security.MessageDigest.getInstance("SHA-256").digest((accountRoot.path+"\u0000android-fixture").toByteArray()).joinToString(""){"%02x".format(it)}
            registry.writeText(JsonObject(records+(registryKey to JsonObject(records.getValue(registryKey).jsonObject+("identity" to JsonPrimitive(oldIdentity))))).toString())
            assertEquals(device,native.start());native.apply(enrollment,false)
            assertEquals(enrollment,native.saved()!!.getValue("enrollment"))
            assertTrue(Json.parseToJsonElement(bindingFile.readText()).jsonObject.getValue("identity").jsonPrimitive.content.startsWith("volume:"))
            assertTrue(Json.parseToJsonElement(registry.readText()).jsonObject.getValue(registryKey).jsonObject.getValue("identity").jsonPrimitive.content.startsWith("volume:"))
            assertEquals("Android bytes",File(files,"from-phone.txt").readText())
            if(tailcat!=null) {
                activeTailcat=null;native.status()
                val xml=File(locations.root.value,"sync/config/config.xml").readText()
                assertFalse("Retired bridge retained in engine config",xml.contains("<address>tcp://127.0.0.1:"))
                assertEquals(enrollment,native.saved()!!.getValue("enrollment"))
                activeTailcat=tailcat;native.status()
                File(files,"from-phone.txt").delete();native.scan()
                kotlinx.coroutines.withTimeout(60_000){while(request("/status")["phoneReceived"]?.jsonPrimitive?.boolean==true)kotlinx.coroutines.delay(300)}
                File(files,"from-phone.txt").writeText("Android bytes");native.scan()
                kotlinx.coroutines.withTimeout(60_000){while(request("/status")["phoneReceived"]?.jsonPrimitive?.boolean!=true)kotlinx.coroutines.delay(300)}
                assertEquals(device,native.start())
            }
        } finally {native.shutdown();tailcat?.close();
            val path=native.location()["localPath"]?.jsonPrimitive?.content
            if(path!=null&&File(path).name.startsWith("flashnas-sync-test-"))File(path).deleteRecursively()
            root.deleteRecursively()}

    }
    @Test fun installedEngineIdentityPauseAndMissingRoot():Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.noBackupFilesDir,"sync-test-${UUID.randomUUID()}")
        val scope=AccountScope(ServerIdentity("sync-test"),"alice")
        fun location(name:String)=StorageLocation(File(root,name).absolutePath)
        val locations=AccountStorage(scope,location("account"),location("metadata"),location("db"),location("offline"),location("up"),location("down"),location("media"),location("cache"),location("tmp"))
        val events=mutableListOf<LogEvent>()
        val native=AndroidSyncNative(context,locations,Logger("sync.test",LogSink{events+=it}),{error("no UI in native test")},{}, {android.util.Log.i("SyncEngineFixture",it)})
        try {
            assertTrue("Pinned library missing from installed test APK",native.available)
            val first=native.start();assertEquals(63,first.length)
            val second=AndroidSyncNative(context,locations,Logger("sync.test",LogSink{}),{error("unused")},{})
            try {second.start();fail("Two engines opened same account")} catch(_:IllegalStateException){} catch(_:java.nio.channels.OverlappingFileLockException){}
            assertEquals("disabled",native.status()["state"]?.jsonPrimitive?.content)
            native.stop();assertEquals("engineUnavailable",native.status()["state"]?.jsonPrimitive?.content)
            assertEquals(first,native.start())
            native.stop()
            native.save(buildJsonObject{put("enrollment",buildJsonObject{put("folderId","test")});put("paused",true)})
            val files=File(locations.root.value,"sync/files")
            val detached=File(locations.root.value,"sync/detached")
            assertTrue(files.renameTo(detached))
            try {native.start();fail("Missing root recreated")}catch(_:IllegalStateException){}
            assertFalse(files.exists())
            assertTrue(events.any{it.event=="sync.engine_started"})
            assertTrue(events.none{it.fields.keys.any{key->key.contains("key",ignoreCase=true)||key.contains("token",ignoreCase=true)}})
        } finally {native.stop();root.deleteRecursively()}
    }

    @Test fun publicLocationGuards():Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        if(InstrumentationRegistry.getArguments().getString("deniedPermission")=="true") {
            val denied=AndroidSyncLocations(context,"denied-test")
            assertFalse(denied.permitted())
            try{denied.browse("",1);fail("permission must be checked before browsing")}catch(e:IllegalStateException){assertEquals("sync_storage_permission_required",e.message)}
            return@runBlocking
        }
        val dir=File(android.os.Environment.getExternalStorageDirectory(),"Download/flashnas-sync-test-${UUID.randomUUID()}");check(dir.mkdirs())
        val root=File(context.noBackupFilesDir,"sync-review-${UUID.randomUUID()}")
        fun path(name:String)=StorageLocation(File(root,name).absolutePath)
        val storage=AccountStorage(AccountScope(ServerIdentity("test-nas"),"test-user"),path("root"),
            path("metadata"),path("db"),path("offline"),path("up"),path("down"),path("media"),path("cache"),path("tmp"))
        val native=AndroidSyncNative(context,storage,Logger("sync.review",LogSink{}),{error("no UI")},{})
        native.select("one")
        val a=native.locations
        val b=AndroidSyncLocations(context,"test-b-${UUID.randomUUID()}")
        fun rejected(block:()->Unit){try{block();fail("expected refusal")}catch(e:IllegalStateException){}catch(e:IllegalArgumentException){}}
        try {
            val parent=File(dir,"parent");check(parent.mkdir())
            suspend fun pick()=native.creationParent(parent.canonicalPath,1,false).getValue("parentTicket").jsonPrimitive.content
            val stale=pick()
            val ticket=pick()
            try {native.createDirectory(stale,"Stale");fail("Stale ticket accepted")}
            catch(e:IllegalStateException){assertEquals("sync_location_required",e.message)}
            val created=native.createDirectory(ticket,"Work")
            val work=File(parent,"Work")
            assertEquals(work.canonicalPath,created.getValue("path").jsonPrimitive.content)
            assertNull(a.binding("one"))
            try {native.createDirectory(ticket,"Again");fail("Replayed ticket accepted")}
            catch(e:IllegalStateException){assertEquals("sync_location_required",e.message)}
            try {native.createDirectory(pick(),"Work");fail("Existing child adopted")}
            catch(e:IllegalStateException){assertEquals("sync_file_exists",e.message)}
            check(work.renameTo(File(parent,"Original")));check(work.mkdir())
            try {native.setLocation(work.canonicalPath,false);fail("Replacement accepted")}
            catch(e:IllegalStateException){assertEquals("sync_root_changed",e.message)}
            assertNull(a.binding("one"))
            val old=pick()
            check(parent.renameTo(File(dir,"Moved")));check(parent.mkdir())
            try {native.createDirectory(old,"New");fail("Replaced parent accepted")}
            catch(e:IllegalStateException){assertEquals("sync_root_changed",e.message)}
            assertFalse(File(parent,"New").exists())
            // Feedback 2026-12-03: an unregistered existing marker is not proof of ownership.
            val foreign=File(dir,"foreign");check(foreign.mkdir())
            val marker=File(foreign,".stfolder");check(marker.mkdir())
            File(marker,"unknown-owner").writeText("preserve-marker")
            File(foreign,"note.md").writeText("preserve-note")
            try {a.bind("foreign",foreign.canonicalPath,true);fail("Foreign marker must not be adopted")}
            catch(e:IllegalStateException){assertEquals("sync_foreign_root",e.message)}
            val stray=File(marker,"flashnas-root")
            val copied=UUID.randomUUID().toString()
            stray.writeText(copied)
            assertNull(a.previousMarker(foreign))
            assertEquals("mismatch",a.browse(foreign.canonicalPath,1).getValue("rootConflict").jsonPrimitive.content)
            rejected{a.bind("foreign",foreign.canonicalPath,true,copied)}
            assertNull(a.binding("foreign"))
            assertEquals("preserve-marker",File(marker,"unknown-owner").readText())
            assertEquals("preserve-note",File(foreign,"note.md").readText())
            check(File(marker,"unknown-owner").delete())
            val unregistered=a.browse(foreign.canonicalPath,1)
            assertEquals(copied,unregistered.getValue("previousMarker").jsonPrimitive.content)
            assertFalse("registeredFolderId" in unregistered)
            assertNull(a.binding("foreign"))
            check(foreign.deleteRecursively()) // Only this test's own fixture.
            File(dir,"existing.txt").writeText("keep")
            rejected{a.bind("one",dir.canonicalPath,false)}
            a.bind("one",dir.canonicalPath,true)
            assertEquals(dir.canonicalFile,a.verify("one"))
            val child=File(dir,"child");check(child.mkdir())
            rejected{b.bind("two",child.canonicalPath,true)}
            rejected{b.bind("two",dir.canonicalPath,true)}
            rejected{b.bind("two",dir.parentFile!!.canonicalPath,true)}
            rejected{a.bind("one",child.canonicalPath,true)}
            val renamed=File(dir.parentFile,dir.name+"-moved");check(dir.renameTo(renamed));check(dir.mkdir())
            rejected{a.verify("one")};dir.delete();check(renamed.renameTo(dir))
            val record=requireNotNull(a.binding("one"))
            val proof=UUID.randomUUID().toString()
            val stamp=File(dir,".stfolder/flashnas-root")
            check(stamp.parentFile!!.mkdir())
            stamp.writeText(proof)
            val binding=native.rootBinding.baseFile
            check(binding.parentFile!!.mkdirs())
            try {
                fun privateBinding(value:String)=buildJsonObject {
                    put("identity",record.getValue("identity"))
                    put("initialized",true)
                    put("marker",value)
                }.toString()
                binding.writeText(privateBinding(proof))
                fun inspect(locations:AndroidSyncLocations,path:File=dir)=
                    locations.browse(path.canonicalPath,1){mapOf("one" to binding)}
                fun conflict(view:JsonObject,reason:String){
                    assertEquals(reason,view.getValue("rootConflict").jsonPrimitive.content)
                    assertEquals(JsonPrimitive(false),view["canSelect"])
                    assertFalse("previousMarker" in view || "registeredFolderId" in view)
                }
                val registered=inspect(a)
                assertEquals(JsonPrimitive(true),registered["canSelect"])
                assertEquals("one",registered.getValue("registeredFolderId").jsonPrimitive.content)
                assertFalse("previousMarker" in registered || "rootConflict" in registered)
                conflict(inspect(b),"blocked")
                conflict(inspect(a,child),"occupied")
                conflict(a.browse(dir.canonicalPath,1),"blocked")
                val enrollment=buildJsonObject {
                    put("folderId","one");put("enrollmentId","first");put("serverDeviceId","server");put("revision",1)
                }
                val paused=buildJsonObject {put("paused",true);put("enrollment",enrollment)}
                val retained=buildJsonObject { put("paused",true) }
                native.save(retained)
                val recoverable=native.directories(dir.canonicalPath,1,false)
                assertEquals(JsonPrimitive("one"),recoverable["registeredFolderId"])
                assertEquals(JsonPrimitive(true),recoverable["reviewPhone"])
                assertEquals(retained,native.saved())
                for(invalid in listOf(
                    buildJsonObject{put("paused",false)},
                    JsonObject(paused+("pendingRevoke" to buildJsonObject{})),
                    JsonObject(paused+("leaving" to JsonPrimitive(true))),
                    JsonObject(paused+("enrollment" to JsonObject(enrollment+("folderId" to JsonPrimitive("two"))))),
                    JsonObject(paused+("sharedGrant" to JsonPrimitive("stale")))
                )){
                    native.save(invalid)
                    conflict(native.directories(dir.canonicalPath,1,false),"mismatch")
                    assertEquals(invalid,native.saved())
                }
                native.save(paused)
                native.select("two")
                assertEquals(JsonPrimitive("one"),native.directories(dir.canonicalPath,1,false)["registeredFolderId"])
                assertNull(native.saved()) // A review cannot switch the active native folder.
                native.select("one")
                assertEquals(paused,native.saved())
                assertEquals(privateBinding(proof),binding.readText())
                check(dir.renameTo(renamed))
                try {
                    conflict(inspect(b,renamed),"mismatch")
                    rejected{b.bind("two",renamed.canonicalPath,true,proof)}
                } finally {check(renamed.renameTo(dir))}
                binding.writeText(privateBinding(UUID.randomUUID().toString()))
                conflict(inspect(a),"mismatch")
                assertEquals(record,a.binding("one"))
                assertEquals(proof,stamp.readText())
            } finally {binding.delete()}
            assertEquals("keep",File(dir,"existing.txt").readText())

        } finally {dir.deleteRecursively();root.deleteRecursively()}
    }

    @Test fun twoFoldersShareIdentityAndStopIndependently():Unit=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val root=File(context.noBackupFilesDir,"sync-multi-test-${UUID.randomUUID()}")
        val scope=AccountScope(ServerIdentity("sync-test"),"alice")
        fun location(name:String)=StorageLocation(File(root,name).absolutePath)
        val locations=AccountStorage(scope,location("account"),location("metadata"),location("db"),location("offline"),location("up"),location("down"),location("media"),location("cache"),location("tmp"))
        val peerLocations=locations.copy(root=location("peer"))
        val native=AndroidSyncNative(context,locations,Logger("sync.test",LogSink{}),{error("no UI")},{})
        val peer=AndroidSyncNative(context,peerLocations,Logger("sync.test",LogSink{}),{error("no UI")},{})
        try {
            val remote=peer.start();val identity=native.start();native.shutdown()
            for(id in listOf("a","b")) {
                native.select(id)
                val phone=File(android.os.Environment.getExternalStorageDirectory(),"Download/flashnas-sync-test-${root.name}-$id");check(phone.mkdirs())
                assertTrue(native.directories(phone.canonicalPath,1,false).getValue("canSelect").jsonPrimitive.boolean)
                native.setLocation(phone.canonicalPath,false);assertEquals(identity,native.start())
                val enrollment=buildJsonObject{put("folderId",id);put("serverDeviceId",remote);put("enrollmentId",id);put("revision",1);put("addresses",JsonArray(listOf(JsonPrimitive("tcp://127.0.0.1:1"))))}
                native.save(buildJsonObject{put("enrollment",enrollment);put("paused",false)})
                native.apply(enrollment,false)
                File(native.location().getValue("localPath").jsonPrimitive.content,"$id.txt").writeText(id)
            }
            assertEquals(setOf("a","b"),native.folders().toSet())
            native.select("a");native.stop()
            native.select("b");assertEquals(identity,native.start());assertEquals("waiting",native.status().getValue("state").jsonPrimitive.content)
            val files=native.files("",1).getValue("files").jsonArray
            assertEquals(listOf("b.txt"),files.map{it.jsonObject.getValue("name").jsonPrimitive.content})
            native.shutdown();native.select("b");assertEquals(identity,native.start());native.apply(native.saved()!!.getValue("enrollment").jsonObject,false)
            assertEquals("b",File(android.os.Environment.getExternalStorageDirectory(),"Download/flashnas-sync-test-${root.name}-b/b.txt").readText())
        } finally {native.shutdown();peer.shutdown();
            for(id in listOf("a","b"))File(android.os.Environment.getExternalStorageDirectory(),"Download/flashnas-sync-test-${root.name}-$id").deleteRecursively()
            root.deleteRecursively()}

    }
}
