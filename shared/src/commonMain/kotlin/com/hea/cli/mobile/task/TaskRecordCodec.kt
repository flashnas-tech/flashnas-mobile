package com.hea.cli.mobile.task

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.media.*
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.*
import kotlinx.serialization.json.*

/**
 * Common task persistence codec. Schema 1 matches the existing Android TaskJson fields. Android
 * keeps its adapter during the independent platform work; new iOS storage uses this codec. Never
 * serializes credentials or arbitrary platform objects. Scope is checked before payload decode.
 */
internal object TaskRecordCodec {
    fun encode(record: TaskRecord): String =
        with(record) {
            buildJsonObject {
                    put("schema", 1)
                    put("id", ref.id)
                    put("device", ref.scope.server.deviceId)
                    put("user", ref.scope.userId)
                    put("dedup", request.idempotencyKey)
                    put("payload", payload(request.payload))
                    put(
                        "constraints",
                        with(request.constraints) {
                            buildJsonObject {
                                put("network", network.name)
                                put("charging", chargingOnly)
                                put("battery", minimumBatteryPercent)
                                put("idle", onlyWhenIdle)
                            }
                        },
                    )
                    put(
                        "limits",
                        with(request.limits) {
                            buildJsonObject {
                                put("speed", maxBytesPerSecond)
                                put("bytes", maxBytesPerJob)
                                put("jobs", maxConcurrentJobs)
                                put("metered", allowMeteredNetwork)
                                put("class", trafficClass.name)
                            }
                        },
                    )
                    put(
                        "retry",
                        with(request.retry) {
                            buildJsonObject {
                                put("attempts", maxAttempts)
                                put("initial", initialDelayMillis)
                                put("max", maxDelayMillis)
                            }
                        },
                    )
                    put("state", state.name)
                    put("revision", revision)
                    put("attempts", attempts)
                    put("next", nextAttemptAtEpochMillis)
                    put("failure", failureCode)
                    put(
                        "progress",
                        progress?.let {
                            buildJsonObject {
                                put("done", it.completedBytes)
                                put("total", it.totalBytes)
                                put("speed", it.bytesPerSecond)
                                put("eta", it.etaSeconds)
                                put("throttled", it.throttled)
                            }
                        },
                    )
                    put(
                        "checkpoint",
                        checkpoint?.let {
                            buildJsonObject {
                                put("done", it.completedBytes)
                                put("transfer", it.transferId)
                                put("source", it.sourceRevision)
                                put("remote", it.remoteRevision)
                                put("work", it.workContent?.id)
                                put("remotePath", it.remotePath)
                                put("metadataObservedAt", it.metadataObservedAt)
                                put("sourceMetadata", it.sourceMetadata)
                                put("albumId", it.albumId)
                                it.albumSaved?.let { count -> put("albumSaved", count) }
                                put(
                                    "captureTimeEvidence",
                                    JsonObject(
                                        it.captureTimeEvidence.mapValues { entry ->
                                            JsonPrimitive(entry.value)
                                        }
                                    ),
                                )
                                put("phase", it.phase.name)
                                put(
                                    "publication",
                                    it.publication?.let { receipt ->
                                        buildJsonObject {
                                            put("uploadId", receipt.uploadId)
                                            put("itemId", receipt.itemId)
                                            put("path", receipt.path)
                                            put("size", receipt.sizeBytes)
                                            put("albumId", receipt.albumId)
                                            put("albumState", receipt.albumState)
                                            put("prepared", receipt.preparationComplete)
                                        }
                                    },
                                )
                            }
                        },
                    )
                }
                .toString()
        }

    fun decode(value: String, scope: AccountScope): TaskRecord {
        val json = Json.parseToJsonElement(value).jsonObject
        require(
            json.requiredInt("schema") == 1 &&
                json.requiredString("device") == scope.server.deviceId &&
                json.requiredString("user") == scope.userId
        )
        val constraints = json.requiredObject("constraints")
        val limits = json.requiredObject("limits")
        val retry = json.requiredObject("retry")
        val request =
            TaskRequest(
                scope,
                readPayload(json.requiredObject("payload")),
                json.requiredString("dedup"),
                TaskConstraints(
                    NetworkRequirement.valueOf(constraints.requiredString("network")),
                    constraints.requiredBoolean("charging"),
                    constraints.intOrNull("battery"),
                    constraints.requiredBoolean("idle"),
                ),
                TransferLimits(
                    limits.longOrNull("speed"),
                    limits.longOrNull("bytes"),
                    limits.requiredInt("jobs"),
                    limits.requiredBoolean("metered"),
                    TrafficClass.valueOf(limits.requiredString("class")),
                ),
                RetryPolicy(
                    retry.requiredInt("attempts"),
                    retry.requiredLong("initial"),
                    retry.requiredLong("max"),
                ),
            )
        return TaskRecord(
            TaskRef(scope, json.requiredString("id")),
            request,
            TaskState.valueOf(json.requiredString("state")),
            json.requiredLong("revision"),
            json.requiredInt("attempts"),
            json.objectOrNull("progress")?.let {
                TransferProgress(
                    it.requiredLong("done"),
                    it.longOrNull("total"),
                    it.longOrNull("speed"),
                    it.longOrNull("eta"),
                    it.requiredBoolean("throttled"),
                )
            },
            json.objectOrNull("checkpoint")?.let {
                TaskCheckpoint(
                    it.requiredLong("done"),
                    it.stringOrNull("transfer"),
                    it.stringOrNull("source"),
                    it.stringOrNull("remote"),
                    it.stringOrNull("work")?.let(::ContentRef),
                    it.stringOrNull("remotePath"),
                    metadataObservedAt = it.longOrNull("metadataObservedAt"),
                    sourceMetadata = it.objectOrNull("sourceMetadata"),
                    albumId = it.stringOrNull("albumId"), albumSaved = it.intOrNull("albumSaved"),
                    captureTimeEvidence = readCaptureEvidence(it),
                    phase =
                        it.stringOrNull("phase")?.let(TaskPhase::valueOf) ?: TaskPhase.TRANSFERRING,
                    publication =
                        it.objectOrNull("publication")?.let { receipt ->
                            UploadPublication(
                                receipt.requiredString("uploadId"),
                                receipt.stringOrNull("itemId"),
                                receipt.requiredString("path"),
                                receipt.requiredLong("size"),
                                receipt.stringOrNull("albumId"),
                                receipt.stringOrNull("albumState"),
                                receipt.requiredBoolean("prepared"),
                            )
                        },
                )
            },
            json.longOrNull("next"),
            json.stringOrNull("failure"),
        )
    }

    private fun payload(value: TaskPayload): JsonObject =
        when (value) {
            is TaskPayload.Upload ->
                buildJsonObject {
                    put("type", "upload")
                    put("source", value.source.id)
                    put("destination", value.destination.value)
                    put("name", value.fileName)
                    value.keepBothOnConflict?.let { put("keepBothOnConflict", it) }
                    put("sourceTime", value.sourceTime?.let(::fileTime))
                    put("albumId", value.albumId)
                    put("sourceFileTimes", writeSourceFileTimes(value.sourceFileTimes))
                    put("sourceMetadata", value.sourceMetadata)
                    put(
                        "captureTimeEvidence",
                        JsonObject(
                            value.captureTimeEvidence.mapValues { entry ->
                                JsonPrimitive(entry.value)
                            }
                        ),
                    )
                    put(
                        "motion",
                        value.motionPhoto?.let {
                            buildJsonObject {
                                put("source", motionSource(it.source))
                                put("merged", it.mergedArtifact?.id)
                                put("metadata", it.metadata?.let(::metadata))
                            }
                        },
                    )
                }
            is TaskPayload.Download ->
                buildJsonObject {
                    put("type", if (value.albumItems == null) "download" else "photoLibrary")
                    value.albumItems?.let { put("albumItems", it) }
                    put("directory", value.request.source is DownloadSource.Directory)
                    put(
                        "path",
                        when (val source = value.request.source) {
                            is DownloadSource.File -> source.path.value
                            is DownloadSource.Directory -> source.path.value
                            is DownloadSource.Album -> null
                        },
                    )
                    put("photos", value.photos?.let { buildJsonObject { put("album",it.albumName); put("name",it.fileName); put("mime",it.mimeType); put("motionPhoto",it.motionPhoto) } })
                    (value.request.source as? DownloadSource.Album)?.let { put("albumId", it.id) }
                    value.outputTree?.let { put("outputTree", it) }
                    put("archiveName", value.request.archive?.fileName)
                    value.fileName?.let { put("fileName", it) }
                    put("fileId", value.fileId)
                    put("revision", value.expectedRevision)
                    put(
                        "motion",
                        value.motionPhoto?.let {
                            buildJsonObject {
                                put("metadata", metadata(it.metadata))
                                put("native", it.outputPolicy.preferNative)
                                put("fallback", it.outputPolicy.allowMergedFallback)
                                put("album", it.albumName)
                            }
                        },
                    )
                }
            is TaskPayload.Backup ->
                with(value) {
                    buildJsonObject {
                        put("type", "backup")
                        put("recoverExisting", recoverExisting)
                        backupRoot?.let { put("backupRoot", it.value) }
                        put(
                            "profile",
                            profile?.let {
                                buildJsonObject {
                                    put("model", it.deviceModel)
                                    put("tag", it.tag)
                                }
                            },
                        )
                        put("kind", kind.name)
                        put("policy", policyId)
                        put("source", source.id)
                        put("revision", sourceRevision)
                        put("destination", destination.value)
                        put("name", fileName)
                        put("remoteId", remoteFileId)
                        put("remoteRevision", remoteRevision)
                        put("offset", resumableOffset)
                        put("sourceTime", sourceTime?.let(::fileTime))
                        put("sourceFileTimes", writeSourceFileTimes(sourceFileTimes))
                        put(
                            "motion",
                            motionPhoto?.let {
                                buildJsonObject {
                                    put("source", motionSource(it.source))
                                    put("merged", it.mergedArtifact?.id)
                                    put("metadata", it.metadata?.let(::metadata))
                                }
                            },
                        )
                    }
                }
            is TaskPayload.AlbumMetadataBackup ->
                buildJsonObject {
                    put("type", "album")
                    put("policy", value.policyId)
                    put("album", value.albumId)
                    put("revision", value.sourceRevision)
                }
            is TaskPayload.RemoteDownload ->
                buildJsonObject {
                    put("type", "remote")
                    put("remoteId", value.remoteTaskId)
                }
        }

    private fun readPayload(json: JsonObject): TaskPayload =
        when (json.requiredString("type")) {
            "upload" ->
                TaskPayload.Upload(
                    ContentRef(json.requiredString("source")),
                    RemotePath(json.requiredString("destination")),
                    json.requiredString("name"),
                    motionPhoto =
                        json.objectOrNull("motion")?.let {
                            MotionPhotoUpload(
                                readMotionSource(it.requiredObject("source")),
                                it.stringOrNull("merged")?.let(::ContentRef),
                                it.objectOrNull("metadata")?.let(::readMetadata),
                            )
                        },
                    sourceTime = json.objectOrNull("sourceTime")?.let(::readFileTime),
                    albumId = json.stringOrNull("albumId"),
                    sourceFileTimes = readSourceFileTimes(json.objectOrNull("sourceFileTimes")),
                    sourceMetadata = json.objectOrNull("sourceMetadata"),
                    captureTimeEvidence = readCaptureEvidence(json),
                    keepBothOnConflict = json["keepBothOnConflict"]?.jsonPrimitive?.boolean,
                )
            "download", "photoLibrary" -> {
                val album = json.stringOrNull("albumId")
                val request =
                    if (album != null) DownloadRequest(DownloadSource.Album(album), ArchiveOptions(fileName = json.requiredString("archiveName")))
                    else if (json.requiredBoolean("directory"))
                        DownloadRequest(
                            DownloadSource.Directory(RemotePath(json.requiredString("path"))),
                            ArchiveOptions(fileName = json.stringOrNull("archiveName")),
                        )
                    else DownloadRequest(DownloadSource.File(RemotePath(json.requiredString("path"))))
                TaskPayload.Download(
                    request,
                    json.stringOrNull("fileId"),
                    json.stringOrNull("revision"),
                    json.objectOrNull("motion")?.let {
                        MotionPhotoDownload(
                            readMetadata(it.requiredObject("metadata")),
                            MotionPhotoOutputPolicy(
                                it.requiredBoolean("native"),
                                it.requiredBoolean("fallback"),
                            ),
                            it.stringOrNull("album"),
                        )
                    },
                    fileName = json.stringOrNull("fileName"),
                    outputTree = json.stringOrNull("outputTree"),
                    albumItems = if (json.requiredString("type") == "photoLibrary") json.requiredInt("albumItems") else null,
                    photos = json.objectOrNull("photos")?.let { PhotoDownloadTarget(it.requiredString("album"),it.requiredString("name"),it.requiredString("mime"),it["motionPhoto"]?.jsonPrimitive?.booleanOrNull ?: false) },
                )
            }
            "backup" ->
                TaskPayload.Backup(
                    BackupKind.valueOf(json.requiredString("kind")),
                    json.requiredString("policy"),
                    ContentRef(json.requiredString("source")),
                    json.requiredString("revision"),
                    RemotePath(json.requiredString("destination")),
                    json.requiredString("name"),
                    remoteFileId = json.stringOrNull("remoteId"),
                    remoteRevision = json.stringOrNull("remoteRevision"),
                    resumableOffset = json.requiredLong("offset"),
                    profile =
                        json.objectOrNull("profile")?.let {
                            com.hea.cli.mobile.backup.BackupProfile(
                                it.requiredString("model"),
                                it.requiredString("tag"),
                            )
                        },
                    recoverExisting = json["recoverExisting"]?.jsonPrimitive?.booleanOrNull ?: false,
                    backupRoot = json["backupRoot"]?.jsonPrimitive?.contentOrNull?.let(::RemotePath),
                    sourceTime = json.objectOrNull("sourceTime")?.let(::readFileTime),
                    sourceFileTimes = readSourceFileTimes(json.objectOrNull("sourceFileTimes")),
                    motionPhoto =
                        json.objectOrNull("motion")?.let {
                            MotionPhotoUpload(
                                readMotionSource(it.requiredObject("source")),
                                it.stringOrNull("merged")?.let(::ContentRef),
                                it.objectOrNull("metadata")?.let(::readMetadata),
                            )
                        },
                )
            "album" ->
                TaskPayload.AlbumMetadataBackup(
                    json.requiredString("policy"),
                    json.requiredString("album"),
                    json.requiredString("revision"),
                )
            "remote" -> TaskPayload.RemoteDownload(json.requiredString("remoteId"))
            else -> throw IllegalArgumentException("unknown task payload")
        }

    internal fun metadata(value: MotionPhotoMetadata): JsonObject =
        with(value) {
            buildJsonObject {
                put("format", imageFormat.name)
                put("imageMime", imageMimeType)
                put("videoMime", videoMimeType)
                put("imageSize", imageSizeBytes)
                put("videoSize", videoSizeBytes)
                put("mergedSize", mergedSizeBytes)
                put("profile", profileVersion)
                put("videoOffset", videoOffsetBytes)
            }
        }

    internal fun readMetadata(json: JsonObject) =
        MotionPhotoMetadata(
            MotionPhotoImageFormat.valueOf(json.requiredString("format")),
            json.requiredString("imageMime"),
            json.requiredString("videoMime"),
            json.longOrNull("imageSize"),
            json.longOrNull("videoSize"),
            json.longOrNull("mergedSize"),
            json.requiredInt("profile"),
            videoOffsetBytes = json.longOrNull("videoOffset"),
        )

    private fun readCaptureEvidence(json: JsonObject): Map<String, String> =
        json.objectOrNull("captureTimeEvidence")?.let { obj ->
            obj.keys.asSequence().associateWith { obj.requiredString(it) }
        } ?: emptyMap()

    private fun fileTime(value: FileTime) = buildJsonObject {
        put("epochMillis", value.epochMillis)
        put("origin", value.origin.name)
    }

    private fun writeSourceFileTimes(value: com.hea.cli.mobile.media.SourceFileTimes) =
        buildJsonObject {
            put("createdAt", value.createdAt)
            put("modifiedAt", value.modifiedAt)
        }

    private fun readSourceFileTimes(json: JsonObject?) =
        com.hea.cli.mobile.media.SourceFileTimes(
            createdAt = json?.longOrNull("createdAt"),
            modifiedAt = json?.longOrNull("modifiedAt"),
        )

    private fun readFileTime(json: JsonObject) =
        FileTime(
            json.requiredLong("epochMillis"),
            FileTimeOrigin.valueOf(json.requiredString("origin")),
        )

    private fun part(value: MotionPhotoPartRef) = buildJsonObject {
        put("part", value.part.name)
        put("content", value.content.id)
        put("mime", value.mimeType)
        put("size", value.sizeBytes)
        put("revision", value.sourceRevision)
    }

    private fun readPart(json: JsonObject) =
        MotionPhotoPartRef(
            MotionPhotoPart.valueOf(json.requiredString("part")),
            ContentRef(json.requiredString("content")),
            json.requiredString("mime"),
            json.longOrNull("size"),
            json.stringOrNull("revision"),
        )

    private fun motionSource(value: MotionPhotoSource) = buildJsonObject {
        put("image", part(value.image))
        put("video", value.video?.let(::part))
        put("layout", value.sourceLayout.name)
        put("evidence", value.detectionEvidence.name)
    }

    private fun readMotionSource(json: JsonObject) =
        MotionPhotoSource(
            readPart(json.requiredObject("image")),
            json.objectOrNull("video")?.let(::readPart),
            MotionPhotoSourceLayout.valueOf(json.requiredString("layout")),
            MotionPhotoDetectionEvidence.valueOf(json.requiredString("evidence")),
        )
}

private fun JsonObject.requiredString(key: String): String =
    getValue(key).jsonPrimitive.also { require(it.isString) }.content

private fun JsonObject.requiredLong(key: String): Long = getValue(key).jsonPrimitive.long

private fun JsonObject.requiredInt(key: String): Int = getValue(key).jsonPrimitive.int

private fun JsonObject.requiredBoolean(key: String): Boolean = getValue(key).jsonPrimitive.boolean

private fun JsonObject.requiredObject(key: String): JsonObject = getValue(key).jsonObject

private fun JsonObject.objectOrNull(key: String): JsonObject? =
    get(key)?.takeUnless { it == JsonNull }?.jsonObject

private fun JsonObject.longOrNull(key: String): Long? =
    get(key)?.takeUnless { it == JsonNull }?.jsonPrimitive?.long

private fun JsonObject.stringOrNull(key: String): String? =
    get(key)?.takeUnless { it == JsonNull }?.jsonPrimitive?.also { require(it.isString) }?.content

private fun JsonObjectBuilder.put(key: String, value: JsonObject?) = put(key, value ?: JsonNull)

private fun JsonObject.intOrNull(key: String): Int? =
    get(key)?.takeUnless { it == JsonNull }?.jsonPrimitive?.int
