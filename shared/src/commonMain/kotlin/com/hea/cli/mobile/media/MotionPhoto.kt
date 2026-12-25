package com.hea.cli.mobile.media

import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.filecenter.MotionPhotoMetadata

enum class MotionPhotoPart { PRIMARY_IMAGE, MOTION_VIDEO }

/** An opaque, account-scoped provider reference. It is not a filesystem path. */
data class MotionPhotoPartRef(
    val part: MotionPhotoPart,
    val content: LocalContentRef,
    val mimeType: String,
    val sizeBytes: Long? = null,
    val sourceRevision: String? = null,
) {
    init {
        require(mimeType.isNotBlank())
        require(sizeBytes == null || sizeBytes >= 0)
    }
}

data class MotionPhotoSource(
    val image: MotionPhotoPartRef,
    /** Null when the platform provider already exposes one embedded file. */
    val video: MotionPhotoPartRef? = null,
    /** How the phone's media provider exposed this source before upload preparation. */
    val sourceLayout: MotionPhotoSourceLayout,
    val detectionEvidence: MotionPhotoDetectionEvidence,
) {
    init {
        require(image.part == MotionPhotoPart.PRIMARY_IMAGE)
        if (video != null) {
            require(video.part == MotionPhotoPart.MOTION_VIDEO)
            require(image.content != video.content)
        }
        when (sourceLayout) {
            MotionPhotoSourceLayout.IOS_PHOTOS_PAIR -> {
                require(video != null) { "A paired Motion Photo source requires a video part" }
                require(detectionEvidence == MotionPhotoDetectionEvidence.IOS_SYSTEM_LIVE_PHOTO_FLAG)
            }
            MotionPhotoSourceLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR -> {
                require(video != null) { "A paired Motion Photo source requires a video part" }
                require(
                    detectionEvidence == MotionPhotoDetectionEvidence.ANDROID_PROVIDER_ASSOCIATION ||
                        detectionEvidence == MotionPhotoDetectionEvidence.ANDROID_COMPANION_HEURISTIC,
                )
            }
            MotionPhotoSourceLayout.ANDROID_EMBEDDED_FILE -> {
                require(video == null) { "An embedded Motion Photo source must be one file" }
                require(detectionEvidence == MotionPhotoDetectionEvidence.ANDROID_EMBEDDED_METADATA)
            }
        }
    }
}

/**
 * The source layout is a platform/provider fact. It is deliberately not a
 * remote file format: the server always receives one merged payload.
 */
enum class MotionPhotoSourceLayout {
    IOS_PHOTOS_PAIR,
    ANDROID_EMBEDDED_FILE,
    ANDROID_SEPARATE_MEDIASTORE_PAIR,
}

/** Evidence collected by a platform adapter; this is not a universal Android database flag. */
enum class MotionPhotoDetectionEvidence {
    IOS_SYSTEM_LIVE_PHOTO_FLAG,
    ANDROID_EMBEDDED_METADATA,
    ANDROID_PROVIDER_ASSOCIATION,
    ANDROID_COMPANION_HEURISTIC,
}

data class MotionPhotoCandidate(
    val id: String,
    val matchingKey: String,
    val part: MotionPhotoPartRef,
    val capturedAtEpochSeconds: Long? = null,
    val durationSeconds: Int? = null,
) {
    init {
        require(id.isNotBlank())
        require(matchingKey.isNotBlank())
        require(durationSeconds == null || durationSeconds >= 0)
    }
}

const val MOTION_PAIR_MAX_TIME_DELTA_SECONDS = 2L
const val MOTION_PAIR_MAX_VIDEO_SECONDS = 8

data class MotionPhotoPairingPolicy(
    val maxTimeDeltaSeconds: Long = MOTION_PAIR_MAX_TIME_DELTA_SECONDS,
    val maxMotionVideoDurationSeconds: Int = MOTION_PAIR_MAX_VIDEO_SECONDS,
) {
    init {
        require(maxTimeDeltaSeconds >= 0)
        require(maxMotionVideoDurationSeconds > 0)
    }
}

data class MotionPhotoPairingResult(
    val pairs: List<MotionPhotoSource>,
    val unmatched: List<MotionPhotoCandidate>,
)

/** Pure Android companion-asset pairing; iOS Live Photo adapters may provide a pair directly. */
fun resolveMotionPhotoPairs(
    candidates: List<MotionPhotoCandidate>,
    policy: MotionPhotoPairingPolicy = MotionPhotoPairingPolicy(),
): MotionPhotoPairingResult {
    val pairs = mutableListOf<MotionPhotoSource>()
    val matchedIds = mutableSetOf<String>()
    // Group before comparing; ordinary albums must not do images × all videos.
    for (group in candidates.distinctBy { it.id }.groupBy { it.matchingKey }.values) {
        val images = group.filter { it.part.part == MotionPhotoPart.PRIMARY_IMAGE && it.capturedAtEpochSeconds != null }
        val videos = group.filter {
            it.part.part == MotionPhotoPart.MOTION_VIDEO && it.capturedAtEpochSeconds != null &&
                it.durationSeconds != null && it.durationSeconds in 1..policy.maxMotionVideoDurationSeconds
        }
        val edges = images.associateWith { image -> videos.filter { video ->
            image.id != video.id && kotlin.math.abs(requireNotNull(image.capturedAtEpochSeconds) -
                requireNotNull(video.capturedAtEpochSeconds)) <= policy.maxTimeDeltaSeconds
        } }
        val imageCounts = edges.values.flatten().groupingBy { it.id }.eachCount()
        for ((image, matches) in edges) {
            val video = matches.singleOrNull()?.takeIf { imageCounts[it.id] == 1 } ?: continue
            matchedIds += image.id
            matchedIds += video.id
            pairs += MotionPhotoSource(image.part, video.part,
                MotionPhotoSourceLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR,
                MotionPhotoDetectionEvidence.ANDROID_COMPANION_HEURISTIC)
        }
    }
    return MotionPhotoPairingResult(pairs, candidates.filter { it.id !in matchedIds })
}

/** Flutter-compatible name normalization; directory identity remains case-sensitive. */
fun motionPhotoMatchingKey(volume: String, directory: String?, fileName: String): String? {
    if (volume.isBlank() || directory == null || directory.isBlank()) return null
    val stem = fileName.substringBeforeLast('.', "").lowercase()
        .replace(Regex("(_mp|_motion|_live|_video)$"), "")
        .replace(Regex("(\\s*\\(\\d+\\))$"), "")
    if (stem.isBlank()) return null
    return listOf(volume, directory.trimEnd('/'), stem).joinToString("") { "${it.length}:$it" }
}

fun motionPhotoFileName(imageName: String): String {
    val stem = imageName.substringBeforeLast('.')
    val extension = when (imageName.substringAfterLast('.').lowercase()) {
        "jpg", "jpeg" -> "jpg"
        "heic", "heif" -> "heic"
        else -> throw IllegalArgumentException("unsupported paired image extension")
    }
    return (if (stem.endsWith("_MP", ignoreCase = true)) stem else "${stem}_MP") + "." + extension
}

/** Provider edits to pairing facts can happen without changing file size/mtime. */
fun motionPhotoCandidateRevision(
    fileRevision: String,
    matchingKey: String,
    capturedAtEpochSeconds: Long?,
    durationSeconds: Int?,
): String = listOf(fileRevision, matchingKey, capturedAtEpochSeconds?.toString().orEmpty(), durationSeconds?.toString().orEmpty())
    .joinToString(prefix = "motion-candidate-v1:", separator = "") { "${it.length}:$it" }

/** Both source revisions are part of task identity; changing only the video is a new source. */
fun MotionPhotoSource.compositeRevision(): String = listOfNotNull(image, video).flatMap {
    listOf(it.content.id, requireNotNull(it.sourceRevision), requireNotNull(it.sizeBytes).toString())
}.joinToString(prefix = "motion-pair-v1:", separator = "") { "${it.length}:$it" }

/** One durable upload artifact. The server never receives the two source parts separately. */
data class MotionPhotoArtifact(
    val merged: LocalContentRef,
    val fileName: String,
    val metadata: MotionPhotoMetadata,
    val imageSourceRevision: String? = null,
    val videoSourceRevision: String? = null,
) {
    init { require(fileName.isNotBlank()) }
}

data class MotionPhotoParts(
    val image: MotionPhotoPartRef,
    val video: MotionPhotoPartRef,
) {
    init {
        require(image.part == MotionPhotoPart.PRIMARY_IMAGE)
        require(video.part == MotionPhotoPart.MOTION_VIDEO)
    }
}

enum class MotionPhotoPlatform { IOS, ANDROID }

/** How a downloaded merged payload can be committed to the platform library. */
enum class MotionPhotoImportLayout {
    IOS_LIVE_PHOTO_PAIR,
    ANDROID_EMBEDDED_FILE,
    ANDROID_SEPARATE_MEDIASTORE_PAIR,
    MERGED_FILE_ONLY,
}

data class MotionPhotoCapability(
    val platform: MotionPhotoPlatform,
    /** Reported by the platform adapter after inspecting this device/provider. */
    val importLayout: MotionPhotoImportLayout,
    /** Must be explicitly enabled after a device/provider write capability check. */
    val canWriteNative: Boolean = false,
)

enum class MotionPhotoOutput {
    IOS_LIVE_PHOTO_PAIR,
    ANDROID_EMBEDDED_FILE,
    ANDROID_SEPARATE_MEDIASTORE_PAIR,
    MERGED_FILE,
}

data class MotionPhotoOutputPolicy(
    val preferNative: Boolean = true,
    val allowMergedFallback: Boolean = true,
)

fun MotionPhotoOutputPolicy.choose(capability: MotionPhotoCapability): MotionPhotoOutput {
    val native = if (preferNative && capability.canWriteNative) {
        when (capability.importLayout) {
            MotionPhotoImportLayout.IOS_LIVE_PHOTO_PAIR -> {
                require(capability.platform == MotionPhotoPlatform.IOS) {
                    "iOS Live Photo import requires an iOS platform adapter"
                }
                MotionPhotoOutput.IOS_LIVE_PHOTO_PAIR
            }
            MotionPhotoImportLayout.ANDROID_EMBEDDED_FILE -> {
                require(capability.platform == MotionPhotoPlatform.ANDROID) {
                    "Android embedded import requires an Android platform adapter"
                }
                MotionPhotoOutput.ANDROID_EMBEDDED_FILE
            }
            MotionPhotoImportLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR -> {
                require(capability.platform == MotionPhotoPlatform.ANDROID) {
                    "Android MediaStore pair import requires an Android platform adapter"
                }
                MotionPhotoOutput.ANDROID_SEPARATE_MEDIASTORE_PAIR
            }
            MotionPhotoImportLayout.MERGED_FILE_ONLY -> null
        }
    } else {
        null
    }
    return native ?: run {
        require(allowMergedFallback) { "No supported Motion Photo output" }
        MotionPhotoOutput.MERGED_FILE
    }
}

/** One iOS Live Photo asset, one Android embedded asset, or two Android media records. */
data class NativeMotionPhotoRef(
    val layout: MotionPhotoOutput,
    val primary: LocalContentRef,
    val companion: LocalContentRef? = null,
) {
    init {
        when (layout) {
            MotionPhotoOutput.IOS_LIVE_PHOTO_PAIR,
            MotionPhotoOutput.ANDROID_EMBEDDED_FILE -> require(companion == null)
            MotionPhotoOutput.ANDROID_SEPARATE_MEDIASTORE_PAIR -> require(companion != null)
            MotionPhotoOutput.MERGED_FILE ->
                throw IllegalArgumentException("A merged file is not a native library asset")
        }
    }
}

sealed interface MotionPhotoMaterialization {
    data class Native(val value: NativeMotionPhotoRef) : MotionPhotoMaterialization
    data class Merged(val value: LocalContentRef) : MotionPhotoMaterialization
}

/**
 * Platform-neutral media transformation boundary. Implementations must use
 * bounded file streams and account work storage; no whole-file byte API exists here.
 */
interface MotionPhotoCodec {
    suspend fun inspect(merged: LocalContentRef): Outcome<MotionPhotoMetadata?>
    /** Merge a pair, or validate and stream-copy an embedded source into durable account work. */
    suspend fun prepareUpload(source: MotionPhotoSource, outputFileName: String): Outcome<MotionPhotoArtifact>
    suspend fun split(artifact: MotionPhotoArtifact): Outcome<MotionPhotoParts>
}

sealed interface MotionPhotoNativeInput {
    /** iOS Live Photo or Android split-resource import. */
    data class Pair(val parts: MotionPhotoParts) : MotionPhotoNativeInput
    /** Android embedded-file import. */
    data class Embedded(val merged: LocalContentRef) : MotionPhotoNativeInput
}

/** Photos/MediaStore integration belongs to Android/iOS adapters. */
interface MotionPhotoMaterializer {
    /** Re-evaluate before each import; permission and provider capability can change. */
    val capability: MotionPhotoCapability

    suspend fun saveNative(
        input: MotionPhotoNativeInput,
        albumName: String? = null,
    ): Outcome<NativeMotionPhotoRef>
}
