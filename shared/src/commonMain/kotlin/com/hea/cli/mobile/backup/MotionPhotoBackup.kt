package com.hea.cli.mobile.backup

import com.hea.cli.mobile.media.MotionPhotoSource
import com.hea.cli.mobile.media.compositeRevision
import com.hea.cli.mobile.media.motionPhotoFileName
import com.hea.cli.mobile.task.MotionPhotoUpload

/** Collapse logical assets after platform validation, without changing the raw scan cursor. */
fun collapseMotionPhotoBackupItems(items: List<BackupItem>, pairs: List<MotionPhotoSource>): List<BackupItem> {
    val byImage = pairs.associateBy { it.image.content }
    val companions = pairs.mapNotNull { it.video?.content }.toSet()
    return items.mapNotNull { item ->
        if (item.source in companions) return@mapNotNull null
        val pair = byImage[item.source] ?: return@mapNotNull item
        item.copy(revision = pair.compositeRevision(), fileName = motionPhotoFileName(item.fileName),
            sizeBytes = null, motionPhoto = MotionPhotoUpload(pair))
    }
}
