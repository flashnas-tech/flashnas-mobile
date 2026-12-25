package com.hea.cli.protocol.filecenter

import com.hea.cli.protocol.common.BinarySink
import com.hea.cli.protocol.common.BinarySource
import com.hea.cli.protocol.common.OperationReceipt
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.Page
import com.hea.cli.protocol.common.PageRequest
import com.hea.cli.protocol.common.RemotePath
import com.hea.cli.protocol.common.TransferProgress

/** Module entry point; consumers may depend on an individual capability below. */
interface FileCenterApi {
    val files: FileProtocol
    val albums: AlbumProtocol
    val shares: ShareProtocol
    val search: SearchProtocol
    val transfers: FileTransferProtocol
    val remoteDownloads: RemoteDownloadProtocol
}

interface FileProtocol {
    suspend fun list(request: ListFiles): Outcome<Page<FileEntry>>
    suspend fun stat(path: RemotePath): Outcome<FileEntry>
    suspend fun statDetails(path: RemotePath): Outcome<FileEntry>
    suspend fun createDirectory(path: RemotePath, recursive: Boolean = false): Outcome<OperationReceipt>
    suspend fun move(request: MoveFiles): Outcome<OperationReceipt>
    suspend fun rename(request: RenameFile): Outcome<OperationReceipt>
    suspend fun remove(request: RemoveFiles): Outcome<OperationReceipt>
    suspend fun listTrash(request: ListFiles): Outcome<Page<FileEntry>>
    suspend fun restore(request: RestoreFiles): Outcome<OperationReceipt>
    suspend fun clearTrash(publicSpace: Boolean = false): Outcome<OperationReceipt>
    suspend fun addFavorite(path: RemotePath): Outcome<OperationReceipt>
    suspend fun removeFavorites(paths: List<RemotePath>): Outcome<OperationReceipt>
}

interface AlbumProtocol {
    suspend fun list(query: AlbumQuery): Outcome<Page<Album>>
    suspend fun get(albumId: String): Outcome<AlbumDetails>
    suspend fun listMedia(query: AlbumMediaQuery): Outcome<Page<MediaItem>>
    suspend fun create(request: CreateAlbum): Outcome<AlbumDetails>
    suspend fun update(request: UpdateAlbum): Outcome<OperationReceipt>
    suspend fun remove(albumIds: List<String>): Outcome<OperationReceipt>
    suspend fun moveToPublic(albumIds: List<String>): Outcome<OperationReceipt>
    suspend fun addMedia(request: AlbumMediaChange): Outcome<OperationReceipt>
    suspend fun removeMedia(request: AlbumMediaChange): Outcome<OperationReceipt>
    suspend fun rescan(): Outcome<OperationReceipt>
}

interface ShareProtocol {
    suspend fun create(request: CreateShare): Outcome<Share>
    suspend fun updateMembers(shareId: String, memberUserNames: List<String>): Outcome<Share>
    suspend fun cancel(shareId: String): Outcome<OperationReceipt>
}

interface SearchProtocol {
    suspend fun search(query: SearchQuery): Outcome<SearchResult>
    suspend fun searchMedia(query: MediaSearchQuery): Outcome<Page<MediaItem>>
}

interface FileTransferProtocol {
    /** Probes the destination before reading any local bytes; complete matches may be skipped. */
    suspend fun probeUpload(request: UploadRequest): Outcome<UploadProbe>
    /** Creates or resumes a server-side upload session after the probe. */
    suspend fun prepareUpload(request: UploadRequest): Outcome<UploadSession>
    suspend fun upload(
        session: UploadSession,
        source: BinarySource,
        checkpoint: UploadCheckpoint? = null,
        onProgress: (TransferProgress) -> Unit = {},
    ): Outcome<UploadResult>
    /** Creates a server-side snapshot. Directory sources are packed as ZIP. */
    suspend fun prepareDownload(request: DownloadRequest): Outcome<DownloadSession>
    suspend fun download(
        session: DownloadSession,
        sink: BinarySink,
        checkpoint: DownloadCheckpoint? = null,
        onProgress: (TransferProgress) -> Unit = {},
    ): Outcome<DownloadResult>
}

/** These tasks run on the NAS. Mobile upload/download queue ownership is separate. */
interface RemoteDownloadProtocol {
    suspend fun list(page: PageRequest = PageRequest()): Outcome<Page<RemoteDownloadTask>>
    suspend fun add(request: AddRemoteDownload): Outcome<OperationReceipt>
    suspend fun start(taskIds: List<String>): Outcome<OperationReceipt>
    suspend fun stop(taskIds: List<String>): Outcome<OperationReceipt>
    suspend fun remove(taskIds: List<String>, deleteFiles: Boolean = false): Outcome<OperationReceipt>
}
