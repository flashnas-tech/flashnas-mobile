package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.backup.BackupProfile
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.logging.LogEvent
import com.hea.cli.mobile.task.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.protocol.common.RemotePath

class BackupAlbumRecoveryTest {
    private val owner = AccountScope(ServerIdentity("nas"), "user")
    private val root = "/spaces/sp_user/files/Mobile/Pictures/WeChat"
    private val local = SourceAlbum.android("photo-v1-new", "external_primary", "42", "WeChat", "Pictures/WeChat/").json()
    private val old = JsonObject(local + ("deviceId" to JsonPrimitive("legacy-installation")))
    private val original = "$root/old.jpg"
    private val hash = "f".repeat(64)
    private fun album(id: String, source: JsonObject?, directory: String = root, created: Long = 1) =
        fields("albumId" to id, "source" to source, "name" to "Renamed on NAS",
            "createdAt" to created, "uploadDirectory" to ServerContract.target(directory))
    private fun file(id: String, path: String, size: Long = 5) =
        fields("itemId" to id, "size" to size, "kind" to "file", "location" to ServerContract.target(path))

    private fun row(name: String, scope: AccountScope = owner, directory: String = root, tag: String = "default",
        recover: Boolean = false, id: String = name) = TaskRecord(TaskRef(scope, id), TaskRequest(scope,
            TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "policy", ContentRef("source-$id"), "rev", RemotePath(directory),
                name, profile = BackupProfile("another-model", tag), recoverExisting = recover, backupRoot = RemotePath(root)),
            "key-$id"), TaskState.QUEUED, 1)

    private inner class Gallery(var albums: List<JsonObject> = listOf(album("first", old))) {
        val calls = mutableListOf<String>()
        val files = mutableMapOf<String, JsonObject>()
        val batches = mutableListOf<List<String>>()
        val memberships = mutableListOf<List<String>>()
        val missing = mutableSetOf<String>()
        var roots = mapOf(root to setOf("default", "custom"))
        var before: suspend (String) -> Unit = {}
        var failRead = false
        var addEffective = true
        var pageSize = 100
        var next = emptyList<TaskRecord>()
        val window = BackupAlbumRecovery.Window(owner) { next }
        val api = ServerAccountApi { method, params, _ ->
            calls += method
            if (failRead) throw ClientException("offline")
            before(method)
            when (method) {
                "gallery.list" -> {
                    val page = requireNotNull(params.obj("pagination").number("page")).toInt()
                    fields("albums" to JsonArray(albums.drop((page - 1) * pageSize).take(pageSize)),
                        "pagination" to fields("page" to page, "hasMore" to (albums.size > pageSize * page)))
                }
                "gallery.syncSource" -> fields("albumId" to "fresh")
                "gallery.verifyBackup" -> {
                    val items = params.rows("items")
                    assertTrue(items.size in 1..100)
                    val paths = items.map { ServerContract.path(it.obj("expectedPath")) }
                    val associated = items.first().containsKey("albumId")
                    if (associated) memberships.add(paths) else batches.add(paths)
                    fields("items" to JsonArray(items.mapIndexed { index, item ->
                        val path = paths[index]
                        val file = files[path]
                        if (associated) {
                            assertEquals(setOf("albumId", "mappedItemId", "expectedPath"), item.keys)
                            assertEquals(file?.text("itemId"), item.text("mappedItemId"))
                        } else assertEquals(setOf("expectedPath"), item.keys)
                        fields("file" to file, "member" to (file != null && (!associated || file.text("itemId") !in missing)))
                    }))
                }
                "gallery.add" -> {
                    val ref = params.rows("files").single()
                    assertEquals("sp_user", ref.text("spaceId"))
                    if (addEffective) missing.remove(ref.text("itemId"))
                    fields()
                }
                else -> error("Unexpected backup RPC $method")
            }
        }
        suspend fun resolve(task: TaskRecord = row("old.jpg"), source: JsonObject = local, size: Long = 5,
            trace: PhotoBackupTrace? = null, active: BackupAlbumRecovery.Window = window) =
            active.forTask(task.ref.scope, api, trace) { roots }.resolve(source, task, size)
    }

    @Test fun reinstalledAndChangedPhonesUseFinalPathEvenWithOldQueueFlags() = runTest {
        val g = Gallery(listOf(album("manual", null), album("other", old, "$root/elsewhere"), album("first", old)))
        g.pageSize = 1
        g.files[original] = file("item", original)
        for (recover in listOf(true, false)) {
            val target = g.resolve(row("old.jpg", recover = recover))
            assertEquals("first", target.albumId)
            assertEquals(VerifiedPhoto("item", original, 5), target.existing)
        }
        val another = SourceAlbum.android("photo-v1-other", "sdcard", "17", "WeChat", "Pictures/WeChat/").json()
        assertEquals("first", g.resolve(source = another).albumId)
        assertTrue(g.calls.none { it in setOf("gallery.syncSource", "gallery.add") })
        assertEquals(3, g.batches.size)
    }

    @Test fun namesDirectoriesAndSpacesAreExactAndFilePresenceDoesNotRequireAnAlbum() = runTest {
        val g = Gallery(emptyList())
        g.files[original] = file("item", original)
        assertEquals("item", g.resolve().existing?.itemId)
        assertNull(g.resolve(row("other.jpg")).existing)
        assertNull(g.resolve(row("old.jpg", directory = "$root/other")).existing)
        assertEquals(listOf(original, "$root/other.jpg", "$root/other/old.jpg"), g.batches.flatten())
        val count = g.calls.size
        for (directory in listOf(root + "2", root.replace("sp_user", "sp_other"))) {
            assertFailsWith<ClientException> { g.resolve(row("old.jpg", directory = directory)) }
        }
        assertFailsWith<ClientException> { g.resolve(row("../old.jpg")) }
        assertEquals(count, g.calls.size)
    }

    @Test fun independentAlbumsAndSharedTagsReuseFilesOnlyWithinAuthorizedRoot() = runTest {
        val g = Gallery()
        g.files[original] = file("item", original)
        assertEquals("item", g.resolve(row("old.jpg", tag = "custom")).existing?.itemId)
        val ios = SourceAlbum("different", "ios", "a", "WeChat").json()
        assertEquals("fresh", g.resolve(source = ios).albumId)
        assertEquals("item", g.resolve(source = ios).existing?.itemId)
        assertFailsWith<ClientException> { g.resolve(row("old.jpg", tag = "unknown")) }
        for (scope in listOf(AccountScope(ServerIdentity("other"), "user"), AccountScope(ServerIdentity("nas"), "other"))) {
            assertFailsWith<IllegalArgumentException> { g.resolve(row("old.jpg", scope)) }
            val recovery = g.window.forTask(owner, g.api) { g.roots }
            assertFailsWith<ClientException> { recovery.resolve(local, row("old.jpg", scope), 5) }
        }
    }

    @Test fun missingAssociationOnlyRepairsCurrentFileAndRequiresConfirmation() = runTest {
        val g = Gallery()
        g.files[original] = file("item", original)
        g.files["$root/next.jpg"] = file("next", "$root/next.jpg")
        g.missing.addAll(listOf("item", "next"))
        g.next = listOf(row("next.jpg"))
        assertEquals("item", g.resolve().existing?.itemId)
        assertEquals(setOf("next"), g.missing)
        assertEquals(listOf("gallery.verifyBackup", "gallery.list", "gallery.verifyBackup", "gallery.add",
            "gallery.verifyBackup"), g.calls)
        g.addEffective = false
        assertEquals("album_association_unconfirmed", assertFailsWith<ClientException> {
            g.resolve(row("next.jpg"))
        }.code)
    }

    @Test fun sizeMismatchReplacesOnlyTheCheckedVersionWithoutLinkingOldBytes() = runTest {
        val g = Gallery()
        g.files[original] = JsonObject(file("item", original, 7) + fields("revision" to "r3"))
        g.missing.add("item")
        val target = g.resolve()
        assertNull(target.existing)
        assertEquals("r3", target.replaceRevision)
        assertEquals(fields("conflict" to "replace", "expectedRevision" to "r3"), photoBackupConflict(target.replaceRevision))
        assertEquals(fields("conflict" to "fail"), photoBackupConflict(null))
        assertEquals(2, g.batches.size)
        assertFalse("gallery.add" in g.calls)
        g.files[original] = file("item", original, 7)
        assertEquals("backup_revision_missing", assertFailsWith<ClientException> { g.resolve() }.code)
        assertFailsWith<ClientException> { photoBackupConflict(" ") }
    }

    @Test fun changedVersionBeforeReplacementRequiresAnotherLookup() = runTest {
        val g = Gallery()
        g.files[original] = JsonObject(file("item", original, 7) + fields("revision" to "r1"))
        var reads = 0
        g.before = { if (it == "gallery.verifyBackup" && ++reads == 3)
            g.files[original] = JsonObject(file("item", original, 5) + fields("revision" to "r2")) }
        assertEquals("backup_gallery_changed", assertFailsWith<ClientException> { g.resolve() }.code)
        assertEquals("r2", g.resolve().existing?.revision)
        assertFalse("gallery.add" in g.calls)
    }

    @Test fun boundedLookAheadUsesOnlyEligiblePathsAndNeverClaimsOrRepairsFutureRows() = runTest {
        val g = Gallery()
        g.next = listOf(row("next.jpg"), row("other.jpg", directory = "$root/here"), row("other-tag", tag = "custom"),
            row("account", AccountScope(ServerIdentity("nas"), "another")), row("next.jpg", id = "duplicate"),
            row("started").copy(checkpoint = TaskCheckpoint(1, transferId = "session")))
        assertNull(g.resolve().existing)
        assertEquals(listOf(original, "$root/next.jpg"), g.batches.single())
        assertTrue(g.next.all { it.state == TaskState.QUEUED && it.attempts == 0 })
        assertNull(g.resolve(row("next.jpg")).existing)
        assertEquals(1, g.batches.size)
        g.resolve(row("next.jpg"))
        assertEquals(2, g.batches.size)
    }

    @Test fun fourThousandAndNinetyFivePathsNeedFortyOneBatchesAndNoMemberPages() = runTest {
        val g = Gallery()
        val tasks = List(4095) { i ->
            g.files["$root/$i.jpg"] = file("item-$i", "$root/$i.jpg")
            row("$i.jpg")
        }
        for ((i, task) in tasks.withIndex()) {
            g.next = tasks.subList(i + 1, minOf(tasks.size, i + 101))
            assertEquals("item-$i", g.resolve(task).existing?.itemId)
        }
        assertEquals(List(40) { 100 } + 95, g.batches.map { it.size })
        assertEquals(g.batches, g.memberships)
        assertEquals(1, g.calls.count { it == "gallery.list" })
        assertEquals(4095, g.batches.flatten().distinct().size)
    }

    @Test fun concurrentWorkBindsOnceAndInterruptedCheckCannotBecomeAnUpload() = runTest {
        val g = Gallery(emptyList())
        val entered = CompletableDeferred<Unit>()
        g.before = { entered.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        val waiting = async { g.resolve() }
        entered.await()
        g.before = { yield() }
        val attempts = List(4) { i -> async { g.resolve(row("$i.jpg")) } }
        waiting.cancelAndJoin()
        assertTrue(attempts.awaitAll().all { it.albumId == "fresh" && it.existing == null })
        assertEquals(1, g.calls.count { it == "gallery.syncSource" })
    }

    @Test fun windowAndRootChangesInvalidateUnusedResults() = runTest {
        val g = Gallery()
        g.next = listOf(row("next.jpg"))
        g.resolve()
        g.files["$root/next.jpg"] = file("new", "$root/next.jpg")
        g.roots = mapOf(root to setOf("default"))
        assertEquals("new", g.resolve(row("next.jpg")).existing?.itemId)
        g.resolve(active = BackupAlbumRecovery.Window(owner))
        assertEquals(3, g.batches.size)
        assertEquals(3, g.calls.count { it == "gallery.list" })
    }

    @Test fun slowLookupAndReuseSurviveTheFeedbackBudgetWithoutWarnings() = runTest {
        val events = mutableListOf<LogEvent>()
        val logger = Logger("mobile.backup") { events += it }
        val clock = TestTimeSource()
        val g = Gallery(listOf(album("first", old)))
        g.files[original] = file("private-item", original)
        g.files["$root/next.jpg"] = file("private-next", "$root/next.jpg")
        g.next = listOf(row("next.jpg"))
        g.before = { method ->
            clock += (if (method == "gallery.list") 9216 else 13859).milliseconds
        }
        withContext(BackupAlbumRecovery.Window(owner)) {
            for (id in listOf("first-task", "next-task")) {
                val trace = PhotoBackupTrace(logger, id, 1, clock)
                logger.info("backup.photo.conditions", mapOf("taskId" to id, "code" to "allowed", "transport" to "WIFI",
                    "networkRequirement" to "ANY", "allowed" to "true"))
                trace.preparing()
                clock += 200.milliseconds
                logger.info("backup.photo.status", mapOf("photoStatus" to "VERIFYING"))
                trace.existing = g.resolve(row(if (id == "first-task") "old.jpg" else "next.jpg"), trace = trace).existing != null
                assertTrue(trace.existing)
                trace.totalBytes = 5
                trace.finish(TaskExecutionResult.Completed)
            }
        }
        val write = PhotoBackupTrace(logger, "writer", 1, clock)
        write.totalBytes = 8192
        write.preparing()
        write.wrote(0)
        write.wrote(7000)
        write.wrote(1192)
        write.finish(TaskExecutionResult.Completed)
        logger.info("backup.photo.control", mapOf("state" to "PAUSED", "count" to "1"))
        logger.info("backup.photo.conditions", mapOf("taskId" to "blocked", "networkRequirement" to "WIFI_ONLY",
            "transport" to "CELLULAR", "code" to "wifi_required", "allowed" to "false"))
        assertTrue(events.all { it.level.name == "INFO" })
        val lines = events.mapIndexed { n, e -> fields("event" to e.event, "level" to e.level.name,
            "timestamp" to n.toString().padStart(6, '0'), "component" to e.component,
            "fields" to JsonObject(e.fields.mapValues { JsonPrimitive(it.value) } +
                fields("token" to "secret", "path" to original, "albumId" to "private-id", "deviceId" to "private-phone",
                    "name" to "WeChat", "userId" to "secret", "fileName" to "old.jpg"))).toString() }
        val noise = List(6238) { n -> fields("event" to "task.enqueued", "level" to "INFO",
            "timestamp" to (1000+n).toString().padStart(6, '0'), "fields" to fields("taskId" to "queued-${n%4095}")).toString() }
        val projected = feedbackDiagnosticRecords(lines + noise, 65536)
        val body = JsonArray(projected).toString()
        assertTrue(body.encodeToByteArray().size <= 65536)
        assertTrue(listOf(root, "WeChat", "private-", "secret", "old.jpg", hash).none { it in body })
        val photo = projected.filter { it.text("event").startsWith("backup.photo.") }
        assertEquals(events.size, photo.size)
        fun rows(name: String) = photo.filter { it.text("event") == "backup.photo.$name" }.map { it.obj("fields") }
        val lookups = rows("lookup")
        assertEquals(2, lookups.size)
        val first = lookups.first()
        assertEquals(listOf("first-task", "existing", "1", "0", "36934", "13859", "gallery.verifyBackup"),
            listOf("taskId", "code", "albumPages", "memberPages", "pageMs", "slowestMs", "method").map(first::text))
        assertEquals("36934", first.text("durationMs"))
        assertEquals("2", first.text("verifyBatches"))
        assertEquals("4", first.text("verifyItems"))
        assertEquals(listOf("0", "0", "1", "1"),
            listOf("albumPages", "memberPages", "planHits", "indexHits").map(lookups.last()::text))
        assertEquals(listOf("existing", "existing", "uploaded"), rows("finished").map { it.text("code") })
        assertEquals(listOf("0", "0", "8192"), rows("finished").map { it.text("bytes") })
        assertEquals("writer", rows("writing").single().text("taskId"))
        assertEquals("PAUSED", rows("control").single().text("state"))
        assertEquals("wifi_required", rows("conditions").last().text("code"))
        assertEquals("false", rows("conditions").last().text("allowed"))
        assertEquals("WIFI", rows("conditions").first().text("transport"))
        assertEquals("VERIFYING", rows("status").first().text("photoStatus"))
        assertEquals("200", rows("verifying").first().text("elapsedMs"))
        println("Synthetic feedback: inputNoise=6238, projectedBytes=${body.encodeToByteArray().size}, " +
            "keptNoise=${projected.size-photo.size}, photo=${photo.size}, lookups=$lookups")
    }

    @Test fun unansweredFirstPageAndFailureAreVisibleWithoutRequestData() = runTest {
        val events = mutableListOf<LogEvent>()
        val logger = Logger("mobile.backup") { events += it }
        val g = Gallery(listOf(album("first", old)))
        val entered = CompletableDeferred<Unit>()
        g.before = { _ -> entered.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        withContext(BackupAlbumRecovery.Window(owner)) {
            val pending = async { g.resolve(trace = PhotoBackupTrace(logger, "waiting", 1)) }
            entered.await()
            val start = events.last()
            assertEquals("backup.photo.page", start.event)
            assertEquals("gallery.verifyBackup", start.fields["method"])
            assertEquals("1", start.fields["verifyBatches"])
            assertEquals("waiting", start.fields["taskId"])
            pending.cancelAndJoin()
            assertEquals("cancelled", events.last().fields["code"])
            g.failRead = true
            assertFailsWith<ClientException> { g.resolve(trace = PhotoBackupTrace(logger, "failed", 2)) }
            assertEquals("offline", events.last().fields["code"])
            assertEquals("WARN", events.last().level.name)
        }
        assertFalse(events.toString().contains(root))
    }
}
