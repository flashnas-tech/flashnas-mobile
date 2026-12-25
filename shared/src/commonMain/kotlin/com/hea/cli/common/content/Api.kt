package com.hea.cli.common.content

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.Page
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.filecenter.Album
import com.hea.cli.protocol.filecenter.AlbumMediaQuery
import com.hea.cli.protocol.filecenter.AlbumQuery
import com.hea.cli.protocol.filecenter.FileEntry
import com.hea.cli.protocol.filecenter.ListFiles
import com.hea.cli.protocol.filecenter.MediaItem

/** All queries are scoped, including public content visible to this logged-in user.
 * Cache keys include the complete query (page, filter, sort); a miss is not an empty page.
 */
interface ContentCache {
    val scope: AccountScope
    suspend fun directory(query: ListFiles): Outcome<ContentSnapshot<Page<FileEntry>>?>
    suspend fun saveDirectory(query: ListFiles, snapshot: ContentSnapshot<Page<FileEntry>>): Outcome<Unit>
    suspend fun albums(query: AlbumQuery): Outcome<ContentSnapshot<Page<Album>>?>
    suspend fun saveAlbums(query: AlbumQuery, snapshot: ContentSnapshot<Page<Album>>): Outcome<Unit>
    suspend fun media(query: AlbumMediaQuery): Outcome<ContentSnapshot<Page<MediaItem>>?>
    suspend fun saveMedia(query: AlbumMediaQuery, snapshot: ContentSnapshot<Page<MediaItem>>): Outcome<Unit>
    suspend fun invalidateDirectory(path: RemotePath): Outcome<Unit>
    suspend fun invalidateAlbum(albumId: String): Outcome<Unit>
}

interface ContentRepository {
    val scope: AccountScope
    /** Local fallback applies to connectivity failure only, never permission/auth failures. */
    suspend fun directory(query: ListFiles, policy: ReadPolicy): Outcome<ContentSnapshot<Page<FileEntry>>>
    suspend fun albums(query: AlbumQuery, policy: ReadPolicy): Outcome<ContentSnapshot<Page<Album>>>
    suspend fun media(query: AlbumMediaQuery, policy: ReadPolicy): Outcome<ContentSnapshot<Page<MediaItem>>>
}

interface OfflineCatalog {
    val scope: AccountScope
    suspend fun find(path: RemotePath): Outcome<OfflineFile?>
    /** Publish only complete verified bytes; scope mismatch must be rejected. */
    suspend fun save(file: OfflineFile): Outcome<Unit>
    suspend fun remove(path: RemotePath): Outcome<Unit>
    suspend fun capabilities(path: RemotePath): Outcome<Set<OfflineCapability>>
}
