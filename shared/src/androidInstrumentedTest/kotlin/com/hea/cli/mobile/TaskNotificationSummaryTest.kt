package com.hea.cli.mobile

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.miniapp.SyncParticipant
import com.hea.cli.mobile.shared.R
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Isolated instrumentation package: cannot cancel the user's actual backup notifications. */
@RunWith(AndroidJUnit4::class)
class TaskNotificationSummaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val scope = AccountScope(ServerIdentity("summary-test-${java.util.UUID.randomUUID()}"), "user")
    private val logger = Logger("notification-test", AndroidDiagnosticLogs(context))
    private fun row(id: String, kind: Int = 0, state: TaskState = TaskState.RUNNING): TaskRecord {
        val payload = when (kind) {
            0 -> TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "photos", LocalContentRef("fixture"), "1", RemotePath("/photos"), "private.jpg")
            1 -> TaskPayload.Upload(LocalContentRef("fixture"), RemotePath("/photos"), "private.jpg")
            else -> TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath("/private.mp4"))), null, null)
        }
        return TaskRecord(TaskRef(scope, id), TaskRequest(scope, payload, id), state, 0,
            progress = TransferProgress(50, 100, 1024), checkpoint = TaskCheckpoint(50, phase = TaskPhase.TRANSFERRING))
    }
    @Before fun permission() {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
    }
    private suspend fun awaitNotice(client: AndroidTaskNotifications, row: TaskRecord, accept: (Notification?) -> Boolean): Notification? = withTimeout(9000) {
        while (true) {
            val notice = manager.activeNotifications.firstOrNull { it.id == AndroidTaskNotifications.NOTICE_ID }?.notification
            if (accept(notice)) return@withTimeout notice
            delay(30)
        }
        error("unreachable")
    }
    private val identity = "Test NAS · Test user"
    private val participant = SyncParticipant(AuthorizationStatus(scope, 1, AuthorizationState.ALLOWED), "Test NAS", "Test user")
    private fun collapsed(n: Notification?) = n?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun title(n: Notification?) = collapsed(n)?.removeSuffix(" · $identity")
    private fun expandedTitle(n: Notification?) = n?.extras?.getCharSequence("android.title.big")?.toString()
    private fun assertIdentity(n: Notification) {
        assertTrue(collapsed(n).orEmpty().endsWith(" · $identity"))
        assertNull(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertTrue(identity in n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().lines())
    }
    private fun revision(n: Notification) = n.extras.getLong("hea.transfer.displayRevision")
    private fun privateCard(n: Notification) {
        assertFalse(n.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        assertFalse(n.publicVersion.extras.toString().contains("private."))
        assertFalse(n.publicVersion.extras.toString().contains("50%"))
        assertFalse(n.publicVersion.extras.toString().contains("Test NAS"))
        assertFalse(n.publicVersion.extras.toString().contains("Test user"))
        assertNull(n.publicVersion.contentIntent)
        assertTrue(n.publicVersion.actions.isNullOrEmpty())
    }
    @Test fun syncNamesActualParticipantsAndRetiresWindowOnSwitchOrLostGrant(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger)
        val shared = participant.copy(grant = participant.grant.copy(scope = scope.copy(userId = "another")),
            account = "Other")
        val category = context.getString(R.string.hea_sync_title)
        val active = context.getString(R.string.hea_sync_complete)
        val ref = TaskRef(scope, AndroidTaskNotifications.SYNC_SUMMARY)
        val session = AccountSession(AccountRecord(scope, UserIdentity(scope.userId, "Test user")), "one", SessionMode.ONLINE)
        withContext(Dispatchers.Main) {
            val first = client.beginSync(scope, session.generation)
            try {
                val initial = client.foregroundNotice(first)
                assertEquals(category, collapsed(initial))
                assertNull(initial.extras.getCharSequence(Notification.EXTRA_TEXT))
                assertNull(initial.contentIntent)
                client.updateSync(first, active, listOf(shared))
                val peer = client.foregroundNotice(first)
                assertEquals("$category · $active", collapsed(peer))
                assertEquals("Test NAS · Other", peer.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                assertNull(peer.contentIntent)
                privateCard(peer)
                client.updateSync(first, active, listOf(participant, shared))
                val mine = client.foregroundNotice(first)
                val ticket = requireNotNull(first.identity.ticket)
                val launchable = context.packageManager.getLaunchIntentForPackage(context.packageName) != null
                assertTrue(first.identity.canOpen(session, ticket))
                assertEquals(launchable, AndroidTaskNotifications.ownsNotice(ref, ticket))
                assertEquals(launchable, AndroidTaskNotifications.canOpenSync(session, ticket))
                assertFalse(AndroidTaskNotifications.canOpenSync(session.copy(generation = "two"), ticket))
                assertEquals(launchable, mine.contentIntent != null)
                val one = java.text.NumberFormat.getIntegerInstance(context.resources.configuration.locales[0]).format(1)
                assertEquals("$identity +$one", mine.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                assertEquals(listOf(active, identity, "Test NAS · Other"),
                    mine.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().lines())
                assertEquals(category, collapsed(mine.publicVersion))
                privateCard(mine)
                client.releaseAccount(shared.grant.scope)
                assertFalse(AndroidTaskNotifications.ownsNotice(ref, ticket))
                assertNull(client.foregroundNotice(first).extras.getCharSequence(Notification.EXTRA_TEXT))
                client.updateSync(first, active, listOf(participant))
                val returned = requireNotNull(first.identity.ticket)
                assertNotEquals(ticket, returned)
                assertFalse(client.releaseSync(session.copy(generation = "two")))
                assertTrue(client.releaseSync(session))
                assertFalse(AndroidTaskNotifications.ownsNotice(ref, returned))
                client.updateSync(first, active, listOf(participant))
                assertNull(client.foregroundNotice(first).contentIntent)
            } finally { client.releaseAccount(scope) }
        }
    }

    @Test fun unresolvedTransferDoesNotOfferDetailsActionsOrCompletion(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger, targetName = { scope.server.deviceId },
            accountName = { "Test user" })
        val upload = row("unresolved", 1)
        try {
            client.publish(upload)
            val notice = requireNotNull(awaitNotice(client, upload) { title(it) == context.getString(R.string.hea_transfer_channel) })
            assertNull(notice.contentIntent)
            assertTrue(notice.actions.isNullOrEmpty())
            assertNull(notice.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            assertFalse(notice.extras.toString().contains(scope.server.deviceId))
            privateCard(notice)
            client.publish(upload.copy(state = TaskState.SUCCEEDED))
            awaitNotice(client, upload) { it == null }
        } finally { client.releaseAccount(scope) }
    }

    @Test fun upgradeRemovesLegacySyncChannelAndKeepsCurrentAndUnrelatedCards(): Unit = runBlocking {
        val transfer = AndroidTaskNotifications.CHANNEL
        val legacy = "flashnas_sync"
        val other = "fixture_media_controls"
        val slots = mapOf(8281 to legacy, AndroidTaskNotifications.NOTICE_ID to transfer, 8283 to other)
        try {
            for ((id, channel) in slots) {
                manager.createNotificationChannel(android.app.NotificationChannel(channel, channel, NotificationManager.IMPORTANCE_LOW))
                manager.notify(id, Notification.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_transfer_control).setContentTitle(channel).build())
            }
            val originalImportance = manager.getNotificationChannel(transfer).importance
            suspend fun awaitCards(expected: Set<Int>) = withTimeout(5_000) {
                while (manager.activeNotifications.map { it.id }.filter { it in slots }.toSet() != expected) delay(30)
            }
            awaitCards(slots.keys)
            AndroidTaskNotifications.removeLegacyNotifications(manager)
            awaitCards(setOf(AndroidTaskNotifications.NOTICE_ID, 8283))
            assertNull(manager.getNotificationChannel(legacy))
            assertEquals(originalImportance, manager.getNotificationChannel(transfer).importance)
            assertNotNull(manager.getNotificationChannel(other))
            // A cold process may never create an account publisher. Include an old
            // tagged card sharing the current ID and a legacy per-task card.
            val stale = Notification.Builder(context, transfer)
                .setSmallIcon(R.drawable.ic_transfer_control).setContentTitle("stale").build()
            manager.notify("old", AndroidTaskNotifications.NOTICE_ID, stale)
            manager.notify(8284, stale)
            withTimeout(5_000) {
                while (manager.activeNotifications.count { it.notification.channelId == transfer } != 3) delay(30)
            }
            AndroidTaskNotifications.clearPreviousProcess(manager)
            withTimeout(5_000) {
                while (manager.activeNotifications.any { it.notification.channelId == transfer }) delay(30)
            }
            awaitCards(setOf(8283))
            assertEquals(originalImportance, manager.getNotificationChannel(transfer).importance)
        } finally {
            manager.cancel("old", AndroidTaskNotifications.NOTICE_ID)
            manager.cancel(8284)
            slots.keys.forEach { manager.cancel(it) }
            manager.deleteNotificationChannel(other)
            manager.deleteNotificationChannel(legacy)
        }
    }

    @Test fun syncAndTransfersKeepOneOsCardInEitherStopOrder(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val activity = ins.startActivitySync(android.content.Intent(context, UidtDeadlineActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            foregroundUpload = { true })
        val upload = row("handoff", 1)
        val intent = android.content.Intent(context, SyncNoticeFixture::class.java)
            .putExtra("device", scope.server.deviceId).putExtra("user", scope.userId)
        suspend fun onlyTitle(expected: Int) {
            withTimeout(12_000) {
                while (true) {
                    val active = manager.activeNotifications
                    assertTrue("Duplicate app notifications: "+active.map { it.id }, active.size <= 1)
                    if (active.singleOrNull()?.let { it.id == AndroidTaskNotifications.NOTICE_ID &&
                            title(it.notification) == context.getString(expected) } == true) break
                    delay(50)
                }
            }
        }
        try {
            context.startForegroundService(intent)
            onlyTitle(R.string.hea_sync_title)
            client.publish(upload)
            onlyTitle(R.string.hea_upload)
            client.publish(upload.copy(state = TaskState.SUCCEEDED))
            onlyTitle(R.string.hea_sync_title)
            client.publish(upload)
            onlyTitle(R.string.hea_upload)
            context.stopService(intent)
            withTimeout(6_000) { while (SyncNoticeFixture.running) delay(50) }
            onlyTitle(R.string.hea_upload)
            client.publish(upload.copy(state = TaskState.SUCCEEDED))
            awaitNotice(client, upload) { it == null }
        } finally {
            context.stopService(intent)
            client.remove(upload.ref)
            ins.runOnMainSync { activity.finish() }
        }
    }
    @Test fun oneFailedBackupKeepsRunningAndPartialCompletionCounts(): Unit = runBlocking {
        var counts = BackupProgress.fromStates(listOf(TaskState.FAILED, TaskState.RUNNING))
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            backupCounts = { counts })
        val failed = row("failed", state = TaskState.FAILED)
        val running = row("running")
        val failure = context.getString(R.string.hea_backup_failed_count, 1)
        fun content(n: Notification?) = n?.extras?.getCharSequence(Notification.EXTRA_TEXT).toString()
        try {
            client.publish(failed)
            client.publish(running)
            awaitNotice(client, running) { it != null && it.flags and Notification.FLAG_ONGOING_EVENT != 0 &&
                content(it).contains(failure) && content(it).contains(context.getString(R.string.hea_backup_quantity, "0", "1")) }
            counts = BackupProgress.fromStates(listOf(TaskState.FAILED, TaskState.SUCCEEDED))
            client.publish(running.copy(state = TaskState.SUCCEEDED))
            awaitNotice(client, failed) { it?.category == Notification.CATEGORY_STATUS &&
                content(it).contains(failure) && content(it).contains(context.getString(R.string.hea_backup_count, 1, 2)) }
        } finally {
            client.remove(failed.ref)
            client.remove(running.ref)
        }
    }

    @Test fun mixedBackupShowsWaitingOnlyAfterTheRunningFileStops(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        val blocked = row("blocked", state = TaskState.WAITING_NETWORK)
        val running = row("running")
        val wait = context.getString(R.string.hea_wait_network)
        fun saysWaiting(notice: Notification?) = notice?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.contains(wait) == true
        try {
            client.publish(blocked)
            awaitNotice(client, blocked, ::saysWaiting)
            client.publish(running)
            awaitNotice(client, running) { title(it) == context.getString(R.string.hea_backup) && !saysWaiting(it) }
            client.publish(running.copy(state = TaskState.SUCCEEDED))
            awaitNotice(client, blocked, ::saysWaiting)
        } finally {
            client.remove(blocked.ref)
            client.remove(running.ref)
        }
    }
    @Test fun mixedKindsAndPlanningShareOneCompactCard(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        val backup = row("backup"); val second = row("backup2"); val upload = row("upload", 1); val download = row("download", 2)
        val rows = listOf(backup, second, upload, download)
        try {
            client.planning(scope, TaskState.RUNNING)
            rows.forEach { client.publish(it) }
            val expected = listOf(R.string.hea_backup, R.string.hea_upload, R.string.hea_download).joinToString(" · ") { context.getString(it) }
            val notice = requireNotNull(awaitNotice(client, backup) { expandedTitle(it) == expected })
            assertEquals(context.getString(R.string.hea_transfer_channel), title(notice))
            assertIdentity(notice)
            privateCard(notice)
            assertEquals(0, notice.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            assertFalse(notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("50%"))
            assertFalse(notice.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("private.jpg"))
            assertEquals(2,notice.actions.size)
            assertEquals(1, manager.activeNotifications.count { it.notification.channelId == AndroidTaskNotifications.CHANNEL })
            client.publish(backup.copy(state = TaskState.SUCCEEDED))
            client.endPlanning(scope)
            delay(5500)
            assertEquals(expected, expandedTitle(awaitNotice(client, backup) { it != null })) // second backup still owns the category
            client.publish(second.copy(state = TaskState.SUCCEEDED))
            client.publish(upload.copy(state = TaskState.CANCELLED))
            awaitNotice(client, download) { title(it) == context.getString(R.string.hea_download) }
            client.publish(download.copy(state = TaskState.SUCCEEDED))
            awaitNotice(client, download) { it == null } // no completion card
        } finally { rows.forEach { client.remove(it.ref) }; client.remove(backup.ref.copy(id = AndroidTaskNotifications.BACKUP_SUMMARY)) }
    }
    @Test fun progressUpdatesAreThrottledWithoutScanningAndCannotRevivePausedTasks(): Unit = runBlocking {
        val reads = AtomicInteger()
        var stored = row("progress", kind = 1)
        val client = AndroidTaskNotifications(context, logger, currentRecord = { reads.incrementAndGet(); stored },
            targetName = { "Test NAS" }, accountName = { "Test user" }, connectionPath = { ConnectionPath.DIRECT })
        try {
            client.publish(stored)
            val initial = requireNotNull(awaitNotice(client, stored) { it != null })
            reads.set(0)
            repeat(30) {
                assertTrue(client.publishProgress(stored.copy(progress=TransferProgress(80,100,2048),checkpoint=TaskCheckpoint(80,phase=TaskPhase.TRANSFERRING))))
            }
            assertEquals(0,reads.get())
            val updated = requireNotNull(awaitNotice(client, stored) { it?.extras?.getInt(Notification.EXTRA_PROGRESS)==80 })
            assertTrue(revision(updated)>revision(initial))
            assertTrue(updated.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("80%"))
            val route = context.getString(R.string.hea_route_direct)
            assertFalse(updated.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(route))
            assertTrue(updated.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains(route))
            assertIdentity(updated)
            privateCard(updated)
            val instrumentation=InstrumentationRegistry.getInstrumentation()
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cmd statusbar expand-notifications")).use { it.readBytes() }
            delay(3000)
            java.io.FileOutputStream(java.io.File(context.getExternalFilesDir(null), "ui6-notification.png")).use { output ->
                instrumentation.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG,100,output)
            }
            instrumentation.uiAutomation.executeShellCommand("cmd statusbar collapse").close()
            stored=stored.copy(state=TaskState.PAUSED);client.publish(stored)
            val paused=requireNotNull(awaitNotice(client,stored){it?.extras?.getCharSequence(Notification.EXTRA_TEXT).toString().contains(context.getString(R.string.hea_paused))})
            assertEquals(context.getString(R.string.hea_resume),paused.actions.first().title.toString())
            assertFalse(client.publishProgress(stored.copy(state=TaskState.RUNNING)))
            client.publish(stored.copy(state=TaskState.RUNNING)) // rereads authoritative PAUSED
            assertEquals(revision(paused),revision(requireNotNull(awaitNotice(client,stored){it!=null})))
        } finally { client.remove(stored.ref) }
    }
    @Test fun backupCountsAreSharedAcrossPublishersAndNeverUseSingleFilePercent(): Unit = runBlocking {
        val reads = AtomicInteger()
        var counts = BackupProgress(1000, 128, 0, 2, 870)
        fun publisher() = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            backupCounts = { reads.incrementAndGet(); counts })
        val client = publisher()
        val record = row("quantity")
        try {
            client.publish(record)
            val notice = requireNotNull(awaitNotice(client, record) { it != null })
            val text = notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
            assertEquals(context.getString(R.string.hea_backup_quantity, "128", "872"), text)
            assertFalse(text.contains("50%"))
            assertIdentity(notice)
            privateCard(notice)
            repeat(20) { publisher().publish(record) }
            assertEquals("Per-file publisher construction must not scan state again", 1, reads.get())
            if (InstrumentationRegistry.getArguments().getString("captureNotice") == "true") {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                try {
                    automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    delay(800)
                    val screenshot = requireNotNull(automation.takeScreenshot())
                    java.io.File(context.getExternalFilesDir(null), "backup-notification.png").outputStream().use {
                        screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                    screenshot.recycle()
                } finally { automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            }
            counts = counts.copy(completed = 129, waiting = 869)
            client.publishProgress(record.copy(progress = TransferProgress(90, 100, 1024)))
            awaitNotice(client, record) { it?.extras?.getCharSequence(Notification.EXTRA_TEXT).toString().contains(
                context.getString(R.string.hea_backup_quantity, "129", "871")) }
            client.planning(scope, TaskState.RUNNING)
            awaitNotice(client, record) { it?.extras?.getCharSequence(Notification.EXTRA_TEXT).toString().contains(
                context.getString(R.string.hea_backup_quantity, "129", "—")) }
        } finally { client.remove(record.ref); client.remove(record.ref.copy(id = AndroidTaskNotifications.BACKUP_SUMMARY)) }
    }
    @Test fun backgroundUploadCompletionUsesTheSameCard(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        val upload = row("fast-upload", 1)
        try {
            client.publish(upload)
            client.publish(upload.copy(state = TaskState.SUCCEEDED))
            val result = requireNotNull(awaitNotice(client, upload) { title(it) == context.getString(R.string.hea_upload_done) })
            assertEquals(0, result.flags and Notification.FLAG_ONGOING_EVENT)
            assertEquals(listOf(AndroidTaskNotifications.NOTICE_ID), manager.activeNotifications.map { it.id })
        } finally { client.remove(upload.ref); manager.cancel(AndroidTaskNotifications.NOTICE_ID) }
    }

    @Test fun ordinaryChangesCoalesceButAttentionIsPromptAndDeduplicated(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        val upload = row("rate-upload", 1); val download = row("rate-download", 2)
        try {
            client.publish(upload)
            val initial = requireNotNull(awaitNotice(client, upload) { it != null })
            client.publish(download)
            delay(300)
            assertEquals(revision(initial), revision(requireNotNull(awaitNotice(client, upload) { it != null })))
            client.publish(download.copy(state = TaskState.WAITING_PERMISSION))
            val attention = withTimeout(1500) { awaitNotice(client, upload) {
                it?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.contains(context.getString(R.string.hea_wait_permission)) == true
            } }
            privateCard(requireNotNull(attention))
            assertEquals(context.getString(R.string.hea_upload), title(attention))
            val version = revision(attention)
            repeat(50) { client.publish(download.copy(state = TaskState.WAITING_PERMISSION)) }
            assertEquals(version, revision(requireNotNull(awaitNotice(client, upload) { it != null })))
            client.publish(upload.copy(state = TaskState.SUCCEEDED))
            val problem = requireNotNull(awaitNotice(client, upload) { it != null && it.flags and Notification.FLAG_ONGOING_EVENT == 0 })
            assertEquals(context.getString(R.string.hea_download), title(problem))
            manager.cancel(AndroidTaskNotifications.NOTICE_ID)
            client.executionEnded(upload.ref)
            delay(3500)
            assertNull(awaitNotice(client, upload) { it == null }) // don't resurrect dismissed attention
        } finally { client.remove(upload.ref); client.remove(download.ref) }
    }
    @Test fun accountSwitchAndDeletedRecordsCannotReviveOldCards(): Unit = runBlocking {
        var allowed = true
        var stored: TaskRecord? = row("old")
        val old = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            canExecute = { allowed }, currentRecord = { stored })
        val original = requireNotNull(stored)
        val nextRow = row("next").let { it.copy(ref = it.ref.copy(scope = scope.copy(userId = "other")), request = it.request.copy(scope = scope.copy(userId = "other"))) }
        val next = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        try {
            old.publish(original); awaitNotice(old, original) { it != null }
            stored = null; old.publish(original); awaitNotice(old, original) { it == null }
            stored = original; old.publish(original); awaitNotice(old, original) { it != null }
            allowed = false
            next.publish(nextRow); old.reconcile(scope); old.publish(original)
            assertEquals(next.build(nextRow).contentIntent, awaitNotice(next, nextRow) { it?.contentIntent == next.build(nextRow).contentIntent }?.contentIntent)
            assertNotNull(awaitNotice(next, nextRow) { it != null })
            assertEquals(1, manager.activeNotifications.count { it.notification.channelId == AndroidTaskNotifications.CHANNEL })
        } finally { old.remove(original.ref); next.remove(nextRow.ref) }
    }
    @Test fun signInTakesPrecedenceOverSyncProgressBackupFailuresAndActions(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger, backupCounts = {
            BackupProgress.fromStates(listOf(TaskState.RUNNING, TaskState.FAILED))
        }, accountName = { "private.account" }, targetName = { "private.target" })
        val upload = row("active", 1)
        val blocked = row("waiting", state = TaskState.WAITING_AUTHENTICATION)
        val sync = withContext(Dispatchers.Main) { client.beginSync(scope, "waiting") }
        try {
            client.publish(upload)
            client.publish(row("failed", state = TaskState.FAILED))
            client.publish(blocked)
            withContext(Dispatchers.Main) { client.updateSync(sync, "waiting again") }
            val notification = requireNotNull(awaitNotice(client, blocked) { title(it) == context.getString(R.string.hea_wait_auth) })
            assertTrue(notification.actions.isNullOrEmpty())
            assertEquals(0, notification.flags and Notification.FLAG_ONGOING_EVENT)
            assertNull(notification.extras.getCharSequence(Notification.EXTRA_TEXT))
            // Notification.Builder may populate the progress extras even for plain text.
            assertEquals(0, notification.extras.getInt(Notification.EXTRA_PROGRESS))
            assertEquals(0, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            assertFalse(notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
            assertFalse(notification.extras.toString().contains("private."))
            client.releaseAccount(scope)
            withContext(Dispatchers.Main) { client.endSync(sync) }
            awaitNotice(client, blocked) { it == null }
        } finally { client.releaseAccount(scope) }
    }

    @Test fun staleServiceDetachesItsNeutralCardWithoutRevivingOldCounts(): Unit = runBlocking {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val generation = AtomicInteger(1)
        val old = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            ownsGrant = { generation.get() == 1 },
            backupCounts = {
                started.complete(Unit)
                resume.await()
                BackupProgress.fromStates(listOf(TaskState.FAILED))
            })
        val next = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        val backup = row("late-counts")
        val other = scope.copy(userId = "other")
        val window = withContext(Dispatchers.Main) { old.beginSync(scope, "old") }
        val pending = launch { old.publish(backup) }
        try {
            withTimeout(5_000) { started.await() }
            generation.incrementAndGet()
            old.releaseAccount(scope)
            withContext(Dispatchers.Main) { manager.notify(AndroidTaskNotifications.NOTICE_ID, old.startupNotice()) }
            awaitNotice(old, backup) { it != null }
            withContext(Dispatchers.Main) { old.endSync(window) }
            awaitNotice(old, backup) { it == null }
            next.releaseAccount(other, needsLogin = true)
            awaitNotice(next, backup) { title(it) == context.getString(R.string.hea_wait_auth) }
            next.releaseAccount(other)
            generation.incrementAndGet()
            val current = withContext(Dispatchers.Main) {
                next.beginSync(scope, "checking").also { next.updateSync(it, "current", listOf(participant)) }
            }
            val notice = requireNotNull(awaitNotice(next, backup) {
                collapsed(it) == context.getString(R.string.hea_sync_title) + " · current" &&
                    it?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == identity
            })
            resume.complete(Unit)
            withTimeout(5_000) { pending.join() }
            withContext(Dispatchers.Main) {
                old.updateSync(window, "late")
                old.endSync(window)
                assertEquals(revision(notice), revision(next.foregroundNotice(current)))
            }
            assertEquals(revision(notice), revision(manager.activeNotifications.single {
                it.id == AndroidTaskNotifications.NOTICE_ID
            }.notification))
        } finally {
            resume.complete(Unit)
            pending.cancelAndJoin()
            next.releaseAccount(other)
            next.releaseAccount(scope)
        }
    }

    @Test fun expiredGrantCannotPublishRemoveOrTakeOverAfterSameAccountReturns(): Unit = runBlocking {
        var generation = 1
        val old = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            ownsGrant = { it == scope && generation == 1 })
        val control = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        val backup = row("old")
        val sync = withContext(Dispatchers.Main) { old.beginSync(scope, "fixture") }
        val queue = withContext(Dispatchers.Main) { old.beginQueue(scope) }
        try {
            old.publish(backup)
            old.publishProgress(backup.copy(revision = 2))
            generation++
            control.releaseAccount(scope, needsLogin = true)
            awaitNotice(control, backup) { title(it) == context.getString(R.string.hea_wait_auth) }
            val next = row("new", 1)
            control.clearLoginReminder(scope)
            control.publish(next)
            old.publish(backup)
            old.remove(next.ref)
            old.reconcile(scope)
            old.executionEnded(backup.ref)
            assertFalse(old.publishProgress(backup))
            withContext(Dispatchers.Main) {
                old.updateSync(sync, "late")
                old.endQueue(queue)
                old.endSync(sync)
            }
            awaitNotice(control, next) { title(it) == context.getString(R.string.hea_upload) }
            delay(5_300)
            assertEquals(context.getString(R.string.hea_upload),
                title(manager.activeNotifications.single { it.id == AndroidTaskNotifications.NOTICE_ID }.notification))
            control.releaseAccount(scope)
            awaitNotice(control, next) { it == null }
        } finally { control.releaseAccount(scope) }
    }

    @Test fun bulkDatabaseControlReconcilesWithoutIndividualCallbacks(): Unit = runBlocking {
        val stored = ConcurrentHashMap<TaskRef, TaskRecord>()
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            currentRecord = { stored[it] })
        val rows = listOf(row("bulk-running"), row("bulk-auth", state = TaskState.WAITING_AUTHENTICATION), row("bulk-failed", state = TaskState.FAILED))
        try {
            rows.forEach { stored[it.ref] = it; client.publish(it) }
            awaitNotice(client, rows.first()) { it != null }
            rows.forEach { stored[it.ref] = it.copy(state = TaskState.CANCELLED) }
            client.reconcile(scope)
            awaitNotice(client, rows.first()) { it == null }
        } finally { rows.forEach { client.remove(it.ref) } }
    }
    @Test fun currentAppLanguageRefreshesSameWorkingState(): Unit = runBlocking {
        var tag = "en-US"
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" },
            localizedContext = {
            val config = android.content.res.Configuration(context.resources.configuration)
            config.setLocales(android.os.LocaleList.forLanguageTags(tag)); context.createConfigurationContext(config)
        })
        val row = row("locale")
        try {
            client.publish(row); awaitNotice(client, row) { title(it) == "Backing up" }
            tag = "zh-CN"; client.refreshLanguage(scope)
            awaitNotice(client, row) { title(it) == "正在备份" }
        } finally { client.remove(row.ref) }
    }
    @Test fun coalescedPauseUpdatesEveryBackupEntry(): Unit = runBlocking {
        val client = AndroidTaskNotifications(context, logger, targetName = { "Test NAS" }, accountName = { "Test user" })
        val rows = (0 until 50).map { row("batch-$it") }
        try {
            rows.forEach { client.publish(it) }
            awaitNotice(client, rows.first()) { it != null }
            client.coalesceBackupUpdates { rows.forEach { client.publish(it.copy(state = TaskState.PAUSED)) } }
            awaitNotice(client, rows.first()) { it?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.contains(context.getString(R.string.hea_paused)) == true }
        } finally { rows.forEach { client.remove(it.ref) } }
    }
}

// Real Android foreground execution window, using the product notification owner with a synthetic account.
class SyncNoticeFixture : android.app.Service() {
    private val notices by lazy { AndroidTaskNotifications(this, Logger("notice.fixture", AndroidDiagnosticLogs(this))) }
    private lateinit var window: AndroidTaskNotifications.SyncWindow
    override fun onBind(intent: android.content.Intent?) = null
    override fun onStartCommand(intent: android.content.Intent, flags: Int, startId: Int): Int {
        val scope = AccountScope(ServerIdentity(requireNotNull(intent.getStringExtra("device"))), requireNotNull(intent.getStringExtra("user")))
        window = notices.beginSync(scope, getString(R.string.hea_sync_checking))
        androidx.core.app.ServiceCompat.startForeground(this, AndroidTaskNotifications.NOTICE_ID, notices.foregroundNotice(window),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        running = true
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_DETACH)
        notices.endSync(window)
        running = false
        super.onDestroy()
    }
    companion object { @Volatile var running = false }
}
