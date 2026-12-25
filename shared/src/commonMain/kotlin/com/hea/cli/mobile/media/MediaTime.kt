package com.hea.cli.mobile.media

import com.hea.cli.protocol.filecenter.FileTime
import com.hea.cli.protocol.filecenter.FileTimeOrigin

/** Original source filesystem facts, independent of the selected album time. UTC milliseconds.
 * MediaStore DATE_ADDED is not filesystem birth time and must not be put in createdAt.
 */
data class SourceFileTimes(val createdAt: Long? = null, val modifiedAt: Long? = null) {
    init {
        require(createdAt == null || createdAt > 0)
        require(modifiedAt == null || modifiedAt > 0)
    }
}

/** Client-resolved media time shared by Android/iOS, photos/videos and backup/manual uploads.
 * capturedAt is the final album time (UTC milliseconds), including the original local-time fallback.
 * Never substitute a staging-file timestamp or the current upload time. Servers store this value as-is.
 * Normal media has a usable time. An incomplete provider record must not fabricate one.
 */
data class MediaTime(val capturedAt: Long, val origin: FileTimeOrigin) {
    init { require(capturedAt > 0) }

    fun toFileTime(): FileTime = FileTime(capturedAt, origin)

    companion object {
        fun fromSource(source: FileTime): MediaTime = MediaTime(source.epochMillis, source.origin)

        /** Platform adapters supply original local times in milliseconds, before export/staging. */
        fun resolve(capturedAt: Long?, landedAt: FileTime?): MediaTime {
            if (capturedAt != null && capturedAt > 0) return MediaTime(capturedAt, FileTimeOrigin.CAPTURED)
            return fromSource(requireNotNull(landedAt) { "media_source_time_missing" })
        }
    }
}

/** Android provider adapter. The shared MediaTime model owns capture-vs-local fallback.
 * DATE_TAKEN is milliseconds; DATE_ADDED and DATE_MODIFIED are seconds.
 * Preserve the original source file time before the library import time: DATE_MODIFIED, then DATE_ADDED.
 * Null describes an incomplete provider record; it must never fall back to the current time.
 */
fun selectMediaUploadTime(
    takenAtEpochMillis: Long?,
    addedEpochSeconds: Long?,
    modifiedEpochSeconds: Long?,
    useTakenAt: Boolean,
): FileTime? {
    fun seconds(value: Long?, origin: FileTimeOrigin): FileTime? =
        value?.takeIf { it > 0 && it <= Long.MAX_VALUE / 1_000 }?.let { FileTime(it * 1_000, origin) }
    val captured = takenAtEpochMillis?.takeIf { useTakenAt && it >= 1_000 }
    val local = seconds(modifiedEpochSeconds, FileTimeOrigin.FILE_MODIFIED)
        ?: seconds(addedEpochSeconds, FileTimeOrigin.MEDIA_ADDED)
    if (captured == null && local == null) return null
    return MediaTime.resolve(captured, local).toFileTime()
}
