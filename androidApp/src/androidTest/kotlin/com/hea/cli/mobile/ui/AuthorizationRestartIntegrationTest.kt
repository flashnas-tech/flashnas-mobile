package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.backup.BackupTrigger
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.storage.AccountDatabase
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Two invocations separated by am force-stop. No NAS/phone calls, no account reset. */
@RunWith(AndroidJUnit4::class)
class AuthorizationRestartIntegrationTest {
    @Test fun noncurrentAccountIsIsolatedAndRevocationSurvivesProcessDeath() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val fixtureId = UUID.fromString(args.getString("fixtureId")).toString()
        val phase = args.getString("restartPhase")
        check(phase in setOf("prepare", "verify", "cleanup"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val scopes = listOf("foreground", "background").map { AccountScope(ServerIdentity("auth-restart-$fixtureId-$it"), "fixture") }
        val manifest = File(context.getExternalFilesDir(null), "auth-restart-$fixtureId.json")
        suspend fun store(scope: AccountScope, block: suspend (AndroidTaskStore) -> Unit) {
            val db = AccountDatabase.open(context, runtime.storage.locate(scope).valueOrThrow())
            try { block(AndroidTaskStore(scope, db, {})) } finally { db.close() }
        }
        if (phase == "cleanup") {
            val selected = runtime.registry.selected().valueOrThrow()
            check(selected == null || selected in scopes)
            scopes.forEach { scope ->
                AndroidTaskScheduler(context).cancelAccount(scope)
                val locations = runtime.storage.locate(scope).valueOrThrow()
                runtime.credentials.remove(scope); runtime.sessions.remove(scope); runtime.registry.removeAccount(scope)
                File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
            }
            if (selected in scopes) runtime.registry.select(null)
            return@runBlocking
        }
        if (phase == "prepare") {
            check(!manifest.exists()) { "Never overwrite an existing restart fixture" }
            check(runtime.registry.selected().valueOrThrow() == null && runtime.currentAccount() == null) { "Do not interrupt a user session" }
            val accounts = scopes.map { AccountRecord(it, UserIdentity(it.userId, "fixture")) }
            val sessions = accounts.map { account ->
                val ref = runtime.saveCredential(account.scope, "fixture-only-$fixtureId").valueOrThrow()
                SavedSession(account, ref, System.currentTimeMillis() + 60_000)
            }
            runtime.activate(sessions[0]).valueOrThrow()
            AndroidTaskScheduler(context).cancelAccount(scopes[0])
            runtime.sessions.save(sessions[1]).valueOrThrow()
            runtime.registry.saveAccount(accounts[1]).valueOrThrow()
            scopes.forEach { scope ->
                val locations = runtime.storage.locate(scope).valueOrThrow()
                File(locations.offline.value, "restart-fixture-marker").writeText("kept")
                store(scope) { tasks ->
                    for (name in listOf("waiting", "paused")) {
                        val initial = tasks.insert(TaskRequest(scope, TaskPayload.Upload(LocalContentRef("fixture"),
                            RemotePath("/spaces/sp_fixture/files"), name), name)).valueOrThrow()
                        tasks.update(initial.copy(state = if (name == "paused") TaskState.PAUSED else TaskState.WAITING_NETWORK,
                            revision = initial.revision + 1, checkpoint = TaskCheckpoint(123, "fixture-upload"), attempts = 2,
                            nextAttemptAtEpochMillis = System.currentTimeMillis() + 600_000), initial.revision).valueOrThrow()
                    }
                }
            }
            val background = runtime.authorization.activate(scopes[1], "fixture-only-$fixtureId", sessions[1].expiresAtEpochMillis)
            assertTrue(runtime.authorization.reject(background))
            println("AUTH_RESTART background rejected state=${runtime.authorization.states.value[scopes[1]]}")
            try { withTimeout(5_000) {
                while (runtime.sessions.load(scopes[1]).valueOrThrow()?.credential != null) delay(10)
            } } catch (error: TimeoutCancellationException) {
                println("AUTH_RESTART background timeout states=${runtime.authorization.states.value} observed=${runtime.authenticationRequired.value}")
                throw error
            }
            println("AUTH_RESTART background persisted")
            assertEquals(scopes[0], runtime.currentAccount()!!.session.account.scope)
            assertEquals(scopes[0], runtime.registry.selected().valueOrThrow())
            assertEquals(AuthorizationState.ALLOWED, runtime.authorization.states.value[scopes[0]]?.state)
            runtime.authorization.reject(runtime.authorization.states.value.getValue(scopes[0]))
            println("AUTH_RESTART foreground rejected")
            withTimeout(5_000) { while (runtime.currentAccount() != null) delay(10) }
            println("AUTH_RESTART foreground closed")
            scopes.forEach { scope ->
                assertNull(runtime.sessions.load(scope).valueOrThrow()!!.credential)
            }
            manifest.writeText(JSONObject().put("phase", "prepared").put("pid", android.os.Process.myPid())
                .put("fixtureId", fixtureId).put("backgroundDoesNotChangeForeground", true).toString(2))
            println("AUTH_RESTART prepared fixture=$fixtureId pid=${android.os.Process.myPid()}")
            return@runBlocking
        }
        val report = JSONObject(manifest.readText())
        assertEquals("prepared", report.getString("phase"))
        assertNotEquals("Must use a new OS process", report.getInt("pid"), android.os.Process.myPid())
        assertTrue("New runtime must not inherit the in-memory gate", runtime.authorization.states.value.isEmpty())
        assertEquals(scopes[0], runtime.registry.selected().valueOrThrow())
        try {
            scopes.forEach { scope ->
                val saved = runtime.sessions.load(scope).valueOrThrow()!!
                assertNull(saved.credential)
                assertTrue(runtime.activate(saved) is Outcome.Failure)
                assertTrue(runtime.runBackup(scope, BackupTrigger.MANUAL) is Outcome.Failure)
                store(scope) { tasks ->
                    val rows = tasks.list(PageRequest(perPage = 10), emptySet()).valueOrThrow().items
                    assertEquals(2, rows.size)
                    assertEquals(setOf(TaskState.PAUSED, TaskState.WAITING_AUTHENTICATION), rows.map { it.state }.toSet())
                    rows.forEach { row ->
                        assertEquals(123L, row.checkpoint?.completedBytes)
                        assertEquals("fixture-upload", row.checkpoint?.transferId)
                        assertEquals(2, row.attempts)
                        assertTrue(runtime.openTaskEnvironment(row.ref) is Outcome.Failure)
                    }
                }
                assertTrue(File(runtime.storage.locate(scope).valueOrThrow().offline.value, "restart-fixture-marker").exists())
            }
            report.put("phase", "verified").put("verifyPid", android.os.Process.myPid()).put("passed", true)
                .put("blockedOperations", JSONArray(listOf("activate", "backupScan", "taskEnvironment")))
            manifest.writeText(report.toString(2))
        } finally {
            // Only fixture scopes. Keep the evidence JSON and all diagnostic logs.
            for (scope in scopes) {
                AndroidTaskScheduler(context).cancelAccount(scope)
                val locations = runtime.storage.locate(scope).valueOrThrow()
                runtime.credentials.remove(scope); runtime.sessions.remove(scope); runtime.registry.removeAccount(scope)
                File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
            }
            runtime.registry.select(null)
        }
    }
}
