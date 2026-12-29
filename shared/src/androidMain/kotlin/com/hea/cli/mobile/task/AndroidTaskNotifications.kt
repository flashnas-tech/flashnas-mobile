package com.hea.cli.mobile.task

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.AccountSession
import com.hea.cli.mobile.client.AlbumImportResult
import com.hea.cli.mobile.client.albumImportResult
import com.hea.cli.mobile.miniapp.SyncParticipant
import com.hea.cli.mobile.shared.R
import com.hea.cli.mobile.storage.storageKey
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

/** One account-owned, throttled transfer card following the Android notification prototype. */
class AndroidTaskNotifications(context: Context, private val logger: Logger,
    private val localizedContext: (() -> Context)? = null,
    private val canExecute: suspend () -> Boolean = { true },
    private val currentRecord: (suspend (TaskRef) -> TaskRecord?)? = null,
    private val targetName: () -> String = { "" },
    private val connectionPath: (TaskRef) -> com.hea.cli.protocol.common.ConnectionPath? = { null },
    private val accountName: () -> String = { "" },
    private val backupCounts: (suspend () -> BackupProgress)? = null,
    private val backupActivity: () -> PhotoBackupActivity? = { null },
    private val foregroundUpload: suspend (TaskRecord) -> Boolean = { false },
    private val isForeground: () -> Boolean = { true },
    private val backgroundRecordingReady: suspend (TaskRecord) -> Boolean = { false },
    // Compare the in-memory authorization generation again after every suspending read.
    private val ownsGrant: (AccountScope) -> Boolean = { true }) : TaskNotifications {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)
    private var batchDepth = 0
    private val batchRefs = mutableSetOf<TaskRef>()
    init {
        try {
            val system = context.getSystemService(NotificationManager::class.java)
            system.createNotificationChannel(
                NotificationChannel(CHANNEL, (localizedContext?.invoke() ?: context).getString(R.string.hea_transfer_channel), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) })
            if (!cleanedLegacy.get()) {
                removeLegacyNotifications(system)
                cleanedLegacy.set(true)
            }
        } catch (error: RuntimeException) {
            logger.warn("notification.channel_unavailable", mapOf("type" to error.javaClass.simpleName))
        }
    }
    fun state(): AndroidNotificationState {
        return permissionState(context)
    }
    fun id(ref: TaskRef): Int = (storageKey(ref.scope.server.deviceId + "\u0000" + ref.scope.userId + "\u0000" + ref.id).take(7).toLong(16).toInt() + 10_000)
    private fun tag(ref: TaskRef) = storageKey(ref.scope.server.deviceId + "\u0000" + ref.scope.userId) + ":" + ref.id
    // Account keys still isolate cached views and PendingIntents; only the OS slot is global.
    private fun sharedId(ref: TaskRef) = ref.scope

    class QueueWindow internal constructor(internal val owner: AccountScope, internal val initial: Notification)

    /** UIDT must attach a notification before queue preparation, even when no task is running yet. */
    fun beginQueue(scope: AccountScope): QueueWindow {
        val ref = TaskRef(scope, TRANSFER_SUMMARY)
        val owner = sharedId(ref)
        if (currentNotice() == null) noticeOwner = owner
        val window = QueueWindow(owner, neutralNotice())
        queueWindows.add(window)
        return window
    }

    fun queueNotice(window: QueueWindow): Notification = currentNotice() ?: window.initial

    fun endQueue(window: QueueWindow) {
        if (!queueWindows.remove(window)) {
            reconcileAfterDetach()
            return
        }
        if (noticeOwner == window.owner && currentNotice() == null) manager.cancel(NOTICE_ID)
    }

    // Service and UIDT callbacks and the notification publisher run on the main thread here.
    private fun currentNotice(): Notification? = noticeOwner?.let { owner ->
        displays[owner]?.notification ?: syncWindow?.takeIf { it.owner == owner && it.identity.valid() }?.notice
            ?: queueWindows.lastOrNull { it.owner == owner }?.initial
    }

    class SyncWindow internal constructor(internal val identity: SyncNoticeOwner, internal var notice: Notification) {
        internal val owner get() = identity.scope
        internal var content: Pair<String, String>? = null
    }

    fun startupNotice(): Notification = currentNotice() ?: neutralNotice()

    private fun publicNotice(localized: Context, title: Int) = NotificationCompat.Builder(localized, CHANNEL)
        .setSmallIcon(R.drawable.ic_transfer_control).setContentTitle(localized.getString(title)).setShowWhen(false)
        .setSilent(true).build()

    private fun neutralNotice(login: TaskRef? = null): Notification {
        val localized = localizedContext?.invoke() ?: context
        val title = if (login == null) R.string.hea_transfer_channel else R.string.hea_wait_auth
        return NotificationCompat.Builder(localized, CHANNEL)
            .setSmallIcon(R.drawable.ic_transfer_control).setContentTitle(localized.getString(title))
            .setSilent(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotice(localized, R.string.hea_transfer_channel))
            .addExtras(android.os.Bundle().apply { putLong(DISPLAY_REVISION, displayRevision.incrementAndGet()) })
            .apply { if (login != null) { setAutoCancel(true); attachOpen(this, login, TRANSFER_SUMMARY) } }
            .build()
    }

    /** Runtime serializes changes of selection and grant. Do not await a worker under the OS slot lock. */
    internal suspend fun releaseAccount(scope: AccountScope, needsLogin: Boolean = false) =
        withContext(Dispatchers.Main.immediate) {
            val sync = syncWindow
            if (sync?.owner == scope) syncWindow = null
            else if (sync != null && sync.identity.actors.any { it.grant.scope == scope }) {
                // A shared peer lost its grant. Don't keep its name or the old combined status.
                updateSync(sync, "", emptyList())
            }
            queueWindows.removeAll { it.owner == scope }
            val selected = noticeOwner == scope
            if (selected) noticeOwner = null
            discard(scope)
            if (needsLogin && noticeOwner == null) {
                noticeOwner = scope
                displays[scope] = Display().apply {
                    loginRequired = true
                    notification = neutralNotice(TaskRef(scope, TRANSFER_SUMMARY))
                }
            }
            if (selected || noticeOwner == scope) {
                renderCurrent()
                reconcileAfterDetach()
            }
        }

    internal suspend fun clearLoginReminder(scope: AccountScope) = withContext(Dispatchers.Main.immediate) {
        if (displays[scope]?.loginRequired == true) discard(scope)
    }

    internal suspend fun releaseSync(session: AccountSession): Boolean = withContext(Dispatchers.Main.immediate) {
        val window = syncWindow?.takeIf { it.identity.belongsTo(session) } ?: return@withContext false
        endSync(window)
        true
    }

    fun restoreAfterDetach() {
        renderCurrent()
        reconcileAfterDetach()
    }

    // Android can reject cancel() while the old service/job still owns the shared ID,
    // or deliver a queued notify after stopForeground. Read the live slot on every check.
    private fun reconcileAfterDetach() {
        detachCheck?.cancel()
        detachCheck = handoffScope.launch {
            repeat((HANDOFF_WINDOW_MS / HANDOFF_INTERVAL_MS).toInt()) {
                delay(HANDOFF_INTERVAL_MS)
                try {
                    val actual = context.getSystemService(NotificationManager::class.java).activeNotifications
                        .firstOrNull { it.id == NOTICE_ID && it.tag == null }?.notification
                    val wanted = currentNotice()
                    when {
                        wanted == null -> if (actual != null) manager.cancel(NOTICE_ID)
                        actual != null -> if (actual.extras.getLong(DISPLAY_REVISION) != wanted.extras.getLong(DISPLAY_REVISION))
                            manager.notify(NOTICE_ID, wanted)
                        wanted.flags and Notification.FLAG_ONGOING_EVENT != 0 -> manager.notify(NOTICE_ID, wanted)
                    }
                } catch (error: RuntimeException) {
                    logger.warn("notification.handoff_unavailable", mapOf("type" to error.javaClass.simpleName))
                }
            }
        }
    }

    internal fun beginSync(scope: AccountScope, generation: String, isCurrent: () -> Boolean = { true },
        allowed: (SyncParticipant) -> Boolean = { true }): SyncWindow {
        val identity = SyncNoticeOwner(scope, generation, isCurrent, allowed)
        val window = SyncWindow(identity, syncNotice(identity, ""))
        if (!identity.active()) return window
        noticeOwner = scope
        displays.keys.filter { it != scope }.forEach(::discard)
        syncWindow = window
        return window
    }

    fun foregroundNotice(window: SyncWindow): Notification =
        currentNotice() ?: if (ownsWindow(window)) window.notice else neutralNotice()

    internal fun ownsWindow(window: SyncWindow) = syncWindow === window && window.identity.active()

    internal fun updateSync(window: SyncWindow, text: String, actors: List<SyncParticipant> = emptyList()) {
        if (!ownsWindow(window) || noticeOwner != window.owner) return
        val previous = window.identity.actors
        window.identity.replace(actors)
        val next = text to language()
        if (previous == window.identity.actors && window.content == next) return
        window.content = next
        window.notice = syncNotice(window.identity, text)
        if (displays[window.owner]?.notification == null) manager.notify(NOTICE_ID, window.notice)
    }

    fun endSync(window: SyncWindow) {
        if (syncWindow === window) {
            syncWindow = null
            if (noticeOwner == window.owner) renderCurrent()
        } else if (currentNotice() == null) manager.cancel(NOTICE_ID)
        reconcileAfterDetach()
    }

    private fun syncNotice(identity: SyncNoticeOwner, text: String): Notification {
        val localized = localizedContext?.invoke() ?: context
        val category = localized.getString(R.string.hea_sync_title)
        val labels = SyncNoticeText.from(identity.actors, localized.resources.configuration.locales[0])
        return NotificationCompat.Builder(localized, CHANNEL)
            .setSmallIcon(R.drawable.ic_transfer_control).setContentTitle(category)
            .setOngoing(true).setSilent(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotice(localized, R.string.hea_sync_title))
            .addExtras(android.os.Bundle().apply { putLong(DISPLAY_REVISION, displayRevision.incrementAndGet()) })
            .apply {
                if (labels != null) {
                    setContentTitle("$category · $text")
                    setContentText(labels.compact)
                    setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(category).bigText("$text\n${labels.full}"))
                    identity.ticket?.let { attachOpen(this, TaskRef(identity.scope, SYNC_SUMMARY), SYNC_SUMMARY, it) }
                }
            }.build()
    }

    private fun renderCurrent() {
        val notice = currentNotice()
        if (notice != null) manager.notify(NOTICE_ID, notice) else manager.cancel(NOTICE_ID)
    }

    private fun kind(record: TaskRecord) = when (record.request.payload) {
        is TaskPayload.Download, is TaskPayload.RemoteDownload -> R.string.hea_download
        is TaskPayload.Upload -> R.string.hea_upload
        else -> R.string.hea_backup
    }
    private fun attention(state: TaskState): Int? = when (state) {
        TaskState.WAITING_PERMISSION -> R.string.hea_wait_permission
        TaskState.WAITING_AUTHENTICATION -> R.string.hea_wait_auth
        TaskState.FAILED -> R.string.hea_failed
        TaskState.PAUSED -> R.string.hea_paused
        TaskState.WAITING_NETWORK -> R.string.hea_wait_network
        TaskState.RECONCILIATION_REQUIRED, TaskState.ORPHANED -> R.string.hea_needs_review
        else -> null
    }
    /** Required immediately by WorkManager/UIDT even if ordinary display changes are coalescing. */
    fun build(record: TaskRecord): Notification = if (!ownsGrant(record.ref.scope)) neutralNotice()
        else if (record.state == TaskState.WAITING_AUTHENTICATION) neutralNotice(record.ref)
        else displays[sharedId(record.ref)]?.notification
        ?: buildNotice(record.ref, View(listOf(kind(record)), listOfNotNull(attention(record.state)), language(),
            detail = Item(kind(record), record.state, record), target = targetName(), account = accountName(),
            route = if (record.state == TaskState.RUNNING) connectionPath(record.ref) else null,
            photoStatus = if (record.isPhotoBackupTask()) backupActivity()?.status ?: PhotoBackupStatus.QUEUED else null))

    private fun buildNotice(ref: TaskRef, view: View, ticket: String? = null): Notification {
        if (R.string.hea_wait_auth in view.attention) return neutralNotice(ref)
        val localized = localizedContext?.invoke() ?: context
        val identity = NotificationIdentity.of(ref.scope, view.target, view.account) ?: return neutralNotice()
        fun heading(title: String) = "$title · ${identity.compact(9)}"
        val completed = view.completion?.let { localized.getString(it.title) }
        if (completed != null && view.failedBackups == 0 && view.kinds.isEmpty() && view.attention.isEmpty()) {
            return NotificationCompat.Builder(localized, CHANNEL).setSmallIcon(R.drawable.ic_transfer_control)
                .setContentTitle(heading(completed)).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNotice(localized, R.string.hea_transfer_channel))
                .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(completed).bigText(identity.full))
                .setSilent(true).setAutoCancel(true).setOnlyAlertOnce(true).setShowWhen(false)
                .apply { attachOpen(this, ref, TRANSFER_SUMMARY, ticket) }.build()
        }
        fun titleFor(kind: Int) = localized.getString(
            if (kind == R.string.hea_backup) view.photoStatus?.labelRes ?: kind else kind)
        val title = view.kinds.joinToString(" · ") { titleFor(it) }
            .ifEmpty { titleFor(view.detail?.kind ?: R.string.hea_needs_review) }
        val detail = view.detail
        val row = detail?.record
        val running = row?.state == TaskState.RUNNING
        val phase = when (row?.checkpoint?.phase) {
            TaskPhase.READING -> R.string.hea_phase_read
            TaskPhase.EXTRACTING -> R.string.hea_phase_extract
            TaskPhase.SYNCING -> R.string.hea_phase_sync
            else -> if (row?.ref?.id == BACKUP_SUMMARY) R.string.hea_phase_read else null
        }
        val backup = detail?.kind == R.string.hea_backup
        val progress = row?.progress
        val total = progress?.totalBytes?.takeIf { it > 0 }
        val albumItems = (row?.request?.payload as? TaskPayload.Download)?.albumItems
        val percent = if (albumItems != null && running) ((row?.checkpoint?.albumSaved ?: 0) * 100L / albumItems).toInt()
            else if (!backup && total != null && phase == null && running) ((progress.completedBytes.toDouble() / total) * 100).toInt().coerceIn(0, 100) else null
        val route = view.route?.let { path -> localized.getString(when (path) {
            com.hea.cli.protocol.common.ConnectionPath.DIRECT -> R.string.hea_route_direct
            com.hea.cli.protocol.common.ConnectionPath.RELAY -> R.string.hea_route_relay
            com.hea.cli.protocol.common.ConnectionPath.UNKNOWN -> R.string.hea_route_pending
        }) }.orEmpty()
        val failureCount = view.failedBackups.takeIf { it > 0 }?.let { localized.getString(R.string.hea_backup_failed_count, it) }
        val attentionText = (view.attention.filterNot { backup && it == view.photoStatus?.labelRes }
            .map { localized.getString(it) } + listOfNotNull(failureCount)).joinToString(" · ")
        val status = listOfNotNull(completed, if (backup) listOf(if (view.backupCounts?.finished == true && !view.planning && view.failedBackups > 0)
            localized.getString(R.string.hea_backup_count, view.backupCounts.completed, view.backupCounts.total)
        else localized.getString(R.string.hea_backup_quantity,
            view.backupCounts?.completed?.toString() ?: "—",
            view.backupCounts?.takeUnless { view.planning }?.let { (it.total - it.completed - it.failed).coerceAtLeast(0).toString() } ?: "—"), attentionText).filter(String::isNotBlank).joinToString(" · ")
        else listOfNotNull(
            phase?.takeIf { running }?.let { localized.getString(it) },
            percent?.let { "$it%" },
            progress?.bytesPerSecond?.takeIf { running && phase == null && it > 0 }?.let {
                "${android.text.format.Formatter.formatShortFileSize(localized, it)}/s"
            },
            attentionText.takeIf { it.isNotBlank() }
        ).joinToString(" · ").ifEmpty { localized.getString(if (running) R.string.hea_running else R.string.hea_queued) }
        ).filter(String::isNotBlank).joinToString(" · ")
        val activeLabel = localized.getString(R.string.hea_transfer_active_count, view.activeCount)
        val bytes = if (!backup && progress != null && phase == null) listOfNotNull(
            android.text.format.Formatter.formatShortFileSize(localized, progress.completedBytes),
            total?.let { android.text.format.Formatter.formatShortFileSize(localized, it) }).joinToString(" / ") else ""
        // Progress belongs to the displayed current task, never a fabricated whole-backup percentage.
        val filename = when (val payload = row?.request?.payload) {
            is TaskPayload.Upload -> payload.fileName
            is TaskPayload.Backup -> ""
            is TaskPayload.Download -> if (albumItems != null) payload.photos?.albumName.orEmpty() else payload.photos?.fileName.orEmpty()
            else -> ""
        }
        val facts = listOf(bytes, route, activeLabel.takeIf { !backup && view.activeCount > 1 }.orEmpty())
            .filter(String::isNotBlank).joinToString(" · ")
        val expanded = listOf(status, identity.full, filename, facts).filter(String::isNotBlank).joinToString("\n")
        val compactTitle = if (view.kinds.size > 1) localized.getString(R.string.hea_transfer_channel) else title
        return NotificationCompat.Builder(localized, CHANNEL)
            .setSmallIcon(R.drawable.ic_transfer_control).setContentTitle(heading(compactTitle))
            .setContentText(status)
            .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(title).bigText(expanded))
            .apply {
                if (running && !backup) setProgress(if (percent != null) 100 else 0, percent ?: 0, percent == null)
                if (row != null) {
                    val command = when (row.state) {
                        TaskState.RUNNING, TaskState.WAITING_NETWORK -> "pause" to R.string.hea_pause
                        TaskState.PAUSED -> "resume" to R.string.hea_resume
                        TaskState.FAILED -> "retry" to R.string.hea_retry
                        else -> null
                    }
                    command?.let { attachAction(this, row, it.first, localized.getString(it.second), ticket) }
                    if (command != null) attachAction(this, row, "cancel", localized.getString(R.string.hea_cancel), ticket)
                }
            }
            .setShowWhen(false).setOnlyAlertOnce(true).setSilent(true)
            .setOngoing(view.kinds.isNotEmpty()).setAutoCancel(view.kinds.isEmpty())
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(if (view.kinds.isEmpty() && view.failedBackups > 0 && (view.backupCounts?.completed ?: 0) > 0 && view.attention.isEmpty()) NotificationCompat.CATEGORY_STATUS else if (view.kinds.isEmpty()) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_PROGRESS)
            .setPublicVersion(publicNotice(localized, R.string.hea_transfer_channel))
            .apply { attachOpen(this, ref, TRANSFER_SUMMARY, ticket) }.build()
    }
    private fun attachAction(builder: NotificationCompat.Builder, row: TaskRecord, command: String, label: String, ticket: String?) {
        val backup = row.request.payload is TaskPayload.Backup || row.request.payload is TaskPayload.AlbumMetadataBackup
        val ref = if (backup) row.ref.copy(id = BACKUP_SUMMARY) else row.ref
        val intent = Intent(context, AndroidTaskActionReceiver::class.java).apply {
            action = command
            data = android.net.Uri.Builder().scheme("hea-task").authority(command)
                .appendPath(ref.scope.server.deviceId).appendPath(ref.scope.userId).appendPath(ref.id)
                .apply { if (ticket != null) appendPath(ticket) }.build()
            if (ticket != null) putExtra(EXTRA_WINDOW, ticket)
            putExtra("device", ref.scope.server.deviceId); putExtra("user", ref.scope.userId)
            putExtra("task", ref.id); putExtra("backup", backup)
        }
        builder.addAction(0, label, PendingIntent.getBroadcast(context, id(ref), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }
    private fun attachOpen(builder: NotificationCompat.Builder, ref: TaskRef, target: String, ticket: String? = null) {
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            intent.action = OPEN_TASK
            intent.data = android.net.Uri.Builder().scheme("hea-task").authority("open").appendPath(ref.scope.server.deviceId)
                .appendPath(ref.scope.userId).appendPath(target).apply { if (ticket != null) appendPath(ticket) }.build()
            if (ticket != null) intent.putExtra(EXTRA_WINDOW, ticket)
            intent.putExtra("device", ref.scope.server.deviceId).putExtra("user", ref.scope.userId)
                .putExtra("task", target)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            builder.setContentIntent(PendingIntent.getActivity(context, id(ref.copy(id = TRANSFER_SUMMARY)), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
    }

    /** Update only an already tracked attempt. No database scan/read per progress callback. */
    suspend fun publishProgress(record: TaskRecord): Boolean = publicationLock.withLock {
        if (!ownsGrant(record.ref.scope)) return@withLock false
        val display = displays[sharedId(record.ref)] ?: return@withLock false
        val old = display.entries[record.ref.id] ?: return@withLock false
        if (old.state != TaskState.RUNNING || record.state != TaskState.RUNNING || old.record.revision > record.revision) return@withLock false
        // Check the durable execution grant at most once per display interval, not per chunk.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - display.publishedAt >= STATE_INTERVAL_MS) {
            if (!withContext(Dispatchers.IO) { canExecute() }) {
                withContext(Dispatchers.Main.immediate) { if (ownsGrant(record.ref.scope)) discard(record.ref.scope) }
                return@withLock false
            }
        }
        withContext(Dispatchers.Main.immediate) {
            if (!ownsGrant(record.ref.scope)) return@withContext false
            val display = displays[sharedId(record.ref)] ?: return@withContext false
            val old = display.entries[record.ref.id] ?: return@withContext false
            if (old.state != TaskState.RUNNING || record.state != TaskState.RUNNING || old.record.revision > record.revision) return@withContext false
            display.entries[record.ref.id] = Item(kind(record), record.state, record)
            update(record.ref, display)
            true
        }
    }

    private suspend fun refreshCounts(display: Display) {
        val read = backupCounts ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (display.countsReadAt != null && now - display.countsReadAt!! < STATE_INTERVAL_MS) return
        display.countsReadAt = now
        try {
            display.counts = withContext(Dispatchers.IO) { read() }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { logger.warn("notification.counts_unavailable", mapOf("type" to e.javaClass.simpleName)) }
    }
    /** One replaceable, owner-scoped result per batch. System foreground-service progress stays separate. */
    private fun libraryResult(record: TaskRecord, total: Int) {
        val ref = record.ref
        val result = record.albumImportResult()
        if (result == null) {
            manager.cancel(tag(ref),id(ref))
            return
        }
        if (isForeground() || !ownsGrant(ref.scope) || !manager.areNotificationsEnabled()) return
        val saved = record.checkpoint?.albumSaved ?: 0
        val title = when (result) {
            AlbumImportResult.COMPLETE -> R.string.hea_album_import_complete
            AlbumImportResult.PARTIAL -> R.string.hea_album_import_partial
            AlbumImportResult.FAILED -> R.string.hea_album_import_failed
        }
        val local = localizedContext?.invoke() ?: context
        val owner = NotificationIdentity.of(ref.scope,targetName(),accountName()) ?: return
        val notice = NotificationCompat.Builder(local,CHANNEL).setSmallIcon(R.drawable.ic_transfer_control)
            .setContentTitle(local.getString(title)).setContentText("${owner.full} · $saved / $total")
            .setAutoCancel(true).setOnlyAlertOnce(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotice(local,R.string.hea_download))
            .apply { attachOpen(this,ref,ref.id) }.build()
        if (ownsGrant(ref.scope) && !isForeground()) manager.notify(tag(ref),id(ref),notice)
    }

    override suspend fun publish(record: TaskRecord) = publicationLock.withLock {
        if (!ownsGrant(record.ref.scope)) return@withLock
        var allowed = withContext(Dispatchers.IO) { canExecute() }
        val current = if (allowed && currentRecord != null && record.ref.id != BACKUP_SUMMARY)
            withContext(Dispatchers.IO) { currentRecord.invoke(record.ref) }
        else record
        // Only a terminal queue callback may publish. Reading the history never emits notices.
        val savedRecording = if (allowed && record.state == TaskState.SUCCEEDED &&
            current?.state == TaskState.SUCCEEDED && current.isRecordingDownload()) {
            try {
                withContext(Dispatchers.IO) { backgroundRecordingReady(current) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { false }
        } else false
        if (allowed && current?.isRecordingDownload() == true && current.state == TaskState.SUCCEEDED)
            allowed = withContext(Dispatchers.IO) { canExecute() }
        if (allowed && (kind(record) == R.string.hea_backup || displays[sharedId(record.ref)]?.entries?.values?.any { it.kind == R.string.hea_backup } == true)) {
            val display = withContext(Dispatchers.Main.immediate) {
                if (ownsGrant(record.ref.scope)) displays.computeIfAbsent(record.ref.scope) { Display() } else null
            } ?: return@withLock
            refreshCounts(display)
        }
        withContext(Dispatchers.Main.immediate) {
            val id = sharedId(record.ref)
            if (!ownsGrant(id)) return@withContext
            if (!allowed) {
                // A late callback from a stopped account must not touch the selected account.
                discard(id)
                return@withContext
            }
            noticeOwner = id
            displays.keys.filter { it != id }.forEach(::discard)
            val display = displays.computeIfAbsent(id) { Display() }
            val title = when {
                savedRecording -> R.string.hea_recording_done
                record.state == TaskState.SUCCEEDED && current?.state == TaskState.SUCCEEDED &&
                    current.request.payload is TaskPayload.Upload && !foregroundUpload(current) -> R.string.hea_upload_done
                else -> null
            }
            if (!ownsGrant(id) || displays[id] !== display) return@withContext
            if (title != null && display.completion?.taskId != record.ref.id) {
                val completion = Completion(record.ref.id, title)
                display.completion = completion
                display.expiry?.cancel()
                display.expiry = handoffScope.launch {
                    delay(60_000L)
                    publicationLock.withLock {
                        if (displays[id] === display && display.completion === completion) {
                            display.completion = null
                            update(record.ref, display)
                        }
                    }
                }
            }
            val albumItems = (current?.request?.payload as? TaskPayload.Download)?.albumItems
            if (albumItems != null && current != null && record.revision == current.revision) {
                try { libraryResult(current,albumItems) }
                catch (_: SecurityException) { /* Notification access is optional. */ }
            }
            val item = current?.let { Item(kind(it), it.state, it) }
            if (item != null && (item.state == TaskState.RUNNING || (albumItems == null && attention(item.state) != null)))
                display.entries[record.ref.id] = item
            else display.entries.remove(record.ref.id)
            if (batchDepth > 0) batchRefs.add(record.ref)
            else update(record.ref, display)
        }
    }
    /** Fold control bursts after updating every task; never drop all but the last task. */
    suspend fun <T> coalesceBackupUpdates(block: suspend () -> T): T {
        publicationLock.withLock { batchDepth++ }
        try { return block() }
        finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                publicationLock.withLock {
                    batchDepth--
                    if (batchDepth == 0) {
                        batchRefs.toList().distinctBy(::sharedId).forEach { ref -> displays[sharedId(ref)]?.let { update(ref, it) } }
                        batchRefs.clear()
                    }
                }
            }
        }
    }
    /** Bulk database controls do not emit one callback per row. Reconcile only tracked work/problems. */
    suspend fun reconcile(scope: AccountScope) = publicationLock.withLock {
        if (!ownsGrant(scope)) return@withLock
        val ref = TaskRef(scope, TRANSFER_SUMMARY)
        val display = displays[sharedId(ref)] ?: return@withLock
        if (!withContext(Dispatchers.IO) { canExecute() }) {
            withContext(Dispatchers.Main.immediate) { if (ownsGrant(scope)) discard(scope) }
            return@withLock
        }
        val read = currentRecord
        if (read != null) {
            for (key in display.entries.keys.toList().filter { it != BACKUP_SUMMARY }) {
                val current = withContext(Dispatchers.IO) { read(ref.copy(id = key)) }
                if (current != null && (current.state == TaskState.RUNNING || attention(current.state) != null))
                    display.entries[key] = Item(kind(current), current.state, current)
                else display.entries.remove(key)
            }
        }
        withContext(Dispatchers.Main.immediate) { update(ref, display) }
    }
    /** Never create a notice for a scan or for merely reading the queue. */
    internal suspend fun refreshBackupActivity(scope: AccountScope) = publicationLock.withLock {
        withContext(Dispatchers.Main.immediate) {
            if (!ownsGrant(scope)) return@withContext
            val display = displays[scope] ?: return@withContext
            if (display.entries.values.any { it.record.isPhotoBackupTask() })
                update(TaskRef(scope, BACKUP_SUMMARY), display)
        }
    }
    suspend fun refreshLanguage(scope: AccountScope) = publicationLock.withLock {
        val ref = TaskRef(scope, TRANSFER_SUMMARY)
        withContext(Dispatchers.Main.immediate) {
            if (!ownsGrant(scope)) return@withContext
            displays[scope]?.let { it.pending?.cancel(); it.pending = null; update(ref, it) }; Unit
        }
    }
    suspend fun planning(scope: AccountScope, state: TaskState?) {
        val ref = TaskRef(scope, BACKUP_SUMMARY)
        val synthetic = TaskRecord(ref, TaskRequest(scope, TaskPayload.Backup(BackupKind.PHOTO_BACKUP,
            "phone-photos", com.hea.cli.common.content.LocalContentRef("planning"), "",
            com.hea.cli.protocol.common.RemotePath("/"), ""), "planning"), state ?: TaskState.QUEUED, 0)
        publish(synthetic)
    }
    suspend fun endPlanning(scope: AccountScope) {
        publicationLock.withLock {
            withContext(Dispatchers.Main.immediate) {
                if (!ownsGrant(scope)) return@withContext
                val ref = TaskRef(scope, BACKUP_SUMMARY)
                val display = displays[sharedId(ref)] ?: return@withContext
                if (display.entries[BACKUP_SUMMARY]?.state == TaskState.RUNNING) {
                    display.entries.remove(BACKUP_SUMMARY)
                    update(ref, display)
                }
            }
        }
    }
    private fun language() = (localizedContext?.invoke() ?: context).resources.configuration.locales.toLanguageTags()
    private fun view(display: Display): View {
        if (display.loginRequired || display.entries.values.any { it.state == TaskState.WAITING_AUTHENTICATION })
            return View(emptyList(), listOf(R.string.hea_wait_auth), language())
        val detail = display.entries.values.sortedWith(compareBy<Item> { if (it.state == TaskState.RUNNING) 0 else 1 }
            .thenBy { if (it.record.ref.id == BACKUP_SUMMARY) 1 else 0 }.thenBy { it.record.ref.id }).firstOrNull()
        val photos = display.entries.values.filter { it.record.isPhotoBackupTask() }
        val activity = if (photos.isEmpty()) null else backupActivity()
        val planner = display.entries[BACKUP_SUMMARY]?.state
        val planning = activity?.scanning ?: (planner == TaskState.RUNNING)
        val main = if (photos.isEmpty()) null else activity?.status ?: photoBackupStatus(
            photos.filterNot { it.record.ref.id == BACKUP_SUMMARY && it.state == TaskState.RUNNING }
                .map { PhotoQueueItem(it.state, it.record.failureCode) },
            planning, sending = false, online = null, wifiOnly = true, wifiAvailable = null)
        val attention = display.entries.values.filterNot { it.record.isPhotoBackupTask() }
            .mapNotNull { attention(it.state) }.toMutableList()
        if (main != null && main !in setOf(PhotoBackupStatus.TRANSFERRING, PhotoBackupStatus.CHECKING,
                PhotoBackupStatus.PREPARING, PhotoBackupStatus.VERIFYING, PhotoBackupStatus.FINISHED))
            attention.add(main.labelRes)
        return View(
            listOf(R.string.hea_backup, R.string.hea_upload, R.string.hea_download)
                .filter { kind -> display.entries.values.any { it.kind == kind && it.state == TaskState.RUNNING } },
            attention.distinct().sorted(), language(), detail,
            display.entries.values.count { it.state == TaskState.RUNNING && it.record.ref.id != BACKUP_SUMMARY },
            targetName(), detail?.takeIf { it.state == TaskState.RUNNING }?.record?.ref?.let(connectionPath), accountName(), display.counts, planning, display.completion,
            if (display.entries.values.any { it.kind == R.string.hea_backup })
                maxOf(display.counts?.failedItems ?: 0, display.entries.values.count {
                    it.kind == R.string.hea_backup && it.state == TaskState.FAILED && it.record.ref.id != BACKUP_SUMMARY
                }) else 0, main,
        )
    }
    private fun update(ref: TaskRef, display: Display) {
        if (!ownsGrant(ref.scope) || displays[ref.scope] !== display) return
        val next = view(display)
        if (next == display.view) { display.pending?.cancel(); display.pending = null; return }
        val now = android.os.SystemClock.elapsedRealtime()
        val immediate = display.view == null || R.string.hea_wait_auth in display.view!!.attention || next.completion != display.view?.completion || next.attention.any { it !in display.view!!.attention }
        val remaining = STATE_INTERVAL_MS - (now - display.publishedAt)
        if (immediate || remaining <= 0) { display.pending?.cancel(); display.pending = null; deliver(ref, display, next) }
        else if (display.pending == null) {
            // One trailing flush per account, never rescheduled by per-file churn.
            display.pending = handoffScope.launch {
                delay(remaining)
                publicationLock.withLock {
                    display.pending = null
                    if (displays[sharedId(ref)] === display) {
                        if (withContext(Dispatchers.IO) { canExecute() }) {
                            if (display.entries.values.any { it.kind == R.string.hea_backup }) refreshCounts(display)
                            deliver(ref, display, view(display))
                        }
                        else if (ownsGrant(ref.scope) && displays[ref.scope] === display) discard(ref.scope)
                    }
                }
            }
        }
    }
    private fun deliver(ref: TaskRef, display: Display, next: View) {
        if (!ownsGrant(ref.scope) || displays[ref.scope] !== display || next == display.view) return
        display.view = next
        display.publishedAt = android.os.SystemClock.elapsedRealtime()
        val empty = next.kinds.isEmpty() && next.attention.isEmpty() && next.failedBackups == 0 && next.completion == null
        val login = R.string.hea_wait_auth in next.attention
        val known = NotificationIdentity.of(ref.scope, next.target, next.account) != null
        // Android can hold the old notification while the slot is being detached.
        // Invalidate its commands now, even if the display survives until the next handoff.
        display.ticket = if (!empty && known && !login) display.ticket ?: java.util.UUID.randomUUID().toString() else null
        display.notification = when {
            empty || (next.kinds.isEmpty() && !login && !known) -> null
            else -> buildNotice(ref, next, display.ticket).apply {
                extras.putLong(DISPLAY_REVISION, displayRevision.incrementAndGet())
            }
        }
        try {
            val notice = display.notification
            noticeOwner = sharedId(ref)
            renderCurrent()
            val permission = state()
            val facts = listOf(next.kinds, next.attention, next.detail?.state, next.detail?.record?.checkpoint?.phase, next.photoStatus, permission)
            if (facts != display.loggedFacts) {
                display.loggedFacts = facts
                logger.info(if (notice == null) "notification.removed" else if (permission.enabled) "notification.submitted" else "notification.blocked",
                    mapOf("taskId" to (next.detail?.record?.ref?.id ?: ref.id),
                        "state" to (next.detail?.state?.name ?: "NONE"),
                        "photoStatus" to (next.photoStatus?.name ?: "NONE"),
                        "phase" to (next.detail?.record?.checkpoint?.phase?.name ?: "NONE"), "count" to next.activeCount.toString(),
                        "granted" to permission.permissionGranted.toString(), "channelEnabled" to permission.channelEnabled.toString()))
            }
        } catch (error: RuntimeException) {
            logger.warn("notification.publish_failed", mapOf("taskId" to ref.id, "type" to error.javaClass.simpleName))
        }
        // Android may drop a burst. Reuse the same bounded ownership check, not another timer.
        executionEnded(ref)
    }
    private fun discard(id: AccountScope) {
        displays.remove(id)?.let { it.pending?.cancel(); it.expiry?.cancel() }
        handoffs.remove(id)?.cancel()
        if (noticeOwner == id) {
            // Keep the owner until both OS execution windows release the shared slot.
            renderCurrent()
        }
    }
    /** Shared bounded OS handoff checks. No per-file timer restart, database read or task restart. */
    fun executionEnded(ref: TaskRef) {
        val id = sharedId(ref)
        val appContext = context
        val notifications = manager
        val diagnostics = logger
        handoffScope.launch {
            publicationLock.withLock {
                if (!ownsGrant(id) || noticeOwner != id) return@withLock
                val until = android.os.SystemClock.elapsedRealtime() + HANDOFF_WINDOW_MS
                val existing = handoffs[id]
                if (existing != null) { existing.until = until; return@withLock }
                val handoff = Handoff(until)
                handoffs[id] = handoff
                handoff.job = handoffScope.launch {
                    try {
                        do {
                            delay(HANDOFF_INTERVAL_MS)
                            publicationLock.withLock checkDisplay@ {
                                try {
                                    val display = displays[id]
                                    if (!ownsGrant(id) || noticeOwner != id || handoffs[id] !== handoff) return@checkDisplay
                                    val wanted = currentNotice()
                                    val actual = appContext.getSystemService(NotificationManager::class.java).activeNotifications
                                        .firstOrNull { it.id == NOTICE_ID && it.tag == null }?.notification
                                    if (wanted == null) { if (actual != null) notifications.cancel(NOTICE_ID) }
                                    else if ((actual != null && actual.extras.getLong(DISPLAY_REVISION) != wanted.extras.getLong(DISPLAY_REVISION)) ||
                                        (actual == null && (syncWindow?.owner == id || queueWindows.any { it.owner == id } || display?.view?.kinds?.isNotEmpty() == true))) notifications.notify(NOTICE_ID, wanted)
                                    // A user-dismissed attention-only card must stay dismissed.
                                } catch (error: RuntimeException) {
                                    diagnostics.warn("notification.handoff_unavailable", mapOf("type" to error.javaClass.simpleName))
                                }
                            }
                        } while (android.os.SystemClock.elapsedRealtime() < handoff.until)
                    } finally {
                        publicationLock.withLock {
                            if (handoffs[id] !== handoff) return@withLock
                            handoffs.remove(id)
                            val display = displays[id]
                            if (display?.entries?.isEmpty() == true && display.notification == null && display.pending == null) displays.remove(id)
                        }
                    }
                }
            }
        }
    }
    override suspend fun remove(ref: TaskRef) = publicationLock.withLock {
        withContext(Dispatchers.Main.immediate) {
            if (!ownsGrant(ref.scope)) return@withContext
            manager.cancel(tag(ref), id(ref)); manager.cancel(id(ref))
            displays[sharedId(ref)]?.let { display ->
                display.entries.remove(ref.id)
                if (display.completion?.taskId == ref.id) {
                    display.expiry?.cancel()
                    display.completion = null
                }
                update(ref, display)
            }
            Unit
        }
    }
    private data class Completion(val taskId: String, val title: Int)
    private data class Item(val kind: Int, val state: TaskState, val record: TaskRecord)
    private data class View(val kinds: List<Int>, val attention: List<Int>, val language: String, val detail: Item? = null, val activeCount: Int = 0, val target: String = "", val route: com.hea.cli.protocol.common.ConnectionPath? = null, val account: String = "", val backupCounts: BackupProgress? = null, val planning: Boolean = false, val completion: Completion? = null, val failedBackups: Int = 0, val photoStatus: PhotoBackupStatus? = null)
    private class Display {
        @Volatile var ticket: String? = null
        var loginRequired = false
        var completion: Completion? = null
        var expiry: Job? = null
        var counts: BackupProgress? = null
        var countsReadAt: Long? = null
        var loggedFacts: List<Any?>? = null
        val entries = LinkedHashMap<String, Item>()
        var publishedAt = 0L
        var view: View? = null
        var pending: Job? = null
        @Volatile var notification: Notification? = null
    }
    private class Handoff(var until: Long, var job: Job? = null) { fun cancel() { job?.cancel() } }
    companion object {
        /** Refresh the existing label without recreating a deleted channel or changing preferences. */
        internal fun refreshChannelName(localized: Context, logger: Logger) {
            try {
                val system = localized.getSystemService(NotificationManager::class.java) ?: return
                val channel = system.getNotificationChannel(CHANNEL) ?: return
                val name = localized.getString(R.string.hea_transfer_channel)
                if (channel.name.toString() == name) return
                channel.name = name
                system.createNotificationChannel(channel)
            } catch (error: RuntimeException) {
                logger.warn("notification.channel_unavailable", mapOf("type" to error.javaClass.simpleName))
            }
        }

        internal fun clearPreviousProcess(system: NotificationManager) {
            // No account (or even accepted agreements) is required for upgrade cleanup.
            // A temporarily unavailable notification service must not prevent startup.
            try {
                system.cancel(NOTICE_ID)
            } catch (_: RuntimeException) {
                // Still try to retire the older per-task and sync notifications.
            }
            try {
                removeLegacyNotifications(system)
                cleanedLegacy.set(true)
            } catch (_: RuntimeException) {
                cleanedLegacy.set(false) // retry when a notification publisher opens
            }
        }

        internal fun removeLegacyNotifications(system: NotificationManager) {
            // Android also removes any still-posted cards on the deleted sync channel.
            system.deleteNotificationChannel("flashnas_sync")
            system.activeNotifications.filter {
                it.notification.channelId == CHANNEL && (it.id != NOTICE_ID || it.tag != null)
            }.forEach { system.cancel(it.tag, it.id) }
        }

        fun permissionState(context: Context): AndroidNotificationState {
            val permission = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val channel = Build.VERSION.SDK_INT < 26 || context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
            return AndroidNotificationState(permission && NotificationManagerCompat.from(context).areNotificationsEnabled() && channel, permission, channel)
        }

        const val BACKUP_SUMMARY = "photo-backup-summary"
        const val TRANSFER_SUMMARY = "transfer-summary"
        const val SYNC_SUMMARY = "sync-summary"
        const val EXTRA_WINDOW = "noticeWindow"
        fun ownsNotice(ref: TaskRef, ticket: String?): Boolean {
            if (ref.id == SYNC_SUMMARY) {
                val window = syncWindow ?: return false
                return ticket != null && noticeOwner == ref.scope && window.owner == ref.scope &&
                    window.identity.valid() && window.identity.ticket == ticket &&
                    window.notice.contentIntent != null && displays[ref.scope]?.notification == null
            }
            // Unversioned task links and login prompts still use the existing account-selection flow.
            return ticket == null || ownsTransfer(ref.scope, ticket)
        }
        fun canOpenSync(session: AccountSession, ticket: String?): Boolean =
            ownsNotice(TaskRef(session.account.scope, SYNC_SUMMARY), ticket) &&
                syncWindow?.identity?.canOpen(session, ticket) == true
        internal fun ownsTransfer(scope: AccountScope, ticket: String) =
            displays[scope]?.ticket == ticket
        const val OPEN_TASK = "com.hea.cli.mobile.OPEN_TASK"
        const val NOTICE_ID = 8282
        private val cleanedLegacy = java.util.concurrent.atomic.AtomicBoolean()
        private var noticeOwner: AccountScope? = null
        private var syncWindow: SyncWindow? = null
        private var detachCheck: Job? = null
        private val queueWindows = linkedSetOf<QueueWindow>()
        const val CHANNEL = "hea_client_transfers"
        private const val STATE_INTERVAL_MS = 5_000L
        private const val HANDOFF_INTERVAL_MS = 1_000L
        private const val HANDOFF_WINDOW_MS = 3_000L
        private const val DISPLAY_REVISION = "hea.transfer.displayRevision"
        private val displayRevision = java.util.concurrent.atomic.AtomicLong()
        private val displays = java.util.concurrent.ConcurrentHashMap<AccountScope, Display>()
        private val publicationLock = kotlinx.coroutines.sync.Mutex()
        private val handoffScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val handoffs = mutableMapOf<AccountScope, Handoff>()
    }
}

data class AndroidNotificationState(val enabled: Boolean, val permissionGranted: Boolean, val channelEnabled: Boolean)
