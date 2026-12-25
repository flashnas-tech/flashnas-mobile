package com.hea.cli.mobile.backup

import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import com.hea.cli.mobile.fs.PhotoAccessState
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.protocol.common.*
import java.security.MessageDigest

/** Page contains verified remote membership only. Missing uploads block metadata completion. */
data class AndroidAlbumBackupPage(val item: AlbumBackupItem, val sourceCount: Int, val pendingUploads: Int)
class AndroidAlbumMetadataReader(private val photos: AndroidPhotoLibrary, private val catalog: BackupCatalog) {
    suspend fun read(policyId: String, albumId: String, albumName: String, page: PageRequest): Outcome<AndroidAlbumBackupPage> {
        if (photos.permissionState() !in setOf(PhotoAccessState.FULL, PhotoAccessState.LEGACY)) return Outcome.Failure(ProtocolFailure.PermissionDenied)
        return androidIo {
            require(page.perPage <= 1000)
            val media = photos.read { listMedia(albumId, page.page, page.perPage) }
            val ids = mutableListOf<String>(); var pending = 0
            for (local in media) {
                val mapping = when (val result = catalog.find(policyId, ContentRef(requireNotNull(local.sourceRef)))) {
                    is Outcome.Failure -> throw java.io.IOException("backup mapping unavailable")
                    is Outcome.Success -> result.value
                }
                if (mapping?.sourceRevision == local.sourceRevision && !mapping?.remoteFileId.isNullOrBlank()) ids += requireNotNull(mapping?.remoteFileId)
                else pending++
            }
            val digest = MessageDigest.getInstance("SHA-256")
            (listOf(albumId, albumName, page.page.toString()) + ids.sorted()).forEach { digest.update(("${it.length}:$it").toByteArray()) }
            val revision = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            AndroidAlbumBackupPage(AlbumBackupItem(albumId, albumName, mediaIds = ids, revision = revision), media.size, pending)
        }
    }
}
