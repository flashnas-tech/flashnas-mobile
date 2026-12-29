@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.logging.Logger
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import platform.Foundation.*

class IosDownloadTask(
    val id: String,
    val name: String,
    val path: String,
    val state: String,
    val file: String?,
    val backup: Boolean = false,
    val photoAlbum: String? = null,
    val amount: String? = null,
    val failure: String? = null,
    val fraction: Double = -1.0,
    val kind: String = if (backup) "backup" else "download",
)

class IosDownloadPage(val items: List<IosDownloadTask>, val hasMore: Boolean, val backupActions: List<String>,
                      val historyIds: List<String>, val backupStates: List<String>, val activeCount: Int)

/**
 * Foreground execution window only. State, retries and CAS belong to the common task engine. A
 * session switch joins the old window before opening another store for the same account.
 */
data class IosUploadCompletion(val taskId: String, val directory: String, val albumId: String?)

internal class AppleDownloadTasks
private constructor(
    private val store: AppleTaskStore,
    private val filesystem: com.hea.cli.mobile.app.IosFileSystem,
    private val content: AppleFsStore,
    private val output: String,
    private val canExecute: () -> Boolean,
    private val failed: (String) -> Unit,
    private val problemsCleared: () -> Unit,
    private val recordingPublished: () -> Unit,
    private val albumPublished: (String, String) -> Unit,
    private val logger: Logger?,
    private val contentPublished: suspend () -> Unit,
) {
    private var remote: AppleFsRemote? = null
    var backup: AppleBackupEngine? = null
        private set
    fun attachBackup(configuration:AppleBackupConfiguration,remote:AppleFsRemote,check:()->Unit) {
        check(backup==null)
        this.remote=remote
        backup=AppleBackupEngine(configuration,remote,center,store,check, wake = {wake.trySend(Unit)}, logger = logger, contentPublished = contentPublished)
        backup?.setForeground(foreground)
    }

    companion object {
        fun outputName(payload: TaskPayload.Download): String = payload.photos?.fileName ?: when(val source=payload.request.source) {
            is DownloadSource.File -> payload.fileName ?: source.path.value.substringAfterLast('/')
            is DownloadSource.Directory -> (payload.fileName ?: source.path.value.trimEnd('/').substringAfterLast('/')) + ".zip"
            is DownloadSource.Album -> requireNotNull(payload.request.archive?.fileName)
        }

        suspend fun open(
            scope: AccountScope,
            durable: String,
            filesystem: com.hea.cli.mobile.app.IosFileSystem,
            content: AppleFsStore,
            canExecute: () -> Boolean,
            failed: (String) -> Unit,
            problemsCleared: () -> Unit = {},
            recordingPublished: () -> Unit = {},
            albumPublished: (String, String) -> Unit = { _, _ -> },
            logger: Logger? = null,
            contentPublished: suspend () -> Unit = {},
        ): AppleDownloadTasks {
            val store = AppleTaskStore.open(scope, durable)
            val root =
                "$durable/accounts/${sha256(AppleIO.json(listOf(scope.server.deviceId,scope.userId)).bytesArray())}/downloads"
            var opened: AppleDownloadTasks? = null
            try {
                withContext(Dispatchers.Default) { AppleIO.mkdir(root) }
                val value = AppleDownloadTasks(store, filesystem, content, root, canExecute, failed, problemsCleared,
                    recordingPublished, albumPublished, logger, contentPublished)
                opened = value
                store.releaseInterruptedExecutions().unwrap()
                if (canExecute()) resumeSessionAuthentication(store).unwrap()
                value.reconcileProblems()
                return value
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    opened?.lifetime?.coroutineContext?.job?.cancelAndJoin()
                    store.close()
                }
                throw error
            }
        }
    }

    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val publications = MutableSharedFlow<IosUploadCompletion>(extraBufferCapacity = 16)
    fun publicationChanges(): Flow<IosUploadCompletion> = publications
    private var window: Job? = null
    private var priorWindow: Job? = null
    private val actions = mutableSetOf<Job>()
    private var closed = false
    private var foreground = false
    private val noticeLock = Mutex()
    private var emptyNoticeCleared = false
    private var storageProblem = false

    /** State events only; indexed existence query, never a history scan or progress observer. */
    private suspend fun reconcileProblems(changed: TaskRecord? = null, executionCommitted: Boolean = false) = noticeLock.withLock {
        if (closed || !canExecute()) return@withLock
        // Only the executor's successful state transition can publish. Observers and cold opens never replay it.
        val recordingReady = executionCommitted && changed?.state == TaskState.SUCCEEDED && changed.isRecordingDownload() &&
            try {
                recordingFile(changed) != null && store.get(changed.ref).unwrap()?.revision == changed.revision
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            }
        val result = changed?.albumImportResult()
        if (changed != null && result != null) {
            if (executionCommitted && store.get(changed.ref).unwrap()?.revision == changed.revision && !closed && canExecute()) {
                albumPublished(changed.ref.id, result.name.lowercase())
            }
            return@withLock
        }
        val anyFailed = store.hasFailures()
        if (closed || !canExecute()) return@withLock
        if (!anyFailed && !storageProblem) {
            if (!emptyNoticeCleared) { emptyNoticeCleared = true; problemsCleared() }
            if (recordingReady && !closed && canExecute()) recordingPublished()
        } else {
            emptyNoticeCleared = false
            // Late executor callbacks cannot publish a failure after retry/cancel committed.
            if (changed?.state == TaskState.FAILED) {
                val current = store.get(changed.ref).unwrap()
                if (!closed && canExecute() && current?.state == TaskState.FAILED && current.revision == changed.revision)
                    failed(changed.ref.id)
            }
        }
    }
    private fun storageFailure() {
        if (!closed && canExecute()) { storageProblem = true; emptyNoticeCleared = false; failed("storage") }
    }
    private val notifications =
        object : TaskNotifications {
            override suspend fun publish(record: TaskRecord) {
                reconcileProblems(record)
                val upload = record.request.payload as? TaskPayload.Upload
                if (upload != null && record.state == TaskState.CANCELLED)
                    withContext(NonCancellable + Dispatchers.Default) { AppleIO.remove(uploadFile(upload.source.id)) }
            }

            override suspend fun remove(ref: TaskRef) { reconcileProblems() }
        }
    private val scheduler =
        object : TaskScheduler {
            override suspend fun schedule(
                record: TaskRecord,
                userInitiated: Boolean,
            ): Outcome<Unit> {
                if (foreground && window?.isActive != true) setForeground(true)
                wake.trySend(Unit)
                return Outcome.Success(Unit)
            }

            override suspend fun cancel(ref: TaskRef): Outcome<Unit> = Outcome.Success(Unit)
        }
    private val center =
        DefaultTaskCenter(store, scheduler, notifications, logger = logger, canExecute = { !closed && canExecute() })
    private val host =
        object : TaskQueueHost {
            override suspend fun open(record: TaskRecord): Outcome<TaskRunEnvironment> =
                Outcome.Success(
                    object : TaskRunEnvironment {
                        override val store: ObservableTaskStore
                            get() = this@AppleDownloadTasks.store

                        override val executor =
                            object : TaskExecutor {
                                override suspend fun execute(
                                    record: TaskRecord,
                                    checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit,
                                ) = if(record.request.payload is TaskPayload.Backup) backup?.execute(record,checkpoint) ?: TaskExecutionResult.Failed("backup_unavailable",true) else if (record.request.payload is TaskPayload.Upload) upload(record, checkpoint) else transfer(record, checkpoint)
                            }

                        override var conditionBlockCode: String? = null
                        override suspend fun conditionsMet(record: TaskRecord): Boolean {
                            if (closed || !foreground || !canExecute()) return false
                            conditionBlockCode = backup?.blockReason(record)
                            return conditionBlockCode == null
                        }

                        override val conditionChanges: Flow<Unit> get() = backup?.conditionChanges ?: emptyFlow()

                        override suspend fun changed(record: TaskRecord, progressOnly: Boolean) {
                            if (!progressOnly) {
                                reconcileProblems(record, executionCommitted = true)
                                val upload = record.request.payload as? TaskPayload.Upload
                                if (upload != null && record.state == TaskState.SUCCEEDED && !closed && canExecute())
                                    publications.emit(IosUploadCompletion(record.ref.id, upload.destination.value, upload.albumId))
                                if (upload != null && record.state in setOf(TaskState.SUCCEEDED, TaskState.CANCELLED))
                                    withContext(Dispatchers.Default) { AppleIO.remove(uploadFile(upload.source.id)) }
                            }
                        }

                        override suspend fun close() {}
                    }
                )
        }

    private val invalidations =
        lifetime.launch {
            try {
                store.invalidations().collect { wake.trySend(Unit) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                storageFailure()
            }
        }

    private suspend fun <T> action(block: suspend () -> T): T = coroutineScope {
        check(!closed) { "session_closed" }
        val current = currentCoroutineContext().job
        actions.add(current)
        try {
            block()
        } finally {
            actions.remove(current)
        }
    }

    fun setForeground(active: Boolean) {
        if (closed || (foreground == active && (!active || window?.isActive == true))) return
        foreground = active
        if (!active) {
            priorWindow = window
            window?.cancel()
            window = null
            // Stop the execution window before the backup policy broadcasts a conditions change.
            backup?.setForeground(false)
            return
        }
        backup?.setForeground(true)
        val previous = priorWindow
        window =
            lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) { previous?.join() }
                currentCoroutineContext().ensureActive()
                try {
                    while (isActive && foreground && !closed) {
                        if (!canExecute()) {
                            wake.receive()
                            continue
                        }
                        TaskQueueRunner(store, host, ::nowMillis).drain(logger).unwrap()
                        val next = store.nextReadyAt().unwrap()
                        if (next == null) wake.receive()
                        else
                            withTimeoutOrNull((next - nowMillis()).coerceAtLeast(100)) {
                                wake.receive()
                            }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    storageFailure()
                }
            }
    }

    suspend fun enqueue(path: String, directory: Boolean = false, fileName: String? = null): String = action {
        ServerContract.target(path)
        val source = if(directory) DownloadSource.Directory(RemotePath(path)) else DownloadSource.File(RemotePath(path))
        enqueuePayload(TaskPayload.Download(DownloadRequest(source,if(source is DownloadSource.Directory) ArchiveOptions() else null),null,null,fileName=fileName),uuid())
    }

    suspend fun recordingStates(ids: List<String>, details: Boolean) = action {
        require(ids.size <= 100)
        JsonObject(ids.distinct().associateWith { id ->
            val row = store.recordingDownload(id).record
            when {
                row == null -> JsonNull
                !details -> JsonPrimitive(row.state.name)
                row.state != TaskState.SUCCEEDED -> row.recordingStatus()
                else -> try {
                    val file = recordingFile(row)
                    row.recordingStatus(readable = file != null, missing = file == null)
                } catch (cancel: CancellationException) { throw cancel }
                  catch (_: Exception) { row.recordingStatus() }
            }
        })
    }

    private suspend fun recordingFile(row: TaskRecord): String? = withContext(Dispatchers.Default) {
        require(row.state == TaskState.SUCCEEDED && row.isRecordingDownload())
        require(row.checkpoint?.workContent?.id == row.ref.id)
        val file = resultFile(row.ref.id, outputName(row.request.payload as TaskPayload.Download))
        if (!NSFileManager.defaultManager.fileExistsAtPath(file)) return@withContext null
        check(NSFileManager.defaultManager.isReadableFileAtPath(file)) { "file_not_readable" }
        result(row)
    }

    suspend fun openRecording(id: String, present: (String) -> Boolean) = action {
        val row = store.recordingDownload(id).record
        val ready = row != null && row.state == TaskState.SUCCEEDED
        val file = if (ready) recordingFile(requireNotNull(row)) else null
        currentCoroutineContext().ensureActive()
        check(!closed) { "session_closed" }
        buildJsonObject {
            if (file == null) put("state", if (ready) "MISSING" else "UNAVAILABLE")
            else put("opened", present(file))
        }
    }

    suspend fun downloadRecording(id: String, node: com.hea.cli.fs.FsNode): TaskState = action {
        val attempt = store.recordingDownload(id)
        val row = attempt.record
        val missing = row?.state == TaskState.SUCCEEDED && recordingFile(row) == null
        if (!attempt.mayEnqueue(missing)) return@action requireNotNull(row).state
        val payload = TaskPayload.Download(DownloadRequest(DownloadSource.File(RemotePath(node.path.value)), null), node.id, node.revision)
        center.enqueue(TaskRequest(store.scope, payload, attempt.nextKey, limits = TransferLimits(allowMeteredNetwork = true)), true).unwrap().state
    }

    private fun manifest(key: String, index: Int) = "$output/imports/${albumBlockKey(key,index)}.plist"

    suspend fun importAlbums(albums: List<Pair<String,String>>, page: suspend (String,Int) -> ClientNodes): String = action {
        val batch = uuid()
        var blocks = 0
        var offered = false
        var skipped = false
        try {
            val request = prepareAlbumImport(albums, page, store = { index, json ->
                withContext(Dispatchers.Default) {
                    AppleIO.mkdir("$output/imports")
                    AppleIO.writePlist(manifest(batch,index), mapOf("items" to json))
                    blocks++
                }
            }, empty = { skipped = true }) ?: fail("album_import_empty")
            currentCoroutineContext().ensureActive()
            if (closed || !canExecute()) fail("session_closed")
            if (IosPhotoBrowser.access() !in listOf("full","limited")) fail("photo_album_access_denied")
            // Scheduling can fail after durable insertion. Never discard an offered manifest.
            offered = true
            val id = center.enqueue(TaskRequest(store.scope,request,batch),true).unwrap().ref.id
            if (skipped) "partial:$id" else id
        } finally {
            if (!offered) withContext(NonCancellable + Dispatchers.Default) {
                repeat(blocks) { AppleIO.remove(manifest(batch,it)) }
            }
        }
    }

    suspend fun enqueuePayload(payload: TaskPayload.Download, key: String): String = action {
        center.enqueue(TaskRequest(store.scope,payload,key),true).unwrap().ref.id
    }

    suspend fun enqueueUpload(file: String, name: String, destination: String, albumId: String? = null): String = action {
        ServerContract.target(destination)
        require(name.isNotBlank() && name !in setOf(".", "..") && name.none { it == '/' || it == '\\' || it.code < 32 })
        val key = uuid()
        val source = uploadFile(key)
        var queued = false
        try {
            withContext(Dispatchers.Default) { AppleIO.mkdir(source.substringBeforeLast('/')) }
            AppleIO.copy(file, source)
            currentCoroutineContext().ensureActive()
            if (!canExecute()) fail("session_closed")
            // Enqueue may commit before scheduling throws. Preserve the private source on an unknown result.
            queued = true
            val row = center.enqueue(TaskRequest(store.scope, TaskPayload.Upload(ContentRef(key), RemotePath(destination), name, albumId = albumId, keepBothOnConflict = true), key), true).unwrap()
            queued = true
            row.ref.id
        } finally {
            if (!queued) withContext(NonCancellable + Dispatchers.Default) { AppleIO.remove(source) }
        }
    }

    private fun uploadFile(key: String): String {
        require(key.matches(Regex("[0-9a-fA-F-]{36}")))
        return "${output.substringBeforeLast('/')}/uploads/$key/source"
    }

    private suspend fun upload(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
        val payload = record.request.payload as TaskPayload.Upload
        val wire = remote ?: return TaskExecutionResult.Failed("upload_unavailable", true)
        return try {
            AppleManualUpload(wire::backupUploadQuery, wire::backupUploadChunk, published = {
                filesystem.mutateMetadata(com.hea.cli.fs.FsInvalidation(emptySet(), setOf(com.hea.cli.fs.AccessPath(payload.destination.value)))) { }
                contentPublished()
            }, logger = logger).run(record, uploadFile(payload.source.id), checkpoint)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: ClientException) { transferFailure(error.code) }
    }

    suspend fun control(id: String, action: String) = action {
        val ref = TaskRef(store.scope, id)
        when (action) {
            "cancel" -> center.cancel(ref)
            "pause" -> center.pause(ref)
            "resume" -> center.resume(ref)
            "retry" -> center.retry(ref)
            else -> Outcome.Failure(ProtocolFailure.InvalidInput)
        }.unwrap()
    }

    fun changes(): Flow<Unit> = store.invalidations()

    suspend fun receiptPhase(id: String): String = action {
        val row = store.get(TaskRef(store.scope, id)).unwrap()
        if (row == null || row.request.payload !is TaskPayload.Download) "cancelled"
        else DownloadFeedback.phase(row.state.name)
    }
    private suspend fun supportedRecords(): List<TaskRecord> {
        // Filter the account records before paging: a page of downloads must not hide later backups.
        val records=mutableListOf<TaskRecord>();var sourcePage=1
        do {
            val batch=store.list(PageRequest(sourcePage++,100),emptySet()).unwrap()
            records+=batch.items
            if(batch.items.isEmpty() || records.size >= (batch.totalItems ?: records.size.toLong())) break
        } while(true)
        return records.filter {it.request.payload is TaskPayload.Backup || it.request.payload is TaskPayload.Download || it.request.payload is TaskPayload.Upload}
    }

    suspend fun removeHistory(ids: List<String>, filter: String, kind: String) = action {
        val state = when (filter) {
            "all" -> ""
            "finished" -> "SUCCEEDED"
            "failed" -> "FAILED"
            "cancelled" -> "CANCELLED"
            else -> return@action
        }
        val scope = ids.toSet()
        val eligible = ClientTaskPresentation.filtered(supportedRecords(), kind, filter)
            .filter { it.ref.id in scope && ClientTaskPresentation.isHistory(it.state.name) }
            .map { it.ref.id }
        if (eligible.isNotEmpty()) {
            // Check the terminal state again in the transaction. Never remove files or cancel work.
            store.removeHistory(eligible, state).unwrap()
            reconcileProblems()
        }
    }

    suspend fun page(page: Int, filter: String, kind: String = "all"): IosDownloadPage = action {
        require(page > 0)
        val supported = supportedRecords()
        val backups=supported.filter {it.request.payload is TaskPayload.Backup}
        val filtered=ClientTaskPresentation.filtered(supported,kind,filter)
        val pageRows=filtered.drop((page-1)*30).take(30)
        val items =
            pageRows.mapNotNull { row ->
                val backupPayload=row.request.payload as? TaskPayload.Backup
                if(backupPayload!=null) return@mapNotNull IosDownloadTask(row.ref.id,backupPayload.fileName,backupPayload.destination.value+"/"+backupPayload.fileName,row.state.name,null,true,amount=ClientTaskPresentation.amount(row.state.name,row.progress?.completedBytes,row.progress?.totalBytes),failure=row.failureCode)
                val uploadPayload = row.request.payload as? TaskPayload.Upload
                if (uploadPayload != null) {
                    val path = row.checkpoint?.remotePath
                        ?: uploadPayload.destination.value.trimEnd('/') + "/" + uploadPayload.fileName
                    return@mapNotNull IosDownloadTask(row.ref.id, path.substringAfterLast('/'), path,
                        row.state.name, null, amount=ClientTaskPresentation.amount(row.state.name,row.progress?.completedBytes,row.progress?.totalBytes),
                        failure=row.failureCode, fraction=row.progress?.let { p -> p.totalBytes?.takeIf { it > 0 }?.let { (p.completedBytes.toDouble()/it).coerceIn(0.0,1.0) } } ?: -1.0, kind="upload")
                }
                val payload = row.request.payload as? TaskPayload.Download ?: return@mapNotNull null
                val path =
                    when (val source = payload.request.source) {
                        is DownloadSource.File -> source.path.value
                        is DownloadSource.Directory -> source.path.value
                        is DownloadSource.Album -> outputName(payload)
                    }
                IosDownloadTask(
                    row.ref.id,
                    if (payload.albumItems != null) requireNotNull(payload.photos).albumName else outputName(payload),
                    if (payload.albumItems != null) requireNotNull(payload.photos).albumName else path,
                    row.state.name,
                    if (payload.albumItems == null && row.state == TaskState.SUCCEEDED) result(row) else null,
                    photoAlbum=payload.photos?.albumName,
                    amount=row.albumProgress() ?: ClientTaskPresentation.amount(row.state.name,row.progress?.completedBytes,row.progress?.totalBytes,archive=payload.request.archive != null),
                    failure=row.failureCode,
                    fraction=payload.albumItems?.let { (row.checkpoint?.albumSaved ?: 0).toDouble()/it } ?: row.progress?.let {p->p.totalBytes?.takeIf{it>0}?.let {(p.completedBytes.toDouble()/it).coerceIn(0.0,1.0)}} ?: -1.0,
                )
            }
        // Mine describes the full account, independent of the task page, filter and pagination.
        IosDownloadPage(items, page.toLong() * 30 < filtered.size, ClientTaskPresentation.bulkActions(backups).toList(),
            if (page == 1) filtered.filter { ClientTaskPresentation.isHistory(it.state.name) }.map { it.ref.id }
            else emptyList(),
            backups.asSequence().filter { it.isPhotoBackupTask() }.map { it.state.name }.distinct().toList(),
            supported.count { !ClientTaskPresentation.isHistory(it.state.name) })
    }

    private suspend fun result(record: TaskRecord): String? =
        withContext(Dispatchers.Default) {
            val saved = record.checkpoint ?: return@withContext null
            if (saved.workContent?.id != record.ref.id) return@withContext null
            val payload = record.request.payload as? TaskPayload.Download ?: return@withContext null
            val file = resultFile(record.ref.id, outputName(payload))
            file.takeIf { AppleIO.regular(it) && AppleIO.size(it) == saved.completedBytes }
        }

    private fun resultFile(id: String, path: String): String {
        require(id.matches(Regex("[0-9a-fA-F-]{36}")))
        val name = path.substringAfterLast('/')
        require(
            name.isNotEmpty() &&
                name != "." &&
                name != ".." &&
                '\\' !in name &&
                name.none { it.code < 32 }
        )
        return "$output/$id/$name"
    }

    private suspend fun transfer(
        record: TaskRecord,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit,
    ): TaskExecutionResult {
        if (!canExecute())
            return TaskExecutionResult.Blocked(
                TaskState.WAITING_AUTHENTICATION,
                "authentication_required",
            )
        val payload =
            record.request.payload as? TaskPayload.Download
                ?: return TaskExecutionResult.Failed("unsupported_task", false)
        if (payload.albumItems != null) {
            val batch = record.request.idempotencyKey
            require(record.ref.id.matches(Regex("[0-9a-fA-F-]{36}")))
            val root = "$output/${record.ref.id}/assets"
            return try {
                runAlbumImport(record, read = { index ->
                    withContext(Dispatchers.Default) {
                        AppleIO.readPlist(manifest(batch,index))?.get("items") as? String ?: fail("invalid_download_target")
                    }
                }, checkpoint = checkpoint, release = { index ->
                    withContext(Dispatchers.Default) { runCatching { AppleIO.remove("$root/$index") } }
                }) { child, index, persist ->
                    if (closed || !canExecute()) fail("authentication_required")
                    if (IosPhotoBrowser.access() !in listOf("limited","full")) fail("photo_album_access_denied")
                    val item = child.request.payload as TaskPayload.Download
                    val target = requireNotNull(item.photos)
                    val path = (item.request.source as DownloadSource.File).path.value
                    val file = "$root/$index/original/${target.fileName}"
                    AppleFileDownload { filesystem.openTransfer(path,record.ref.id) }.run(child,file,persist)
                    currentCoroutineContext().ensureActive()
                    if (closed || !canExecute()) fail("authentication_required")
                    ApplePhotoExport.save(file,target,"$root/$index/receipt.plist")
                    TaskExecutionResult.Completed
                }
            } catch (error: com.hea.cli.mobile.app.IosFsException) {
                transferFailure(error.code)
            } catch (error: ClientException) {
                transferFailure(error.code)
            }
        }
        val source = payload.request.source
        val file = resultFile(record.ref.id, outputName(payload))
        val existing = result(record)
        if (existing != null) {
            payload.photos?.let { ApplePhotoExport.save(existing,it,"$file.photos.plist") }
            return TaskExecutionResult.Completed
        }
        val staging = "$file.part-${uuid()}"
        try {
            if(source !is DownloadSource.File) {
                withContext(Dispatchers.Default) { AppleIO.mkdir(file.substringBeforeLast('/')) }
                val size = (remote ?: fail("unauthenticated")).downloadArchive(source, staging, record.ref.id)
                currentCoroutineContext().ensureActive()
                if (!canExecute()) fail("authentication_required")
                withContext(Dispatchers.Default) { AppleIO.move(staging,file) }
                checkpoint(TaskCheckpoint(size,workContent=ContentRef(record.ref.id),phase=TaskPhase.SYNCING),TransferProgress(size,size))
                return TaskExecutionResult.Completed
            }
            source as DownloadSource.File
            AppleFileDownload { filesystem.openTransfer(source.path.value, record.ref.id) }.run(record, file, checkpoint)
            payload.photos?.let { ApplePhotoExport.save(file,it,"$file.photos.plist") }
            return TaskExecutionResult.Completed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: com.hea.cli.mobile.app.IosFsException) {
            return transferFailure(error.code)
        } catch (error: ClientException) {
            return transferFailure(error.code)
        } finally {
            withContext(NonCancellable + Dispatchers.Default) {
                if (NSFileManager.defaultManager.fileExistsAtPath(staging)) AppleIO.remove(staging)
                // Published targets are immutable task results, even if the terminal DB write failed.
            }
        }
    }

    private fun transferFailure(code: String): TaskExecutionResult =
        when (code) {
            "unauthenticated",
            "authentication_required",
            "password_change_required" ->
                TaskExecutionResult.Blocked(
                    TaskState.WAITING_AUTHENTICATION,
                    "authentication_required",
                )
            "permission_denied" -> TaskExecutionResult.Failed("permission_denied", false)
            else ->
                TaskExecutionResult.Failed(
                    code,
                    code in setOf("network_failed", "timeout", "unavailable"),
                )
        }

    suspend fun close(authentication: Boolean = false) {
        if (closed) return
        closed = true
        foreground = false
        val pending = actions.toList()
        pending.forEach { it.cancel() }
        backup?.close()
        pending.joinAll()
        window?.cancel()
        priorWindow?.cancel()
        window?.join()
        priorWindow?.join()
        lifetime.coroutineContext.job.cancelAndJoin()
        wake.close()
        try {
            if (authentication) waitForSessionAuthentication(store).unwrap()
            else pauseSessionTasks(store, notifications).unwrap()
        } finally {
            store.close()
        }
    }
}

private fun <T> Outcome<T>.unwrap(): T =
    when (this) {
        is Outcome.Success -> value
        is Outcome.Failure ->
            fail(
                when (reason) {
                    ProtocolFailure.Unauthenticated -> "authentication_required"
                    ProtocolFailure.Conflict -> "task_conflict"
                    ProtocolFailure.InvalidInput -> "invalid_task"
                    else -> "storage_write_failed"
                }
            )
    }
