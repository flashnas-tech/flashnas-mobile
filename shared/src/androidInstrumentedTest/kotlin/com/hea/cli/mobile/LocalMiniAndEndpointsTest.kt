package com.hea.cli.mobile

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.common.routing.*
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.network.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.test.*

/** Real sandbox files and Android AtomicFile; no production Cloud, accounts or media. */
@RunWith(AndroidJUnit4::class)
class LocalMiniAndEndpointsTest {
    private val base=InstrumentationRegistry.getInstrumentation().targetContext
    private fun isolated() = object:ContextWrapper(base) {
        private val root=File(base.filesDir,"local-first-${UUID.randomUUID()}").apply {mkdirs()}
        override fun getFilesDir()=root
        override fun getNoBackupFilesDir()=File(root,"no-backup").apply {mkdirs()}
    }
    @Test fun reopensRealVerifiedFilesWithoutCloudAndRejectsCorruption()=runBlocking {
        val context=isolated()
        var cloudCalls=0
        val networks=AndroidNetworkMonitor(context,Logger("test",LogSink {}))
        fun packages()=AndroidMiniPackages(context,networks,cloudUpdates={cloudCalls++;throw MiniRepositoryUnavailable()})
        val body="<html>local mini fixture</html>".toByteArray()
        val digest=MessageDigest.getInstance("SHA-256").digest(body).joinToString(""){"%02x".format(it)}
        fun bundle(id:String,path:String)=buildJsonObject {
            put("id",id);put("version","9.9.9")
            put("files",buildJsonArray {add(buildJsonObject {put("path",path);put("sha256",digest);put("size",body.size)})})
        }
        val payload=buildJsonObject {put("schemaVersion",1);put("bridge",1);put("app",bundle("access","index.html"));put("ui",bundle("shared-ui","theme.css"))}.toString()
        val app=InstalledMiniApp(MiniRelease.parse(payload,"access"),payload)
        val first=packages()
        for(bundle in listOf(app.release.app,app.release.ui)) {
            val file=File(first.directory(bundle),bundle.files.single().path)
            file.parentFile!!.mkdirs();file.writeBytes(body)
        }
        first.activate(app);first.close()
        val reopened=packages()
        var checks=0
        try {
            repeat(3) {assertEquals(app,MiniAppLoader(reopened){checks++}.open("access"))}
            assertEquals(0,cloudCalls);assertEquals(3,checks)
            assertFailsWith<IllegalStateException>{MiniAppLoader(reopened){error("mini_backend_required")}.open("access")}
            assertEquals(0,cloudCalls)
            val corrupt=File(reopened.directory(app.release.app),"index.html")
            corrupt.writeText("bad")
            assertNull(reopened.installed("access"))
            assertEquals(app,reopened.installedRecord("access"))
        } finally {reopened.close()}
    }
    @Test fun cloudReplacementSurvivesReopenPreservesManualAndRejectsLateScope()=runBlocking {
        val context=isolated();val server=ServerIdentity("nas-fixture")
        fun endpoint(id:String,address:String)=Endpoint(id,server,ServiceEntry(address,AccessKind.LOCAL_NETWORK))
        val catalog=AndroidEndpointCatalog(context)
        val manual=endpoint("entry-0","http://192.168.1.10:39090")
        val mdns=endpoint("mdns:fixture","http://192.168.1.11:39090")
        catalog.replace(server,listOf(manual)).valueOrThrow()
        catalog.mergeDiscovered(mdns).valueOrThrow()
        catalog.mergeCloud(server,listOf(endpoint("cloud-0","http://192.168.1.12:39090"))).valueOrThrow()
        val latest=endpoint("cloud-0","http://192.168.1.13:39090")
        catalog.mergeCloud(server,listOf(latest)).valueOrThrow()
        assertEquals(listOf(manual,mdns,latest),AndroidEndpointCatalog(context).list(server).valueOrThrow())
        assertFailsWith<IllegalStateException>{catalog.mergeCloud(server, emptyList(), checkCurrent = { error("session_closed") })}
        assertEquals(listOf(manual,mdns,latest),catalog.list(server).valueOrThrow())
    }
}
