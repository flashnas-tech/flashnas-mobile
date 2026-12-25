package com.hea.cli.mobile

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

@RunWith(AndroidJUnit4::class)
class AndroidCredentialStorageTest {
    @Test fun temporarilyUnreadableFilesPreserveGrantAndRecoverWithoutLogin() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "credential-io-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = File(root, "no_backup").apply { mkdirs() }
        }
        val storage = AndroidPlatformStorage(context)
        val credentials = AndroidCredentials(context, storage)
        val scope = AccountScope(ServerIdentity("credential-io-${UUID.randomUUID()}"), "fixture")
        val sessions = AndroidAccountSessions(context, credentials)
        val index = File(context.noBackupFilesDir, "mobile-client/app/session-registry/accounts-v2.json")
        var secretFile: File? = null
        try {
            val ref = credentials.save(scope, "io-fixture-secret").get()
            val saved = com.hea.cli.common.session.SavedSession(AccountRecord(scope, UserIdentity(scope.userId, "fixture")), ref, System.currentTimeMillis() + 60_000)
            sessions.commitSelection(saved).get()
            secretFile = File(storage.accountRoot(scope), "metadata/credentials/${ref.value}.json")
            assertTrue(secretFile.setReadable(false, false))
            assertEquals(ProtocolFailure.Unavailable, assertIs<Outcome.Failure>(credentials.read(scope, ref)).reason)
            assertEquals(saved, sessions.sessions.load(scope).get())
            assertTrue(secretFile.setReadable(true, true))
            assertEquals("io-fixture-secret", credentials.read(scope, ref).get())
            assertTrue(index.setReadable(false, false))
            assertEquals(ProtocolFailure.Unavailable, assertIs<Outcome.Failure>(sessions.registry.selected()).reason)
            assertTrue(index.setReadable(true, true))
            assertEquals(scope, sessions.registry.selected().get())
            assertEquals(saved, sessions.sessions.load(scope).get())
        } finally {
            secretFile?.setReadable(true, true); index.setReadable(true, true)
            credentials.remove(scope)
            root.deleteRecursively()
        }
    }

    @Test fun newReferencesPreserveOldSecretsAndRejectCiphertextSwapsWithoutDiscoveringAccounts() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "credential-test-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = File(root, "no_backup").apply { mkdirs() }
        }
        val storage = AndroidPlatformStorage(context)
        val credentials = AndroidCredentials(context, storage)
        val server = ServerIdentity("secret-${UUID.randomUUID()}")
        val a = AccountScope(server, "a")
        val b = AccountScope(server, "b")
        try {
            val first = credentials.save(a, "first-test-secret").get()
            val second = credentials.save(a, "second-test-secret").get()
            val other = credentials.save(b, "other-test-secret").get()
            assertNotEquals(first, second)
            assertEquals("first-test-secret", credentials.read(a, first).get())
            val fresh = AndroidAccountSessions(context, credentials)
            assertNull(fresh.registry.selected().get())
            assertTrue(fresh.registry.accounts(server).get().isEmpty())
            fun blob(scope: AccountScope, ref: com.hea.cli.common.session.CredentialRef) =
                File(storage.accountRoot(scope), "metadata/credentials/${ref.value}.json")
            assertFalse(blob(a, first).readText().contains("first-test-secret"))
            blob(a, second).writeBytes(blob(a, first).readBytes())
            assertEquals(ProtocolFailure.Unauthenticated, assertIs<Outcome.Failure>(credentials.read(a, second)).reason)
            blob(b, other).writeBytes(blob(a, first).readBytes())
            assertEquals(ProtocolFailure.Unauthenticated, assertIs<Outcome.Failure>(credentials.read(b, other)).reason)
            assertEquals("first-test-secret", credentials.read(a, first).get())
            credentials.removeSecret(a, second)
            assertEquals("first-test-secret", credentials.read(a, first).get())
            // Missing index + leftover valid ciphertext still cannot restore any account.
            assertTrue(AndroidAccountSessions(context, credentials).registry.accounts(server).get().isEmpty())
        } finally {
            credentials.remove(a); credentials.remove(b)
            root.deleteRecursively()
        }
    }
    private fun <T> Outcome<T>.get() = assertIs<Outcome.Success<T>>(this).value
}
