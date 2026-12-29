package com.hea.cli.mobile.task

import com.hea.cli.mobile.client.ServerContract
import com.hea.cli.mobile.client.searchBackupSiblings
import com.hea.cli.mobile.backup.BackupSourceReader
import com.hea.cli.mobile.media.MediaTime
import com.hea.cli.mobile.media.AndroidUploadMetadata
import com.hea.cli.mobile.media.MotionPhotoCodec
import com.hea.cli.mobile.media.putMotionPhoto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.routing.*
import com.hea.cli.mobile.backup.AndroidBackupCatalog
import com.hea.cli.mobile.backup.BackupMapping
import com.hea.cli.mobile.backup.ledgerId
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.interaction.AndroidDownloadDestinations
import com.hea.cli.mobile.network.*
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.DownloadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

// Network admission remains fine-grained; only durable download writes are batched.
private const val TRANSFER_READ_BYTES = 64 * 1024
private const val DOWNLOAD_DURABLE_BATCH_BYTES = 1024 * 1024

/** New server HTTP task runner. Durable checkpoints contain confirmed offsets and upload IDs. */
class AndroidCoreTaskExecutor(
    private val wire: AndroidAccountWire,
    private val token: String,
    private val router: EndpointRouter,
    private val networks: NetworkMonitor,
    private val taskNetwork: AndroidTaskNetwork,
    private val content: AndroidContentAccess,
    private val downloads: AndroidDownloadDestinations,
    private val traffic: TrafficController,
    private val backupCatalog: AndroidBackupCatalog,
    private val downloadFolder: String,
    private val logger: Logger,
    private val metadataReader: AndroidUploadMetadata,
    private val motionPhotos: MotionPhotoCodec,
    private val motionSources: com.hea.cli.mobile.media.AndroidMotionPhotoSources,
    private val verifyBackupRoot: suspend (RemotePath, com.hea.cli.mobile.backup.BackupProfile?) -> Outcome<Unit>,
    private val verifiedRoots: suspend () -> Map<String, Set<String>>,
    private val siblingReader: () -> BackupSourceReader,
) : TaskExecutor {
    private val backupApi = wire.accountApi()
    private val backupAlbums = com.hea.cli.mobile.client.BackupAlbumRecovery(backupApi, verifiedRoots)

    override suspend fun execute(record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult = try {
        wire.requireAuthorization()
        when (val payload = record.request.payload) {
            is TaskPayload.Upload -> upload(record, payload.source, payload.destination.value, payload.fileName,
                false, checkpoint)
            is TaskPayload.Backup -> if (record.isPhotoBackupTask()) {
                withContext(PhotoBackupRoutePolicy { taskNetwork.requirement(record) == NetworkRequirement.WIFI_ONLY }) {
                    upload(record, payload.source, payload.destination.value, payload.fileName, true, checkpoint)
                }
            } else upload(record, payload.source, payload.destination.value, payload.fileName, true, checkpoint)
            is TaskPayload.Download -> if (payload.albumItems == null) download(record, checkpoint)
                else importAlbums(record, checkpoint)
            is TaskPayload.AlbumMetadataBackup -> TaskExecutionResult.Failed("album_metadata_sync_unavailable", false)
            is TaskPayload.RemoteDownload -> TaskExecutionResult.Failed("remote_download_monitor_unavailable", false)
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: AuthRequiredException) { if (!error.rejectedByGate) wire.rejectAuthorization(); TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, "authentication_required") }
    catch (error: PhotoBackupNetworkWait) { TaskExecutionResult.Blocked(TaskState.WAITING_NETWORK, "wifi_required") }
    catch (error: UploadRefused) { TaskExecutionResult.Failed(error.code, false) }
    catch (error: HttpStatusException) {
        logger.warn("task.core_http_rejected", mapOf("taskId" to record.ref.id, "status" to error.statusCode.toString()))
        TaskExecutionResult.Failed("core_http_${error.statusCode}", error.statusCode >= 500 || error.statusCode == 429)
    }
    catch (error: RemoteRpcException) {
        logger.warn("task.core_rpc_rejected", mapOf("taskId" to record.ref.id, "code" to error.code))
        if (error.code == "1001" || error.code == "1012") {
            wire.rejectAuthorization(error.code == "1012")
            TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, if (error.code == "1012") "password_change_required" else "authentication_required")
        } else TaskExecutionResult.Failed("core_rpc_${error.code}", false)
    }
    catch (error: com.hea.cli.mobile.storage.OriginalMediaPermissionRequired) { TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "original_media_permission_required") }
    catch (error: SecurityException) { TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "permission_denied") }
    catch (error: com.hea.cli.mobile.client.ClientException) {
        TaskExecutionResult.Failed(error.code, true)
    }
    catch (error: IOException) {
        logger.warn("task.core_transport_failed", mapOf("taskId" to record.ref.id, "type" to error.javaClass.simpleName))
        if (networks.current().hasNoNetwork()) TaskExecutionResult.Blocked(TaskState.WAITING_NETWORK, "network_unavailable")
        else TaskExecutionResult.Failed("core_transport_failed", true)
    } catch (error: Exception) {
        logger.error("task.core_execution_failed", mapOf("taskId" to record.ref.id, "type" to error.javaClass.simpleName))
        TaskExecutionResult.Failed("core_execution_failed", false)
    }

    private suspend fun route(record: TaskRecord): Pair<RouteRequest, VerifiedRoute> {
        val request = RouteRequest(record.ref.scope.server, ReplaySafety.READ_ONLY)
        val selected = router.select(request, networks.current())
        val route = (selected as? Outcome.Success)?.value.let { it as? RouteDecision.Use }?.route
            ?: throw IOException("no_verified_endpoint")
        return request to route
    }

    private suspend fun upload(
        record: TaskRecord, original: ContentRef, destination: String, fileName: String,
        backup: Boolean,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit,
    ): TaskExecutionResult {
        lateinit var source: BinarySource
        var fullDigest: String? = null
        suspend fun hashSource(source: BinarySource): String {
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            val reader = source.open(0)
            var bytesRead = 0L
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val bytes = reader.read(65536) ?: break
                    if (bytes.isEmpty()) break
                    hash.update(bytes)
                    bytesRead += bytes.size
                }
            } finally { withContext(kotlinx.coroutines.NonCancellable) { reader.close() } }
            if (bytesRead != source.sizeBytes) throw IOException("source_truncated")
            return hash.digest().joinToString("") { "%02x".format(it) }
        }
        suspend fun contentDigest() = fullDigest ?: hashSource(source).also { fullDigest = it }
        suspend fun searchAlbum(album: JSONObject, matches: suspend (Long, suspend () -> String) -> Boolean) {
            val id = album.getString("volume") + ":" + album.getString("bucketId")
            siblingReader().searchBackupSiblings(id, original) { item ->
                val motion = item.motionPhoto
                if (motion == null && item.sizeBytes != null) {
                    matches(item.sizeBytes) { hashSource(content.source(item.source)) }
                } else {
                    val merged = motion?.let {
                        when (val result = motionPhotos.prepareUpload(it.source, item.fileName)) {
                            is Outcome.Success -> result.value.merged
                            is Outcome.Failure -> throw IOException("motion_prepare_failed")
                        }
                    }
                    try {
                        val candidate = content.source(merged ?: item.source)
                        matches(candidate.sizeBytes) { hashSource(candidate) }
                    } finally { merged?.let { content.privateFile(it)?.delete() } }
                }
            }
        }
        var opened: RouteHttpClient? = null
        suspend fun client(): RouteHttpClient = opened ?: taskNetwork.open(record, route(record).second).also { opened = it }
        try {
            suspend fun response(builder: Request.Builder): JSONObject {
                val trace=com.hea.cli.mobile.client.RequestDiagnostics(logger,java.util.UUID.randomUUID().toString(),"transfer.upload","nas",mapOf("taskId" to record.ref.id))
                trace.started()
                try {
                wire.requireAuthorization()
                val lease = client()
                // Do not start another chunk on an unrestricted socket after the switch tightened.
                if (record.isPhotoBackupTask() && taskNetwork.requirement(record) == NetworkRequirement.WIFI_ONLY &&
                    (!lease.wifiOnly || lease.route.endpoint.entry.transport == EndpointTransport.TAILCAT &&
                        networks.current().transport != com.hea.cli.common.routing.NetworkTransport.WIFI))
                    throw PhotoBackupNetworkWait()
                val call = lease.native.newCall(builder.header("Authorization", "Bearer $token").build())
                val reply=kotlinx.coroutines.suspendCancellableCoroutine<JSONObject> { continuation ->
                    continuation.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : okhttp3.Callback {
                        override fun onFailure(call: okhttp3.Call, e: IOException) {
                            if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                        }
                        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                            val result = runCatching { response.use {
                                trace.received(it.code)
                                it.checkUploadPermission()
                                if (!it.isSuccessful || com.hea.cli.common.routing.isHtmlResponse(it.header("Content-Type")))
                                    throw HttpStatusException(it.code, it.header("Retry-After"), com.hea.cli.common.routing.isHtmlResponse(it.header("Content-Type")))
                                val body = it.body ?: throw IOException("empty_upload_response")
                                if (body.contentLength() > 1048576) throw IOException("upload_response_too_large")
                                val source = body.source()
                                source.request(1048577)
                                if (source.buffer.size > 1048576) throw IOException("upload_response_too_large")
                                JSONObject(source.readUtf8())
                            } }
                            if (continuation.isActive) continuation.resumeWith(result)
                        }
                    })
                }
                trace.completed(mapOf("resultReason" to reply.optString("state").takeIf {it in setOf("receiving","completed","preparationFailed","finalizing","unavailable")} .orEmpty()))
                return reply
                } catch(error:Exception) {trace.failed(error,when(error) {is HttpStatusException -> "http_${error.statusCode}";is AuthRequiredException -> "unauthenticated";else -> null});throw error}
            }

            fun decode(state: JSONObject): UploadSessionStatus = when (val kind = state.getString("state")) {
                "completed", "preparationFailed" -> {
                    val result = state.getJSONObject("result")
                    val file = result.getJSONObject("file")
                    val album = result.optJSONObject("album")
                    UploadSessionStatus.Published(UploadPublication(result.getString("uploadId"),
                        file.optString("itemId").takeIf { it.isNotBlank() && it != "null" },
                        serverPath(file.getJSONObject("location")), file.getLong("size"),
                        album?.getString("albumId"), album?.getString("state"), kind == "completed"))
                }
                "receiving" -> state.getJSONObject("progress").let {
                    UploadSessionStatus.Receiving(it.getString("uploadId"), it.getLong("offsetBytes"),
                        it.getLong("totalBytes"), it.optLong("prefixBytes"), it.optString("prefixSha256").takeIf(String::isNotBlank))
                }
                "finalizing", "unavailable" -> UploadSessionStatus.Deferred("upload_$kind")
                else -> UploadSessionStatus.Rejected("upload_$kind")
            }
            return UploadSessionRunner(logger).run(record, object : UploadSessionIo {
                override suspend fun query(uploadId: String) = decode(response(Request.Builder()
                    .url(client().resolve(ServerContract.UPLOADS + "?uploadId=" + encode(uploadId))).get()))
                override suspend fun prepare(checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): UploadPreparation {
                    val payload = record.request.payload
                    if (payload is TaskPayload.Backup && payload.kind == BackupKind.PHOTO_BACKUP) {
                        val refs = payload.motionPhoto?.source?.let { listOfNotNull(it.image.content, it.video?.content) } ?: listOf(payload.source)
                        when (val removed = motionSources.confirmedRemoved(refs)) {
                            is Outcome.Success -> if (removed.value) return UploadPreparation.Failed(TaskExecutionResult.SourceRemoved)
                            is Outcome.Failure -> if (removed.reason == ProtocolFailure.PermissionDenied)
                                return UploadPreparation.Failed(TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "permission_denied"))
                        }
                        val root = payload.backupRoot ?: return UploadPreparation.Failed(TaskExecutionResult.Failed("backup_root_missing", false))
                        when (val verified = verifyBackupRoot(root, payload.profile)) {
                            is Outcome.Failure -> return UploadPreparation.Failed(backupRootFailure(verified.reason, networks.current()))
                            is Outcome.Success -> Unit
                        }
                    }
                    if (payload is TaskPayload.Backup && payload.kind == BackupKind.PHOTO_BACKUP && payload.motionPhoto == null) {
                        when(val current=motionSources.matchesRevision(payload.source,payload.sourceRevision)) {
                            is Outcome.Failure -> return UploadPreparation.Failed(TaskExecutionResult.Failed("backup_source_unavailable",true))
                            is Outcome.Success -> if(!current.value) return UploadPreparation.Failed(TaskExecutionResult.Failed("upload_source_changed",false))
                        }
                    }
                    content.requireOriginalAccess(original)
                    val mediaTime = when (payload) {
                        is TaskPayload.Backup -> if (payload.kind == BackupKind.PHOTO_BACKUP) {
                            payload.sourceTime?.let { MediaTime.fromSource(it) }
                        } else null
                        is TaskPayload.Upload -> payload.sourceTime?.takeIf {
                            payload.albumId != null || payload.motionPhoto != null ||
                                it.origin != com.hea.cli.protocol.filecenter.FileTimeOrigin.FILE_MODIFIED
                        }?.let { MediaTime.fromSource(it) }
                        else -> null
                    }
                    val sourceFileTimes = when (payload) {
                        is TaskPayload.Upload -> payload.sourceFileTimes
                        is TaskPayload.Backup -> payload.sourceFileTimes
                        else -> com.hea.cli.mobile.media.SourceFileTimes()
                    }
                    var phaseCheckpoint = record.checkpoint ?: TaskCheckpoint(0)
                    suspend fun phase(value: TaskPhase) {
                        checkpoint(phaseCheckpoint.copy(phase = value),
                            (record.progress ?: TransferProgress(record.checkpoint?.completedBytes ?: 0, null)).copy(bytesPerSecond = null))
                    }
                    phase(TaskPhase.READING)
                    val motion = when (payload) {
                        is TaskPayload.Upload -> payload.motionPhoto
                        is TaskPayload.Backup -> payload.motionPhoto
                        else -> null
                    }
                    var motionMetadata = motion?.metadata
                    val prepared = if (motion != null && record.checkpoint?.workContent == null && motion.mergedArtifact == null) {
                        suspend fun validateSource(): TaskExecutionResult? = when (val valid = motionSources.validate(motion.source)) {
                            is Outcome.Success -> null
                            is Outcome.Failure -> when (valid.reason) {
                                ProtocolFailure.PermissionDenied -> TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "permission_denied")
                                ProtocolFailure.NotFound -> TaskExecutionResult.Failed("motion_source_missing", false)
                                ProtocolFailure.Conflict -> TaskExecutionResult.Failed("motion_source_changed", false)
                                else -> TaskExecutionResult.Failed("motion_source_unavailable", true)
                            }
                        }
                        validateSource()?.let { return UploadPreparation.Failed(it) }
                        val artifact = when (val result = motionPhotos.prepareUpload(motion.source, fileName)) {
                            is Outcome.Success -> result.value
                            is Outcome.Failure -> return UploadPreparation.Failed(if (result.reason == ProtocolFailure.PermissionDenied)
                                TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "permission_denied")
                                else TaskExecutionResult.Failed("motion_prepare_failed", false))
                        }
                        validateSource()?.let { content.privateFile(artifact.merged)?.delete(); return UploadPreparation.Failed(it) }
                        artifact.also { motionMetadata = it.metadata }
                    } else null
                    val sourceRef = record.checkpoint?.workContent ?: motion?.mergedArtifact ?: prepared?.merged
                        ?: try { content.source(original); original } catch (_: IOException) { content.stage(original) }
                    if (motion != null && record.checkpoint?.sourceMetadata == null && motionMetadata?.videoOffsetBytes == null) {
                        motionMetadata = when (val result = motionPhotos.inspect(sourceRef)) {
                            is Outcome.Success -> result.value ?: return UploadPreparation.Failed(TaskExecutionResult.Failed("motion_metadata_missing", false))
                            is Outcome.Failure -> return UploadPreparation.Failed(TaskExecutionResult.Failed("motion_metadata_failed", false))
                        }
                    }
                    phaseCheckpoint = phaseCheckpoint.copy(workContent = sourceRef.takeIf { it != original })
                    phase(TaskPhase.READING)
                    source = content.source(sourceRef)
                    val total = source.sizeBytes
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    val prefixReader = source.open(0)
                    try {
                        var remaining = minOf(total, 65536L)
                        while (remaining > 0) {
                            val bytes = prefixReader.read(remaining.toInt()) ?: throw IOException("source_truncated")
                            if (bytes.isEmpty()) throw IOException("source_truncated")
                            digest.update(bytes); remaining -= bytes.size
                        }
                    } finally { withContext(kotlinx.coroutines.NonCancellable) { prefixReader.close() } }
                    val fingerprint = digest.digest().joinToString("") { "%02x".format(it) } + ":$total"
                    if (record.checkpoint?.sourceRevision?.let { it != fingerprint } == true)
                        return UploadPreparation.Failed(TaskExecutionResult.Failed("upload_source_changed", false))
                    val metadataObservedAt = record.checkpoint?.metadataObservedAt ?: System.currentTimeMillis()
                    val provided = (payload as? TaskPayload.Upload)?.sourceMetadata
                    phase(TaskPhase.EXTRACTING)
                    val extracted = if (record.checkpoint?.sourceMetadata == null && provided == null) metadataReader.read(
                        original, fileName, metadataObservedAt, knownMotion = motionMetadata,
                        includeBackupAlbum = payload is TaskPayload.Backup && payload.kind == BackupKind.PHOTO_BACKUP
                    ) else null
                    val snapshot = record.checkpoint?.sourceMetadata ?: provided ?: Json.parseToJsonElement(requireNotNull(extracted).metadata.toString()).jsonObject
                    var albumId = record.checkpoint?.albumId ?: (payload as? TaskPayload.Upload)?.albumId
                    var recovered: UploadPublication? = null
                    if (payload is TaskPayload.Backup && payload.kind == BackupKind.PHOTO_BACKUP &&
                        record.checkpoint?.transferId == null) {
                        val album = extracted?.album ?: metadataReader.album(original)
                            ?: return UploadPreparation.Failed(TaskExecutionResult.Failed("source_album_unavailable", false))
                        phase(TaskPhase.SYNCING)
                        val target = backupAlbums.resolve(Json.parseToJsonElement(album.toString()).jsonObject,
                            destination, payload.profile, fileName, total, payload.recoverExisting,
                            { matches -> searchAlbum(album, matches) }, ::contentDigest)
                        albumId = target.albumId
                        recovered = target.existing
                    }
                    val completeMetadata = JSONObject(snapshot.toString())
                    // Original source fields are kept separately; older task snapshots may supply the fallback.
                    sourceFileTimes.createdAt?.let { if (!completeMetadata.has("createdAt")) completeMetadata.put("createdAt", it) }
                    sourceFileTimes.modifiedAt?.let { if (!completeMetadata.has("modifiedAt")) completeMetadata.put("modifiedAt", it) }
                    if (mediaTime != null) {
                        val facts = completeMetadata.optJSONObject("fileMetadata") ?: JSONObject().put("observedAt", metadataObservedAt).also { completeMetadata.put("fileMetadata", it) }
                        val media = facts.optJSONObject("media") ?: JSONObject().also { facts.put("media", it) }
                        if (!media.has("capturedAt")) media.put("capturedAt", mediaTime.capturedAt)
                    }
                    if (record.checkpoint?.sourceMetadata == null) motionMetadata?.let { known ->
                        if (known.mergedSizeBytes != null && known.mergedSizeBytes != total)
                            return UploadPreparation.Failed(TaskExecutionResult.Failed("motion_size_mismatch", false))
                        val facts = completeMetadata.optJSONObject("fileMetadata")
                            ?: JSONObject().put("observedAt", metadataObservedAt).also { completeMetadata.put("fileMetadata", it) }
                        facts.putMotionPhoto(known)
                    }
                    val captureTimeEvidence = when {
                        record.checkpoint?.sourceMetadata != null -> record.checkpoint.captureTimeEvidence
                        provided != null -> (payload as TaskPayload.Upload).captureTimeEvidence
                        else -> extracted?.captureTimeEvidence.orEmpty()
                    }
                    val frozen = Json.parseToJsonElement(completeMetadata.toString()).jsonObject
                    return UploadPreparation.Ready(phaseCheckpoint.copy(sourceRevision = fingerprint,
                        metadataObservedAt = metadataObservedAt, sourceMetadata = frozen, albumId = albumId,
                        captureTimeEvidence = captureTimeEvidence, phase = TaskPhase.TRANSFERRING), total, recovered)
                }
                override suspend fun recover(checkpoint: TaskCheckpoint, total: Long): UploadSessionStatus? {
                    val album = checkpoint.albumId ?: throw IOException("backup_album_missing")
                    return backupApi.recoverBackup(destination.trimEnd('/') + "/" + fileName, total,
                        contentDigest(), album)?.let { decode(JSONObject(it.toString())) }
                }
                override suspend fun verifyPrefix(status: UploadSessionStatus.Receiving): Boolean {
                    if (status.prefixBytes == 0L) return true
                    val hash = java.security.MessageDigest.getInstance("SHA-256")
                    val reader = source.open(0)
                    try {
                        var remaining = status.prefixBytes
                        while (remaining > 0) {
                            currentCoroutineContext().ensureActive()
                            val bytes = reader.read(remaining.toInt()) ?: throw IOException("source_truncated")
                            if (bytes.isEmpty()) throw IOException("source_truncated")
                            hash.update(bytes); remaining -= bytes.size
                        }
                    } finally { withContext(kotlinx.coroutines.NonCancellable) { reader.close() } }
                    return hash.digest().joinToString("") { "%02x".format(it) } == status.prefixSha256
                }
                override suspend fun send(checkpoint: TaskCheckpoint, total: Long, count: Long,
                    idempotencyKey: String, progress: suspend (TransferProgress) -> Unit): UploadSessionStatus {
                    val uploadId = checkpoint.transferId
                    val offset = checkpoint.completedBytes
                    val frozen = checkpoint.sourceMetadata
                    val albumId = checkpoint.albumId
                    val metadata = if (uploadId == null) JSONObject()
                        .put("target", JSONObject().put("kind", "path").put("target", targetJson(destination.trimEnd('/') + "/" + fileName)))
                        .put("totalBytes", total).put("chunkBytes", count)
                        .put("metadata", JSONObject(frozen.toString()))
                    else JSONObject().put("uploadId", uploadId).put("offsetBytes", offset).put("chunkBytes", count)
                    if (uploadId == null) {
                        (record.request.payload as? TaskPayload.Upload)?.keepBothOnConflict?.let { keep ->
                            metadata.put("conflict", if (keep) "autoRename" else "fail")
                        }
                        albumId?.let { metadata.put("album", JSONObject().put("albumId", it)) }
                    }
                    val header = metadata.toString().toByteArray(Charsets.UTF_8)
                    val start = offset
                    val chunkStarted = android.os.SystemClock.elapsedRealtime()
                    var lastProgressAt = chunkStarted
                    val job = requireNotNull(currentCoroutineContext()[Job])
                    val body = object : RequestBody() {
                        override fun contentType() = "application/octet-stream".toMediaTypeOrNull()
                        override fun contentLength() = 4L + header.size + count
                        override fun isOneShot() = true
                        override fun writeTo(sink: BufferedSink) {
                            writeUploadBody(job) {
                            sink.writeInt(header.size); sink.write(header)
                            val reader = if (count > 0) source.open(start) else null
                            var endWrite: (() -> Unit)? = null
                            try {
                                var sent = 0L
                                while (sent < count) {
                                    ensureActive()
                                    val grant = traffic.acquire(record.ref, minOf(65536L, count - sent), record.request.limits)
                                    val length = minOf(65536L, count - sent, grant.bytes).toInt()
                                    if (length <= 0) throw IOException("traffic_grant_empty")
                                    val bytes = requireNotNull(reader).read(length) ?: throw IOException("upload_source_truncated")
                                    if (bytes.isEmpty() || bytes.size > length) throw IOException("upload_source_invalid")
                                    sink.write(bytes); sent += bytes.size
                                    if (endWrite == null && record.isPhotoBackupTask())
                                        endWrite = taskNetwork.beginPhotoWrite(record.ref)
                                    val now = android.os.SystemClock.elapsedRealtime()
                                    if (now - lastProgressAt >= 1000) {
                                        val uploadSpeed = sent * 1000 / (now - chunkStarted).coerceAtLeast(1)
                                        // Display sent bytes, but persist only the server-confirmed offset.
                                        // Resume/idempotency and media metadata remain unchanged.
                                        progress(TransferProgress(start + sent, total, uploadSpeed))
                                        lastProgressAt = now
                                    }
                                }
                            } finally {
                                endWrite?.invoke()
                                withContext(kotlinx.coroutines.NonCancellable) { reader?.close() }
                            }
                            }
                        }
                    }
                    val builder = Request.Builder().url(client().resolve(ServerContract.UPLOADS)).post(body)
                    if (uploadId == null) builder.header("Idempotency-Key", idempotencyKey)
                    logger.debug("task.upload_started", mapOf("taskId" to record.ref.id, "payloadBytes" to count.toString()))
                    return decode(response(builder))
                }
                override suspend fun recordPublication(receipt: UploadPublication) {
                    if (!backup) return
                    val payload = record.request.payload as TaskPayload.Backup
                    val saved = backupCatalog.save(BackupMapping(record.ref.scope, payload.ledgerId(), payload.source,
                        payload.sourceRevision, requireNotNull(receipt.itemId), RemotePath(receipt.path), System.currentTimeMillis(), publishedSizeBytes = receipt.sizeBytes))
                    if (saved is Outcome.Failure) throw IOException("backup_mapping_save_failed")
                }
            }, checkpoint)
        } finally { opened?.close() }
    }

    private suspend fun importAlbums(
        record: TaskRecord, checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit,
    ): TaskExecutionResult {
        var published: String? = null
        return com.hea.cli.mobile.client.runAlbumImport(record,
            read = { downloads.readLibraryBlock(record.request.idempotencyKey, it) },
            checkpoint = checkpoint,
            release = {
                published?.let { id -> try { downloads.releasePublished(id) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { /* A private locator is not the published asset. */ }
                }
                published = null
            }) { child, _, persist ->
            wire.requireAuthorization()
            val target = requireNotNull((child.request.payload as TaskPayload.Download).photos)
            var id = child.checkpoint?.transferId
            val result = download(child) { cp, progress ->
                persist(cp,progress)
                id = cp.transferId
            }
            if (result != TaskExecutionResult.Completed) return@runAlbumImport result
            val destination = id ?: return@runAlbumImport TaskExecutionResult.Failed("photo_receipt_unconfirmed",false)
            if (!downloads.confirmAlbum(destination,target.albumName))
                return@runAlbumImport TaskExecutionResult.Failed("photo_group_failed",false)
            published = destination
            TaskExecutionResult.Completed
        }
    }

    private suspend fun download(record: TaskRecord,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
        val trace = com.hea.cli.common.logging.BusinessDiagnostics(logger, "transfer.download_local", mapOf("taskId" to record.ref.id))
        try {
            return downloadToLocal(record, trace, checkpoint).also { result ->
                when (result) {
                    TaskExecutionResult.Completed -> trace.completed()
                    TaskExecutionResult.SourceRemoved -> trace.event("source_removed", mapOf("code" to BACKUP_SOURCE_REMOVED))
                    is TaskExecutionResult.Failed -> trace.failed(result.code)
                    is TaskExecutionResult.Blocked -> trace.event("blocked", mapOf("state" to result.state.name))
                }
            }
        } catch (error: Exception) { trace.exception(error); throw error }
    }
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend fun downloadToLocal(record: TaskRecord, business: com.hea.cli.common.logging.BusinessDiagnostics,
        checkpoint: suspend (TaskCheckpoint, TransferProgress) -> Unit): TaskExecutionResult {
        business.stage("recover")
        val payload = record.request.payload as TaskPayload.Download
        val source = payload.request.source
        val archive = payload.request.archive
        val name = payload.photos?.fileName ?: when (source) {
            is DownloadSource.Album -> requireNotNull(archive?.fileName)
            is DownloadSource.Directory -> archive?.fileName ?: source.path.value.trimEnd('/').substringAfterLast('/') + ".zip"
            is DownloadSource.File -> source.path.value.substringAfterLast('/')
        }
        val oldId = record.checkpoint?.transferId
        val previous = if (oldId != null) when (val resumed = downloads.resume(oldId)) {
            is Outcome.Success -> resumed.value
            is Outcome.Failure -> if (payload.photos == null) throw IOException("download_destination_missing")
                else return TaskExecutionResult.Failed(if (resumed.reason == ProtocolFailure.PermissionDenied) "photo_album_access_denied" else "photo_receipt_unconfirmed", false)
        } else null
        if (previous != null) when (downloadRecoveryAction(archive != null, previous.committed, previous.completedBytes, record.checkpoint).also {
            business.event("recovery_decision", mapOf("decision" to it.name, "completedBytes" to previous.completedBytes.toString()))
        }) {
            DownloadRecoveryAction.COMPLETE -> return TaskExecutionResult.Completed
            DownloadRecoveryAction.COMMIT -> {
                business.stage("local_commit")
                if (downloads.commit(previous.id, previous.completedBytes) is Outcome.Failure)
                    throw IOException("download_commit_failed")
                return TaskExecutionResult.Completed
            }
            DownloadRecoveryAction.RESTART -> {
                // Clear the task's old reference before removing the private partial ZIP.
                checkpoint(TaskCheckpoint(0), TransferProgress(0, null))
                if (downloads.cancel(previous.id) is Outcome.Failure) throw IOException("zip_restart_cleanup_failed")
            }
            DownloadRecoveryAction.RESUME -> Unit
        }
        business.stage("destination")
        val destination = if (archive == null && previous != null) previous else when (
            val created = downloads.create(name, payload.photos?.mimeType ?: if (archive != null) "application/zip" else
                com.hea.cli.mobile.client.ExternalDocument.contentType(name, null,
                    android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())), downloadFolder, mediaAlbum = payload.photos?.albumName, outputTree = payload.outputTree?.let(android.net.Uri::parse))) {
            is Outcome.Success -> created.value
            is Outcome.Failure -> if (payload.photos == null) throw IOException("download_destination_unavailable")
                else return TaskExecutionResult.Failed(if (created.reason == ProtocolFailure.PermissionDenied) "photo_album_access_denied" else "photo_export_failed", false)
        }
        val offset = if (archive != null) 0L else destination.completedBytes
        // Retain the allocated target even if the first network request is interrupted.
        checkpoint(TaskCheckpoint(offset, destination.id, remoteRevision = record.checkpoint?.remoteRevision), TransferProgress(offset, null))
        business.stage("receive")
        val (request, selected) = route(record)
        taskNetwork.open(record, selected).use { client ->
            wire.requireAuthorization()
            val endpoint = when (source) {
                is DownloadSource.Album -> com.hea.cli.mobile.client.albumArchivePath(source)
                is DownloadSource.Directory -> encodeAccessPath(source.path.value) + "?type=archive"
                is DownloadSource.File -> encodeAccessPath(source.path.value)
            }
            val builder = Request.Builder().url(client.resolve(endpoint))
                .header("Authorization", "Bearer $token")
            builder.header(com.hea.cli.mobile.client.ServerContract.DOWNLOAD_TASK_HEADER, record.ref.id)
            if (offset > 0) builder.header("Range", "bytes=$offset-")
            val call = client.native.newCall(builder.get().build())
            val cancellation = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) call.cancel()
            }
            val trace=com.hea.cli.mobile.client.RequestDiagnostics(logger,java.util.UUID.randomUUID().toString(),"transfer.download","nas",mapOf("taskId" to record.ref.id,"offset" to offset.toString()))
            trace.started()
            try {
                withContext(Dispatchers.IO) {
                    call.execute().use { response ->
                        trace.received(response.code)
                        if (!response.isSuccessful) throw HttpStatusException(response.code, response.header("Retry-After"))
                        if (offset > 0 && response.code != 206) throw RestartDownloadException()
                        val etag = response.header("ETag")
                        if (offset > 0 && (etag == null || etag != record.checkpoint?.remoteRevision))
                            throw RestartDownloadException()
                        val range = response.header("Content-Range")
                        if (offset > 0 && range?.startsWith("bytes $offset-") != true)
                            throw RestartDownloadException()
                        val total = range?.substringAfter('/')?.toLongOrNull() ?: response.body?.contentLength()?.takeIf { it >= 0 }?.plus(offset)
                        val input = response.body?.byteStream() ?: throw IOException("empty_download")
                        val sink = downloads.sink(destination.id)
                        val started = android.os.SystemClock.elapsedRealtime()
                        var position = offset
                        checkpoint(TaskCheckpoint(position, destination.id, remoteRevision = etag), TransferProgress(position, total))
                        val buffer = ByteArray(DOWNLOAD_DURABLE_BATCH_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            var count = 0
                            var throttled = false
                            var remainingGrant = 0L
                            while (count < buffer.size) {
                                currentCoroutineContext().ensureActive()
                                val remainingBody = total?.minus(position + count)
                                if (remainingBody == 0L) break
                                if (remainingBody != null && remainingBody < 0) throw IOException("download_length_invalid")
                                val wanted = minOf(TRANSFER_READ_BYTES.toLong(), (buffer.size - count).toLong(), remainingBody ?: Long.MAX_VALUE).toInt()
                                if (remainingGrant == 0L) {
                                    val grant = traffic.acquire(record.ref, wanted.toLong(), record.request.limits)
                                    remainingGrant = grant.bytes
                                    throttled = throttled || grant.throttled
                                }
                                val length = minOf(wanted.toLong(), remainingGrant).toInt()
                                if (length <= 0) throw IOException("traffic_grant_empty")
                                val received = input.read(buffer, count, length)
                                if (received < 0) break
                                if (received == 0) throw IOException("download_empty_read")
                                count += received
                                remainingGrant -= received
                            }
                            if (count == 0) break
                            // sink.write fsyncs before returning. Never checkpoint buffered bytes.
                            sink.write(position, if (count == buffer.size) buffer else buffer.copyOf(count))
                            position += count
                            val elapsed = (android.os.SystemClock.elapsedRealtime() - started).coerceAtLeast(1)
                            checkpoint(TaskCheckpoint(position, destination.id, remoteRevision = etag),
                                TransferProgress(position, total, (position - offset) * 1000 / elapsed, throttled = throttled))
                        }
                        if (total != null && position != total) throw IOException("download_incomplete")
                        checkpoint(TaskCheckpoint(position, destination.id, remoteRevision = etag, phase = TaskPhase.SYNCING), TransferProgress(position, position))
                        business.stage("local_commit", mapOf("completedBytes" to position.toString()))
                        val committed = downloads.commit(destination.id, position)
                        if (committed is Outcome.Failure) throw IOException("download_commit_failed")
                        checkpoint(TaskCheckpoint(position, destination.id, remoteRevision = etag, phase = TaskPhase.SYNCING), TransferProgress(position, position))
                    }
                }
                router.report(request, RouteFeedback(selected, RequestObservation.SUCCEEDED), networks.current())
                trace.completed()
                return TaskExecutionResult.Completed
            } catch (error: RestartDownloadException) {
                trace.failed(error,"download_revision_changed")
                router.report(request, RouteFeedback(selected, RequestObservation.SUCCEEDED), networks.current())
                checkpoint(TaskCheckpoint(0), TransferProgress(0, null))
                if (downloads.cancel(destination.id) is Outcome.Failure) throw IOException("stale_download_cleanup_failed")
                logger.info("task.download_revision_restart", mapOf("taskId" to record.ref.id))
                return downloadToLocal(record.copy(checkpoint = null), business, checkpoint)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                trace.failed(error,when(error) {is HttpStatusException -> "http_${error.statusCode}";is AuthRequiredException -> "unauthenticated";else -> null})
                router.report(request, RouteFeedback(selected, when (error) {
                    is AuthRequiredException -> RequestObservation.AUTHENTICATION_FAILED
                    is HttpStatusException -> RequestObservation.BUSINESS_REJECTED
                    else -> RequestObservation.CONNECTION_FAILED
                }, mayHaveReachedServer = false), networks.current())
                throw error
            } finally { cancellation?.dispose() }
        }
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private class RestartDownloadException : IOException("download_revision_changed")
}
