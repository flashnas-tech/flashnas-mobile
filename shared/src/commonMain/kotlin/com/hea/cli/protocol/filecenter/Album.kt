package com.hea.cli.protocol.filecenter

import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.SortDirection

data class Album(
    val id: String,
    val name: String,
    val path: RemotePath? = null,
    val ownerId: String? = null,
    val itemCount: Long? = null,
    val coverPath: RemotePath? = null,
    val description: String? = null,
    val type: Int? = null,
)

data class MediaItem(
    val id: String,
    val file: FileEntry? = null,
    val mimeType: String? = null,
    val takenAt: String? = null,
    val durationMillis: Long? = null,
)

data class AlbumQuery(
    val publicSpace: Boolean = false,
    val albumType: Int? = null,
    val condition: Int? = null,
    val creators: List<String> = emptyList(),
    val sortBy: String? = null,
    val direction: SortDirection = SortDirection.DESCENDING,
    val page: PageRequest = PageRequest(),
)

data class AlbumMediaQuery(
    val albumId: String,
    val page: PageRequest = PageRequest(),
    val sortBy: String? = null,
    val direction: SortDirection = SortDirection.DESCENDING,
)

data class CreateAlbum(val name: String, val publicSpace: Boolean = false)

data class UpdateAlbum(
    val albumId: String,
    val name: String? = null,
    val description: String? = null,
    val coverPath: RemotePath? = null,
    val coverData: String? = null,
)

data class AlbumMediaChange(
    val albumId: String,
    val mediaIds: List<String> = emptyList(),
    val filePaths: List<RemotePath> = emptyList(),
)

data class AlbumDetails(val album: Album, val shares: List<Share> = emptyList())
