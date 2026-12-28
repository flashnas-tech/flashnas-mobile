package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.logging.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.serialization.json.*
import kotlin.test.*

class BackupProfilesTest {
    private val scope = AccountScope(ServerIdentity("nas"), "user")
    private class Store(override val scope: AccountScope): BackupRootStore {
        val roots = mutableMapOf<BackupProfile, BackupRoot>()
        var tag: String? = null
        override suspend fun load(profile: BackupProfile) = Outcome.Success(roots[profile])
        override suspend fun save(profile: BackupProfile, root: BackupRoot): Outcome<Unit> { roots[profile] = root; return Outcome.Success(Unit) }
        override suspend fun selectedTag(deviceName: String) = Outcome.Success(tag)
        override suspend fun selectTag(deviceName: String, tag: String): Outcome<Unit> { this.tag = tag; return Outcome.Success(Unit) }
    }
    private class Remote(override val scope: AccountScope, var document: BackupRootDocument?): BackupRootRemote {
        var unavailable = false
        var refusal: String? = null
        var loseWriteReply = false
        var writes = 0
        override suspend fun read(): Outcome<BackupRootDocument?> = if(unavailable) Outcome.Failure(ProtocolFailure.Unavailable) else Outcome.Success(document)
        override suspend fun write(roots: BackupRootDocument, replaceExisting: Boolean): Outcome<Unit> {
            writes++
            refusal?.let { return Outcome.Failure(ProtocolFailure.Remote(it)) }
            document = roots
            return if(loseWriteReply) Outcome.Failure(ProtocolFailure.Unavailable) else Outcome.Success(Unit)
        }
    }
    private fun document(json: String) = BackupRootDocument(Json.parseToJsonElement(json).jsonObject)
    private fun roots(store: Store, remote: Remote) = DefaultBackupRoots(scope, "Phone", store, remote, Logger("test", LogSink {}))
    private fun <T> Outcome<T>.ok(): T = assertIs<Outcome.Success<T>>(this).value

    @Test fun profileChangeFencesNewScansAndRegistrationWithoutHoldingJoinLock() = runTest {
        val control = BackupScanControl { false }
        val old = Job()
        assertTrue(control.start(old))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val change = async { control.changeProfile { entered.complete(Unit); release.await() } }
        entered.await()
        assertTrue(old.isCancelled)
        val candidate = Job()
        assertFalse(control.start(candidate))
        var inserted = false
        assertIs<Outcome.Failure>(control.register { inserted = true; Outcome.Success(Unit) })
        assertFalse(inserted)
        release.complete(Unit); change.await()
        assertTrue(control.start(candidate))
        candidate.cancel()
    }
    @Test fun verificationRetainsEveryPhoneTagWithinThisPersonalSpace() = runTest {
        val previous = document("""{"Phone":"Photos","Other":{"work":{"photoLibrary":{"root":"Photos/Work"}}}}""")
        val remote = Remote(scope, previous)
        val roots = roots(Store(scope), remote)
        assertTrue(roots.verifiedPhotoRoots().isEmpty())
        assertEquals(BackupRoot("Photos"), roots.refresh(BackupProfile("Phone")).ok())
        assertEquals(mapOf("/spaces/sp_user/files/Photos" to setOf("default"),
            "/spaces/sp_user/files/Photos/Work" to setOf("work")), roots.verifiedPhotoRoots())
        remote.document = previous.withRoot(BackupProfile("Other", "private"), BackupRoot("Photos"))
        roots.refresh(BackupProfile("Phone")).ok()
        assertEquals(setOf("default", "private"), roots.verifiedPhotoRoots()["/spaces/sp_user/files/Photos"])
    }

    @Test fun oldDefaultAndUnknownTypesSurviveAddingCustomProfile() {
        val doc = document("""{"Phone":"Old/Photos","Other":{"work":{"contacts":{"opaque":true}}}}""")
        val custom = BackupProfile("Phone", "工作机")
        val merged = doc.withRoot(custom, BackupRoot("Work/Photos"))
        assertEquals(BackupRoot("Old/Photos"), merged.root(BackupProfile("Phone")))
        assertEquals(BackupRoot("Work/Photos"), merged.root(custom))
        assertEquals(doc.json["Other"], merged.json["Other"])
        assertNotEquals(custom.policyId, BackupProfile("Phone").policyId)
        assertEquals("default", normalizeBackupTag("  "))
        assertFailsWith<IllegalArgumentException> { normalizeBackupTag("../work") }
        assertFailsWith<IllegalArgumentException> { document("""{"Phone":{"work":{"photoLibrary":{}}}}""") }
    }
    @Test fun reinstallWithOnlyCustomTagsRequiresChoiceAndDoesNotWrite() = runTest {
        val store = Store(scope)
        val remote = Remote(scope, document("""{"Phone":{"work":{"photoLibrary":{"root":"Work"}}}}"""))
        val service = roots(store, remote)
        val initialized = service.initialize().ok()
        assertTrue(initialized.selectionRequired)
        assertNull(initialized.root)
        assertEquals(0, remote.writes)
        assertEquals("Work", service.select("work").ok().root?.value)
        remote.unavailable = true
        assertEquals("Work", service.initialize().ok().root?.value)
        assertEquals("work", store.tag)
    }
    @Test fun explicitLicenseRefusalNeverConfirmsBackupRootOrChangesExistingConfig() = runTest {
        val root = BackupRoot("MobileBackup/Phone")
        for (reason in listOf("entitlement_required", "entitlement_verification_required")) {
            for (initial in listOf(null, BackupRootDocument(), document("""{"Phone":"MobileBackup/Phone"}"""))) {
                val store = Store(scope)
                val remote = Remote(scope, initial).also { it.refusal = reason }
                val service = roots(store, remote)
                if (initial?.root(BackupProfile("Phone")) == root) {
                    assertEquals(root, service.initialize().ok().root)
                    assertEquals(root, service.confirm(root).ok())
                    assertEquals(0, remote.writes)
                } else {
                    val result = if (initial == null) service.initialize() else service.confirm(root)
                    assertEquals(ProtocolFailure.Remote(reason), assertIs<Outcome.Failure>(result).reason)
                    assertEquals(1, remote.writes)
                    assertNull(service.load().ok())
                }
                assertEquals(initial, remote.document)
            }
        }
    }
    @Test fun networkFailureNeverCreatesConfigAndLostWriteReplyReadsBack() = runTest {
        val store = Store(scope); val remote = Remote(scope, null); val service = roots(store, remote)
        remote.unavailable = true
        assertIs<Outcome.Failure>(service.initialize())
        assertEquals(0, remote.writes)
        remote.unavailable = false; remote.loseWriteReply = true
        assertNull(service.initialize().ok().root)
        assertEquals("Custom/Root", service.confirm(BackupRoot("Custom/Root")).ok().value)
        assertEquals("Custom/Root", service.load().ok()?.value)
    }
    @Test fun customTagCannotReuseAnotherTagsDirectoryOrChangeConfirmedRoot() = runTest {
        val store = Store(scope); val remote = Remote(scope, document("""{"Phone":"Default"}""")); val service = roots(store, remote)
        service.initialize().ok(); service.select("work").ok()
        assertIs<Outcome.Failure>(service.confirm(BackupRoot("Default")))
        service.confirm(BackupRoot("Work")).ok()
        assertIs<Outcome.Failure>(service.confirm(BackupRoot("Changed")))
        service.select("default").ok()
        assertEquals("Default", service.load().ok()?.value)
        assertEquals("Work", remote.document?.root(BackupProfile("Phone", "work"))?.value)
    }
    @Test fun switchingDisablesOldScanningButKeepsSavedTargetsAndPolicyIdentity() = runTest {
        val store = Store(scope); val remote = Remote(scope, document("""{"Phone":"Default"}""")); val service = roots(store, remote)
        val original = PhotoBackupSettings(setOf("camera"), automatic = true).policy(scope, RemotePath("/spaces/sp_user/files/Default"), BackupProfile("Phone"))
        val values = mutableListOf(original)
        val policies = object: BackupPolicyStore {
            override val scope = this@BackupProfilesTest.scope
            override suspend fun list() = Outcome.Success(values.toList())
            override suspend fun save(policy: BackupPolicy): Outcome<Unit> { values[values.indexOfFirst { it.id == policy.id }] = policy; return Outcome.Success(Unit) }
            override suspend fun remove(policyId: String) = Outcome.Success(Unit)
        }
        var scheduled: List<BackupPolicy>? = null
        selectPhotoBackupProfile(service, policies, "work") { scheduled = it; Outcome.Success(Unit) }.ok()
        assertFalse(values.single().enabled)
        assertEquals(original.destination, values.single().destination)
        assertEquals(original.id, values.single().id)
        assertFalse(scheduled!!.single().enabled)
        assertEquals("work", service.profile().ok().tag)
    }
}
