package com.hea.cli.protocol.filecenter

/**
 * Metadata for a Motion Photo/Live Photo payload stored as one remote file.
 *
 * GIF is an ordinary image and must not use this model. The remote service sees
 * one JPEG/HEIC file whose motion video is embedded in the payload.
 */
enum class MotionPhotoImageFormat { JPEG, HEIC }

data class MotionPhotoMetadata(
    val imageFormat: MotionPhotoImageFormat,
    val imageMimeType: String,
    val videoMimeType: String,
    val imageSizeBytes: Long? = null,
    val videoSizeBytes: Long? = null,
    val mergedSizeBytes: Long? = null,
    val profileVersion: Int = 1,
    /** Absolute offset in the merged file; image length is not an offset (HEIC mpvd header). */
    val videoOffsetBytes: Long? = null,
) {
    init {
        require(imageMimeType == "image/jpeg" || imageMimeType == "image/jpg" || imageMimeType == "image/heic" || imageMimeType == "image/heif")
        require(videoMimeType == "video/mp4" || videoMimeType == "video/quicktime")
        require(imageSizeBytes == null || imageSizeBytes >= 0)
        require(videoSizeBytes == null || videoSizeBytes >= 0)
        require(mergedSizeBytes == null || mergedSizeBytes >= 0)
        require(profileVersion > 0)
        require(videoOffsetBytes == null || videoOffsetBytes > 0)
        if (videoOffsetBytes != null && videoSizeBytes != null && mergedSizeBytes != null)
            require(videoOffsetBytes <= mergedSizeBytes && videoSizeBytes <= mergedSizeBytes - videoOffsetBytes)
        when (imageFormat) {
            MotionPhotoImageFormat.JPEG -> require(imageMimeType == "image/jpeg" || imageMimeType == "image/jpg")
            MotionPhotoImageFormat.HEIC -> require(imageMimeType == "image/heic" || imageMimeType == "image/heif")
        }
    }
}
