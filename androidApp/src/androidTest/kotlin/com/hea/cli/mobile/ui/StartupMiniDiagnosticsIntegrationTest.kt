package com.hea.cli.mobile.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.miniapp.AndroidMiniPackages
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class StartupMiniDiagnosticsIntegrationTest {
    private fun isolatedContext(): Pair<Context,File> {
        val original = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(original.cacheDir,"startup-mini-test-${UUID.randomUUID()}").apply { mkdirs() }
        return object : ContextWrapper(original) {
            override fun getFilesDir() = File(root,"files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root,"private").apply { mkdirs() }
        } to root
    }
    @Test fun lifecycleEvidenceSurvivesRuntimeRotationWithoutUnboundedGrowth() {
        val (context,root)=isolatedContext()
        try {
            val sink=AndroidDiagnosticLogs(context); val logger=Logger("test",sink)
            logger.info("restore.completed",mapOf("state" to "CACHED","token" to "private-secret"))
            logger.info("miniapp.directory.completed",mapOf("count" to "7"))
            repeat(5000) { logger.info("task.enqueued",mapOf("taskId" to "$it","padding" to "x".repeat(1200))) }
            val logs=File(context.noBackupFilesDir,"mobile-client/app/diagnostics/logs")
            val runtime=logs.listFiles()!!.filter {it.name.startsWith("runtime")}
            assertFalse(runtime.any {it.readText().contains("restore.completed")})
            val lifecycle=logs.listFiles()!!.filter {it.name.startsWith("lifecycle")}
            assertEquals(1,lifecycle.size)
            val text=lifecycle.single().readText()
            assertTrue(text.contains("restore.completed")); assertTrue(text.contains("miniapp.directory.completed"))
            assertFalse(text.contains("private-secret")); assertFalse(text.contains("task.enqueued"))
            assertTrue(runtime.sumOf {it.length()}<=4*1024*1024)
            repeat(2500) {logger.info("restore.completed",mapOf("count" to "$it"))}
            val rotated=logs.listFiles()!!.filter {it.name.startsWith("lifecycle")}
            assertTrue(rotated.size<=2); assertTrue(rotated.sumOf {it.length()}<=512*1024)
        } finally {root.deleteRecursively()}
    }
    @Test fun directoryMetadataDoesNotHashResourcesButOpeningStillRejectsMissingFiles() = runBlocking {
        val (context,root)=isolatedContext()
        val packages=AndroidMiniPackages(context,AndroidNetworkMonitor(context,Logger("test",LogSink {})))
        try {
            assertNull(packages.presentationRecord("sync"))
            fun bundle(id:String)=buildJsonObject {
                put("id",id);put("version","3.0.2")
                put("files",buildJsonArray {add(buildJsonObject {put("path","index.html");put("sha256","a".repeat(64));put("size",1)})})
            }
            val payload=buildJsonObject {put("bridge",1);put("app",bundle("sync"));put("ui",bundle("shared-ui"))}.toString()
            val record=File(context.filesDir,"mini-apps/sync-active.json")
            record.writeText(buildJsonObject {put("payload",payload)}.toString())
            assertEquals("3.0.2",packages.presentationRecord("sync")!!.release.app.version)
            assertNull("Full integrity validation must still reject missing resources",packages.installed("sync"))
            record.writeText("broken")
            var failed=false
            try {packages.presentationRecord("sync")} catch(_:Exception) {failed=true}
            assertTrue("Broken metadata must show a retriable error, not hide Sync",failed)
        } finally {packages.close();root.deleteRecursively()}
    }
    @Test fun savedIdentityAndDefaultAppsLoadLocallyBeforeAnyNetworkGrant() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val app=instrumentation.targetContext.applicationContext as AndroidClientApplication
        val runtime=app.client
        check(runtime.currentAccount()==null)
        val previous=runtime.registry.selected().valueOrThrow()
        val server=com.hea.cli.common.scope.ServerIdentity("startup-fixture-${UUID.randomUUID()}")
        val account=com.hea.cli.common.scope.AccountRecord(com.hea.cli.common.scope.AccountScope(server,"reader"),
            com.hea.cli.protocol.common.UserIdentity("reader","fixture-reader"))
        val store=ViewModelStore()
        val record=File(app.filesDir,"mini-apps/sync-active.json")
        check(!record.exists()) {"Use the isolated test app without an existing Sync install"}
        val retired=File(app.filesDir,"mini-apps/retired-active.json")
        check(!retired.exists())
        lateinit var model:AppModel
        try {
            runtime.registry.saveServer(com.hea.cli.common.scope.ServerRecord(server,"startup-fixture","Fixture NAS")).valueOrThrow()
            runtime.registry.saveAccount(account).valueOrThrow()
            runtime.sessions.save(com.hea.cli.common.session.SavedSession(account,null,null)).valueOrThrow()
            runtime.registry.select(account.scope).valueOrThrow()
            fun bundle(id:String)=buildJsonObject {
                put("id",id);put("version","3.0.2")
                put("files",buildJsonArray {add(buildJsonObject {put("path","index.html");put("sha256","a".repeat(64));put("size",1)})})
            }
            val payload=buildJsonObject {put("bridge",1);put("app",bundle("sync"));put("ui",bundle("shared-ui"))}.toString()
            record.parentFile!!.mkdirs();record.writeText(buildJsonObject {put("payload",payload)}.toString())
            retired.writeText("obsolete")
            instrumentation.runOnMainSync {
                model=AppModel(app,SavedStateHandle());store.put("startup",model)
                assertTrue("Recovery needs a known local identity", !model.restoringAccount || model.restoringIdentity != null)
                assertNull(model.miniDirectory.state.value.snapshot)
            }
            withTimeout(20_000) {
                while(!model.startupIdentityLoaded || !model.state.value.legalReady || model.restoringAccount || model.miniDirectory.state.value.loading || model.miniDirectory.state.value.session!=model.state.value.activeSession?.generation) delay(20)
            }
            assertFalse(model.restoreFailed)
            assertTrue(model.state.value.account?.scope==account.scope || model.state.value.offlineAccount?.scope==account.scope)
            assertEquals(account.scope,runtime.registry.selected().valueOrThrow())
            assertNull(runtime.sessions.load(account.scope).valueOrThrow()!!.credential)
            val snapshot=model.miniDirectory.state.value.snapshot!!
            assertEquals(com.hea.cli.mobile.miniapp.MiniAppOrder.defaults.toSet(),snapshot.order.toSet())
            assertFalse(snapshot.versions.containsKey("retired"))
            assertEquals("obsolete", retired.readText())
            assertEquals("3.0.2",snapshot.versions.getValue("sync").version)
            instrumentation.runOnMainSync {repeat(3) {model.miniDirectory.select(model.state.value.activeSession?.generation)}}
            assertSame(snapshot,model.miniDirectory.state.value.snapshot)
            assertNull(model.miniPackages.installed("sync"))
        } finally {
            instrumentation.runOnMainSync {store.clear()}
            runtime.currentAccount()?.let {runtime.close(it.session).valueOrThrow()}
            runtime.deleteLocalData(account.scope).valueOrThrow()
            runtime.registry.select(previous).valueOrThrow()
            record.delete()
            retired.delete()
        }
    }
    @Test fun freshInstallChecksConsentWithoutClaimingAccountRecovery() = runBlocking {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val app=instrumentation.targetContext.applicationContext as AndroidClientApplication
        val runtime=app.client
        val previous=runtime.registry.selected().valueOrThrow()
        val store=ViewModelStore()
        lateinit var model:AppModel
        try {
            check(runtime.currentAccount()==null) {"Run this case in the isolated test app before login"}
            runtime.registry.select(null).valueOrThrow()
            instrumentation.runOnMainSync {
                model=AppModel(app,SavedStateHandle());store.put("startup",model)
                assertFalse("No account has been read yet",model.restoringAccount)
                assertNull(model.state.value.account)
            }
            withTimeout(20_000) {while(!model.startupIdentityLoaded || !model.state.value.legalReady)delay(20)}
            assertFalse(model.restoringAccount)
            assertFalse(model.restoreFailed);assertNull(model.state.value.account)
            assertTrue(model.state.value.legalReady)
        } finally {
            instrumentation.runOnMainSync {store.clear()}
            runtime.registry.select(previous).valueOrThrow()
        }
    }
}
