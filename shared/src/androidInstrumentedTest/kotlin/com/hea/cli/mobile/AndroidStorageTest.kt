package com.hea.cli.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.*
import com.hea.cli.mobile.storage.*
import com.hea.cli.fs.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.test.*

/** Isolated synthetic contract tests; never enumerate or mutate user media. */
@RunWith(AndroidJUnit4::class)
class AndroidStorageTest {
    @Test fun selectionAndEncryptedSessionSurviveReopenWithoutCrossAccountAccess(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AndroidPlatformStorage(context)
        val credentials = AndroidCredentials(context, storage)
        val store = AndroidAccountSessions(context, credentials)
        val registry = store.registry
        val previous = assertIs<Outcome.Success<com.hea.cli.common.scope.AccountScope?>>(registry.selected()).value
        val server = ServerIdentity("session-test-${UUID.randomUUID()}")
        val first = AccountScope(server, "first")
        val second = AccountScope(server, "second")
        val otherServer = AccountScope(ServerIdentity("another-${server.deviceId}"), "first")
        val sessions = store.sessions
        try {
            for (scope in listOf(first, second, otherServer)) {
                assertIs<Outcome.Success<*>>(registry.saveAccount(AccountRecord(scope, UserIdentity(scope.userId, scope.userId))))
            }
            val ref = assertIs<Outcome.Success<com.hea.cli.common.session.CredentialRef>>(credentials.save(first, "synthetic-test-token")).value
            assertIs<Outcome.Success<*>>(sessions.save(com.hea.cli.common.session.SavedSession(
                AccountRecord(first, UserIdentity("first", "login-name")), ref, System.currentTimeMillis() + 60000)))
            assertIs<Outcome.Success<*>>(registry.select(first))
            assertEquals(first, assertIs<Outcome.Success<AccountScope?>>(AndroidAccountSessions(context, credentials).registry.selected()).value)
            val restored = assertNotNull(assertIs<Outcome.Success<com.hea.cli.common.session.SavedSession?>>(AndroidAccountSessions(context, credentials).sessions.load(first)).value)
            assertEquals("login-name", restored.account.user.userName)
            assertEquals("synthetic-test-token", assertIs<Outcome.Success<String?>>(AndroidCredentials(context, storage).read(first, restored.credential!!)).value)
            for (scope in listOf(second, otherServer)) {
                assertNull(assertIs<Outcome.Success<com.hea.cli.common.session.SavedSession?>>(sessions.load(scope)).value?.credential)
                assertNull(assertIs<Outcome.Success<String?>>(credentials.read(scope, ref)).value)
            }
            assertIs<Outcome.Success<*>>(registry.removeAccount(second))
            assertEquals(first, assertIs<Outcome.Success<AccountScope?>>(registry.selected()).value)
            assertIs<Outcome.Success<*>>(registry.select(null))
            assertNull(assertIs<Outcome.Success<AccountScope?>>(AndroidAccountSessions(context, credentials).registry.selected()).value)
            assertIs<Outcome.Success<*>>(credentials.remove(first))
            assertNull(assertIs<Outcome.Success<String?>>(credentials.read(first, ref)).value)
        } finally {
            credentials.remove(first)
            for (scope in listOf(first, second, otherServer)) {
                registry.removeAccount(scope)
                val locations = assertIs<Outcome.Success<com.hea.cli.common.storage.AccountStorage>>(storage.locate(scope)).value
                File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
            }
            registry.select(previous)
        }
    }

    @Test fun cachedDirectoryMetadataAlsoSupportsOfflineStat() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AndroidPlatformStorage(context)
        val scope = AccountScope(ServerIdentity("offline-stat-${UUID.randomUUID()}"), "user-a")
        val locations = assertIs<Outcome.Success<com.hea.cli.common.storage.AccountStorage>>(storage.locate(scope)).value
        val database = AccountDatabase.open(context, locations)
        try {
            val cacheManager = AndroidCacheManager(storage)
            val content = AndroidContentAccess(context, locations, {}, cacheManager::protect)
            val local = AndroidFsLocalStore(locations, database, content, cacheManager, {})
            val path = AccessPath("/fc/files/dev/photo.jpg")
            val node = FsNode("file-1", "folder-1", "photo.jpg", path, FsNodeKind.FILE, sizeBytes = 128,
                mimeType = "image/jpeg", createdAt = "2026-10-02T09:00:00Z",
                width = 1920, height = 1080, durationMillis = 2500, favorite = true)
            assertIs<FsResult.Success<Unit>>(local.saveDirectory(
                FsRead(FsDirectory(AccessPath("/fc/files/dev"), listOf(node)), FsSource.REMOTE, 42L, stale = false),
            ))

            val cached = assertNotNull(local.stat(path))
            assertEquals("file-1", cached.value.id)
            assertEquals("2026-10-02T09:00:00Z", cached.value.createdAt)
            assertEquals(1920, cached.value.width)
            assertEquals(1080, cached.value.height)
            assertEquals(2500L, cached.value.durationMillis)
            assertTrue(cached.value.favorite)
            assertTrue(cached.stale)
        } finally {
            database.close()
            File(locations.root.value).deleteRecursively()
            File(locations.cache.value).deleteRecursively()
        }
    }

    @Test fun accountDatabasesSurviveReopenAndRejectForeignContent(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AndroidPlatformStorage(context)
        val server = ServerIdentity("instrumentation-${UUID.randomUUID()}")
        val first = assertIs<Outcome.Success<com.hea.cli.common.storage.AccountStorage>>(storage.locate(AccountScope(server, "first"))).value
        val second = assertIs<Outcome.Success<com.hea.cli.common.storage.AccountStorage>>(storage.locate(AccountScope(server, "second"))).value
        try {
            val db = AccountDatabase.open(context, first)
            try { db.records().put(StoredRecord("test", "key", "{}", 1)) } finally { db.close() }
            val reopened = AccountDatabase.open(context, first)
            val isolated = AccountDatabase.open(context, second)
            try {
                assertNotNull(reopened.records().get("test", "key"))
                assertNull(isolated.records().get("test", "key"))
            } finally { reopened.close(); isolated.close() }
            val access = AndroidContentAccess(context, first)
            val foreign = AndroidContentAccess(context, second)
            val file = File(first.downloadWork.value, "test.part").also { it.createNewFile() }
            val ref = access.reference(file)
            access.sink(ref).write(0, byteArrayOf(1, 2, 3))
            assertEquals(3L, file.length())
            assertFailsWith<IllegalArgumentException> { access.sink(ref).write(4, byteArrayOf(4)) }
            assertFailsWith<IllegalArgumentException> { foreign.privateFile(ref) }
        } finally {
            File(first.root.value).deleteRecursively(); File(first.cache.value).deleteRecursively()
            File(second.root.value).deleteRecursively(); File(second.cache.value).deleteRecursively()
        }
    }
}
