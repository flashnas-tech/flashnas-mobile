package com.hea.cli.mobile.media

import com.hea.cli.protocol.common.*

/** Provider-specific association must be supplied by a verified OEM adapter, not a brand-name guess. */
fun interface AndroidMotionAssociation {
    suspend fun companion(image: MotionPhotoPartRef): Outcome<MotionPhotoPartRef?>
}
class AndroidMotionPhotoDetector(private val codec: MotionPhotoCodec, private val association: AndroidMotionAssociation? = null) {
    suspend fun detect(image: MotionPhotoPartRef): Outcome<MotionPhotoSource?> {
        require(image.part == MotionPhotoPart.PRIMARY_IMAGE)
        if (image.mimeType !in setOf("image/jpeg", "image/jpg", "image/heic", "image/heif")) return Outcome.Success(null)
        when (val embedded = codec.inspect(image.content)) {
            is Outcome.Failure -> return embedded
            is Outcome.Success -> if (embedded.value != null) return Outcome.Success(MotionPhotoSource(image,
                sourceLayout = MotionPhotoSourceLayout.ANDROID_EMBEDDED_FILE, detectionEvidence = MotionPhotoDetectionEvidence.ANDROID_EMBEDDED_METADATA))
        }
        return when (val pair = association?.companion(image) ?: Outcome.Success(null)) {
            is Outcome.Failure -> pair
            is Outcome.Success -> {
                val video = pair.value
                // MediaStore has no cross-vendor Motion Photo flag. An OEM
                // association is evidence only after the returned handle is
                // checked again at this boundary; otherwise a provider bug
                // could make an unrelated image/video pair upload as one file.
                if (video == null) return Outcome.Success(null)
                if (video.part != MotionPhotoPart.MOTION_VIDEO ||
                    !video.mimeType.lowercase().let { it == "video/mp4" || it == "video/quicktime" || it.startsWith("video/") } ||
                    video.sizeBytes != null && video.sizeBytes <= 0L ||
                    video.content == image.content ||
                    !sameProviderScope(image.content.id, video.content.id)
                ) return Outcome.Success(null)
                Outcome.Success(MotionPhotoSource(image, video,
                    MotionPhotoSourceLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR,
                    MotionPhotoDetectionEvidence.ANDROID_PROVIDER_ASSOCIATION))
            }
        }
    }
    /** Explicit compatibility opt-in; callers must retain heuristic evidence and unmatched items. */
    fun pairCandidates(candidates: List<MotionPhotoCandidate>, policy: MotionPhotoPairingPolicy = MotionPhotoPairingPolicy()) =
        resolveMotionPhotoPairs(candidates, policy = policy)

    /**
     * Association adapters may return private account handles or MediaStore
     * URIs. Private handles must share their account prefix; provider URIs
     * must at least come from the same authority. Opaque non-provider handles
     * are rejected because their scope cannot be proved here.
     */
    private fun sameProviderScope(image: String, video: String): Boolean {
        if (image.startsWith("hea-private:") || video.startsWith("hea-private:")) {
            if (!image.startsWith("hea-private:") || !video.startsWith("hea-private:")) return false
            return image.substringBeforeLast(':') == video.substringBeforeLast(':')
        }
        val imageUri = runCatching { android.net.Uri.parse(image) }.getOrNull() ?: return false
        val videoUri = runCatching { android.net.Uri.parse(video) }.getOrNull() ?: return false
        return imageUri.scheme == "content" && videoUri.scheme == "content" &&
            imageUri.authority != null && imageUri.authority == videoUri.authority
    }
}
