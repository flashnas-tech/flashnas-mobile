package com.hea.cli.mobile.task

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.media.*
import com.hea.cli.mobile.storage.longOrNull
import com.hea.cli.mobile.storage.stringOrNull
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import org.json.JSONObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Local persistence schema, not a backend request or a serialized SDK object. */
internal object TaskJson {
    fun encode(record: TaskRecord): String = with(record) {
        JSONObject().put("schema", 1).put("id", ref.id).put("device", ref.scope.server.deviceId).put("user", ref.scope.userId)
            .put("dedup", request.idempotencyKey).put("payload", payload(request.payload))
            .put("constraints", with(request.constraints) { JSONObject().put("network", network.name).put("charging", chargingOnly).put("battery", minimumBatteryPercent).put("idle", onlyWhenIdle) })
            .put("limits", with(request.limits) { JSONObject().put("speed", maxBytesPerSecond).put("bytes", maxBytesPerJob).put("jobs", maxConcurrentJobs).put("metered", allowMeteredNetwork).put("class", trafficClass.name) })
            .put("retry", with(request.retry) { JSONObject().put("attempts", maxAttempts).put("initial", initialDelayMillis).put("max", maxDelayMillis) })
            .put("state", state.name).put("revision", revision).put("attempts", attempts).put("next", nextAttemptAtEpochMillis).put("failure", failureCode)
            .put("progress", progress?.let { JSONObject().put("done", it.completedBytes).put("total", it.totalBytes).put("speed", it.bytesPerSecond).put("eta", it.etaSeconds).put("throttled", it.throttled) })
            .put("checkpoint", checkpoint?.let { JSONObject().put("done", it.completedBytes).put("transfer", it.transferId).put("source", it.sourceRevision).put("remote", it.remoteRevision).put("work", it.workContent?.id).put("remotePath", it.remotePath).put("metadataObservedAt", it.metadataObservedAt).put("sourceMetadata", it.sourceMetadata?.let { value -> JSONObject(value.toString()) }).put("albumId", it.albumId).put("albumSaved", it.albumSaved).put("captureTimeEvidence", JSONObject(it.captureTimeEvidence)).put("phase", it.phase.name).put("publication", it.publication?.let { receipt -> JSONObject().put("uploadId", receipt.uploadId).put("itemId", receipt.itemId).put("path", receipt.path).put("size", receipt.sizeBytes).put("albumId", receipt.albumId).put("albumState", receipt.albumState).put("prepared", receipt.preparationComplete) }) }).toString()
    }
    fun decode(value: String, scope: AccountScope): TaskRecord {
        val json = JSONObject(value)
        require(json.getInt("schema") == 1 && json.getString("device") == scope.server.deviceId && json.getString("user") == scope.userId)
        val constraints = json.getJSONObject("constraints")
        val limits = json.getJSONObject("limits")
        val retry = json.getJSONObject("retry")
        val request = TaskRequest(scope, readPayload(json.getJSONObject("payload")), json.getString("dedup"),
            TaskConstraints(NetworkRequirement.valueOf(constraints.getString("network")), constraints.getBoolean("charging"), constraints.longOrNull("battery")?.toInt(), constraints.getBoolean("idle")),
            TransferLimits(limits.longOrNull("speed"), limits.longOrNull("bytes"), limits.getInt("jobs"), limits.getBoolean("metered"), TrafficClass.valueOf(limits.getString("class"))),
            RetryPolicy(retry.getInt("attempts"), retry.getLong("initial"), retry.getLong("max")))
        return TaskRecord(TaskRef(scope, json.getString("id")), request, TaskState.valueOf(json.getString("state")), json.getLong("revision"), json.getInt("attempts"),
            json.optJSONObject("progress")?.let { TransferProgress(it.getLong("done"), it.longOrNull("total"), it.longOrNull("speed"), it.longOrNull("eta"), it.getBoolean("throttled")) },
            json.optJSONObject("checkpoint")?.let { TaskCheckpoint(it.getLong("done"), it.stringOrNull("transfer"), it.stringOrNull("source"), it.stringOrNull("remote"), it.stringOrNull("work")?.let(::ContentRef), it.stringOrNull("remotePath"), metadataObservedAt = it.longOrNull("metadataObservedAt"), sourceMetadata = it.optJSONObject("sourceMetadata")?.let { value -> Json.parseToJsonElement(value.toString()).jsonObject }, albumId = it.stringOrNull("albumId"), albumSaved = it.longOrNull("albumSaved")?.toInt(), captureTimeEvidence = readCaptureEvidence(it), phase = it.stringOrNull("phase")?.let(TaskPhase::valueOf) ?: TaskPhase.TRANSFERRING, publication = it.optJSONObject("publication")?.let { receipt -> UploadPublication(receipt.getString("uploadId"), receipt.stringOrNull("itemId"), receipt.getString("path"), receipt.getLong("size"), receipt.stringOrNull("albumId"), receipt.stringOrNull("albumState"), receipt.getBoolean("prepared")) }) },
            json.longOrNull("next"), json.stringOrNull("failure"))
    }
    private fun payload(value: TaskPayload): JSONObject = when (value) {
        is TaskPayload.Upload -> JSONObject().put("type", "upload").put("source", value.source.id).put("destination", value.destination.value).put("name", value.fileName)
            .put("sourceTime", value.sourceTime?.let(::fileTime)).put("albumId", value.albumId)
            .put("sourceFileTimes", writeSourceFileTimes(value.sourceFileTimes))
            .put("sourceMetadata", value.sourceMetadata?.let { JSONObject(it.toString()) })
            .put("captureTimeEvidence", JSONObject(value.captureTimeEvidence))
            .put("motion", value.motionPhoto?.let { JSONObject().put("source", motionSource(it.source)).put("merged", it.mergedArtifact?.id).put("metadata", it.metadata?.let(::metadata)) })
        is TaskPayload.Download -> JSONObject().put("type", if (value.albumItems == null) "download" else "photoLibrary").put("albumItems", value.albumItems).put("directory", value.request.source is DownloadSource.Directory)
            .put("path", when (val source = value.request.source) { is DownloadSource.File -> source.path.value; is DownloadSource.Directory -> source.path.value; is DownloadSource.Album -> null })
            .put("albumId", (value.request.source as? DownloadSource.Album)?.id)
            .put("photos",value.photos?.let { JSONObject().put("album",it.albumName).put("name",it.fileName).put("mime",it.mimeType).put("motionPhoto",it.motionPhoto) })
            .put("outputTree", value.outputTree).put("archiveName", value.request.archive?.fileName).put("fileId", value.fileId).put("revision", value.expectedRevision)
            .put("motion", value.motionPhoto?.let { JSONObject().put("metadata", metadata(it.metadata)).put("native", it.outputPolicy.preferNative).put("fallback", it.outputPolicy.allowMergedFallback).put("album", it.albumName) })
        is TaskPayload.Backup -> with(value) { JSONObject().put("type", "backup").put("profile", profile?.let { JSONObject().put("model", it.deviceModel).put("tag", it.tag) }).put("kind", kind.name).put("policy", policyId).put("source", source.id).put("revision", sourceRevision)
            .put("recoverExisting", recoverExisting).put("backupRoot", backupRoot?.value).put("destination", destination.value).put("name", fileName).put("remoteId", remoteFileId).put("remoteRevision", remoteRevision).put("offset", resumableOffset)
            .put("sourceTime", sourceTime?.let(::fileTime)).put("sourceFileTimes", writeSourceFileTimes(sourceFileTimes))
            .put("motion", motionPhoto?.let { JSONObject().put("source", motionSource(it.source)).put("merged", it.mergedArtifact?.id).put("metadata", it.metadata?.let(::metadata)) }) }
        is TaskPayload.AlbumMetadataBackup -> JSONObject().put("type", "album").put("policy", value.policyId).put("album", value.albumId).put("revision", value.sourceRevision)
        is TaskPayload.RemoteDownload -> JSONObject().put("type", "remote").put("remoteId", value.remoteTaskId)
    }
    private fun readPayload(json: JSONObject): TaskPayload = when (json.getString("type")) {
        "upload" -> TaskPayload.Upload(ContentRef(json.getString("source")), RemotePath(json.getString("destination")), json.getString("name"), motionPhoto = json.optJSONObject("motion")?.let {
            MotionPhotoUpload(readMotionSource(it.getJSONObject("source")), it.stringOrNull("merged")?.let(::ContentRef), it.optJSONObject("metadata")?.let(::readMetadata))
        }, sourceTime = json.optJSONObject("sourceTime")?.let(::readFileTime), albumId = json.stringOrNull("albumId"),
            sourceFileTimes = readSourceFileTimes(json.optJSONObject("sourceFileTimes")),
            sourceMetadata = json.optJSONObject("sourceMetadata")?.let { Json.parseToJsonElement(it.toString()).jsonObject },
            captureTimeEvidence = readCaptureEvidence(json))
        "download", "photoLibrary" -> {
            val album = json.stringOrNull("albumId")
            val request = when {
                album != null -> DownloadRequest(DownloadSource.Album(album), ArchiveOptions(fileName = json.getString("archiveName")))
                json.getBoolean("directory") -> DownloadRequest(DownloadSource.Directory(RemotePath(json.getString("path"))), ArchiveOptions(fileName = json.stringOrNull("archiveName")))
                else -> DownloadRequest(DownloadSource.File(RemotePath(json.getString("path"))))
            }
            TaskPayload.Download(request, json.stringOrNull("fileId"), json.stringOrNull("revision"), json.optJSONObject("motion")?.let {
                MotionPhotoDownload(readMetadata(it.getJSONObject("metadata")), MotionPhotoOutputPolicy(it.getBoolean("native"), it.getBoolean("fallback")), it.stringOrNull("album"))
            }, albumItems = if (json.getString("type") == "photoLibrary") json.getInt("albumItems") else null, outputTree = json.stringOrNull("outputTree"), photos = json.optJSONObject("photos")?.let { PhotoDownloadTarget(it.getString("album"),it.getString("name"),it.getString("mime"),it.optBoolean("motionPhoto",false)) })
        }
        "backup" -> TaskPayload.Backup(BackupKind.valueOf(json.getString("kind")), json.getString("policy"), ContentRef(json.getString("source")), json.getString("revision"),
            RemotePath(json.getString("destination")), json.getString("name"), remoteFileId = json.stringOrNull("remoteId"),
            remoteRevision = json.stringOrNull("remoteRevision"), resumableOffset = json.getLong("offset"), recoverExisting = json.optBoolean("recoverExisting", false), backupRoot = json.stringOrNull("backupRoot")?.let(::RemotePath),
            profile = json.optJSONObject("profile")?.let { com.hea.cli.mobile.backup.BackupProfile(it.getString("model"), it.getString("tag")) },
            sourceTime = json.optJSONObject("sourceTime")?.let(::readFileTime),
            sourceFileTimes = readSourceFileTimes(json.optJSONObject("sourceFileTimes")),
            motionPhoto = json.optJSONObject("motion")?.let { MotionPhotoUpload(readMotionSource(it.getJSONObject("source")),
                it.stringOrNull("merged")?.let(::ContentRef), it.optJSONObject("metadata")?.let(::readMetadata)) })
        "album" -> TaskPayload.AlbumMetadataBackup(json.getString("policy"), json.getString("album"), json.getString("revision"))
        "remote" -> TaskPayload.RemoteDownload(json.getString("remoteId"))
        else -> throw IllegalArgumentException("unknown task payload")
    }
    internal fun metadata(value: MotionPhotoMetadata): JSONObject = with(value) { JSONObject().put("format", imageFormat.name).put("imageMime", imageMimeType).put("videoMime", videoMimeType)
        .put("imageSize", imageSizeBytes).put("videoSize", videoSizeBytes).put("mergedSize", mergedSizeBytes).put("profile", profileVersion).put("videoOffset", videoOffsetBytes) }
    internal fun readMetadata(json: JSONObject) = MotionPhotoMetadata(MotionPhotoImageFormat.valueOf(json.getString("format")), json.getString("imageMime"), json.getString("videoMime"),
        json.longOrNull("imageSize"), json.longOrNull("videoSize"), json.longOrNull("mergedSize"), json.getInt("profile"), videoOffsetBytes = json.longOrNull("videoOffset"))
    private fun readCaptureEvidence(json: JSONObject): Map<String, String> =
        json.optJSONObject("captureTimeEvidence")?.let { obj -> obj.keys().asSequence().associateWith { obj.getString(it) } } ?: emptyMap()
    private fun fileTime(value: FileTime) = JSONObject().put("epochMillis", value.epochMillis).put("origin", value.origin.name)
    private fun writeSourceFileTimes(value: com.hea.cli.mobile.media.SourceFileTimes) = JSONObject()
        .put("createdAt", value.createdAt).put("modifiedAt", value.modifiedAt)
    private fun readSourceFileTimes(json: JSONObject?) = com.hea.cli.mobile.media.SourceFileTimes(
        createdAt = json?.longOrNull("createdAt"), modifiedAt = json?.longOrNull("modifiedAt"),
    )
    private fun readFileTime(json: JSONObject) = FileTime(json.getLong("epochMillis"), FileTimeOrigin.valueOf(json.getString("origin")))
    private fun part(value: MotionPhotoPartRef) = JSONObject().put("part", value.part.name).put("content", value.content.id).put("mime", value.mimeType).put("size", value.sizeBytes).put("revision", value.sourceRevision)
    private fun readPart(json: JSONObject) = MotionPhotoPartRef(MotionPhotoPart.valueOf(json.getString("part")), ContentRef(json.getString("content")), json.getString("mime"), json.longOrNull("size"), json.stringOrNull("revision"))
    private fun motionSource(value: MotionPhotoSource) = JSONObject().put("image", part(value.image)).put("video", value.video?.let(::part)).put("layout", value.sourceLayout.name).put("evidence", value.detectionEvidence.name)
    private fun readMotionSource(json: JSONObject) = MotionPhotoSource(readPart(json.getJSONObject("image")), json.optJSONObject("video")?.let(::readPart),
        MotionPhotoSourceLayout.valueOf(json.getString("layout")), MotionPhotoDetectionEvidence.valueOf(json.getString("evidence")))
}
