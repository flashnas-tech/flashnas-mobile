package com.hea.cli.mobile.backup

import android.content.Context
import android.database.Cursor
import android.provider.DocumentsContract
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import com.hea.cli.mobile.fs.PhotoAccessState
import com.hea.cli.mobile.storage.AndroidDocumentGrants
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.protocol.common.*
import com.hea.cli.protocol.filecenter.FileTime
import com.hea.cli.protocol.filecenter.FileTimeOrigin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.UUID

/** Cursor traversal retains only one bounded page and the current directory ancestry. */
class AndroidBackupSourceReader(
    context: Context,
    private val photos: AndroidPhotoLibrary,
    private val grants: AndroidDocumentGrants,
    private val motionSources: com.hea.cli.mobile.media.AndroidMotionPhotoSources? = null,
    private val logger: com.hea.cli.common.logging.Logger? = null,
) : BackupSourceReader {
    override fun hasCompleteVisibility() = photos.permissionState() in setOf(PhotoAccessState.FULL, PhotoAccessState.LEGACY)
    private val cursors = mutableMapOf<String, Long>()
    private val resolver = context.applicationContext.contentResolver
    override suspend fun scan(source: BackupSource, page: PageRequest): Outcome<BackupScanPage> =
        com.hea.cli.common.logging.businessOutcome(logger, "backup.source", mapOf("page" to page.page.toString())) { scanPage(source, page, it) }
    private suspend fun scanPage(source: BackupSource, page: PageRequest, trace: com.hea.cli.common.logging.BusinessDiagnostics): Outcome<BackupScanPage> {
        trace.stage("permission")
        // Android 14's user-selected grant is a valid, intentionally bounded
        // backup scope. Treat it like any other visible MediaStore grant; the
        // scanner applies the same permission-aware collection filters.
        if (source is BackupSource.MediaAlbum && photos.permissionState() == PhotoAccessState.DENIED)
            return Outcome.Failure(ProtocolFailure.PermissionDenied)
        return androidIo {
            require(page.perPage in 1..1000)
            when (source) {
                is BackupSource.MediaAlbum -> {
                    trace.stage("media_read")
                    val after = if(page.page == 1) -1L else cursors[source.albumId] ?: throw IOException("backup_cursor_missing")
                    val raw = photos.read { listMedia(source.albumId, page.page, page.perPage, afterId=after) }
                    trace.stage("motion_resolve")
                    val pairs = when (val resolved = motionSources?.resolve(source.albumId, raw) ?: Outcome.Success(emptyList())) {
                        is Outcome.Success -> resolved.value
                        is Outcome.Failure -> when (resolved.reason) {
                            ProtocolFailure.PermissionDenied -> throw SecurityException("motion source permission revoked")
                            else -> throw IOException("motion inventory unavailable")
                        }
                    }
                    trace.stage("metadata")
                    val items = raw.map {
                        BackupItem(ContentRef(requireNotNull(it.sourceRef)), requireNotNull(it.sourceRevision), it.name, it.sizeBytes,
                            relativeDirectory = it.backupDirectory ?: throw IOException("media_directory_unavailable"),
                            sourceTime = it.uploadTime, sourceFileTimes = it.sourceFileTimes)
                    }
                    val collapsed = collapseMotionPhotoBackupItems(items, pairs)
                    // A failed directory/metadata read must retry this page, not skip its assets.
                    raw.lastOrNull()?.sourceRef?.let { cursors[source.albumId] = android.net.Uri.parse(it).lastPathSegment!!.toLong() }
                    if(raw.size < page.perPage) cursors.remove(source.albumId)
                    trace.event("read", mapOf("count" to collapsed.size.toString(), "rawCount" to raw.size.toString(), "pairs" to pairs.size.toString()))
                    BackupScanPage(collapsed, nextPage(page, raw.size))
                }
                is BackupSource.Directory -> scanDirectory(source, page).let { BackupScanPage(it.items, nextPage(page, it.items.size)) }
                is BackupSource.AlbumMetadata -> throw IllegalArgumentException("use the paged album metadata reader")
            }
        }
    }
    private fun nextPage(page: PageRequest, rawCount: Int): PageRequest? =
        if (rawCount < page.perPage) null else PageRequest(Math.addExact(page.page, 1), page.perPage)

    private data class Frame(val id: String, val path: List<String>, val cursor: Cursor)
    private suspend fun scanDirectory(source: BackupSource.Directory, page: PageRequest): Page<BackupItem> {
        val tree = grants.resolve(source.grantId) ?: throw SecurityException("backup grant revoked")
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        fun open(id: String, path: List<String>): Frame = Frame(id, path,
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null,
                "${DocumentsContract.Document.COLUMN_DOCUMENT_ID} ASC") ?: throw IOException("provider returned no cursor"))
        val stack = ArrayDeque<Frame>()
        stack.addLast(open(DocumentsContract.getTreeDocumentId(tree), emptyList()))
        val offset = (page.page.toLong() - 1) * page.perPage
        var index = 0L
        val result = ArrayList<BackupItem>(page.perPage)
        val scanNonce = UUID.randomUUID().toString()
        try {
            while (stack.isNotEmpty() && result.size < page.perPage) {
                currentCoroutineContext().ensureActive()
                val frame = stack.last()
                val cursor = frame.cursor
                if (!cursor.moveToNext()) { stack.removeLast().cursor.close(); continue }
                val id = cursor.getString(0) ?: throw IOException("provider missing document id")
                val name = cursor.getString(1) ?: throw IOException("provider missing display name")
                require(name.isNotBlank() && name !in setOf(".", "..") && '/' !in name && '\\' !in name && '\u0000' !in name)
                if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (stack.any { it.id == id }) throw IOException("provider directory cycle")
                    if (stack.size >= 256) throw IOException("provider directory depth exceeds supported limit")
                    stack.addLast(open(id, frame.path + name))
                } else if (index++ >= offset) {
                    val size = if (cursor.isNull(3)) null else cursor.getLong(3).takeIf { it >= 0 }
                    val modified = if (cursor.isNull(4)) null else cursor.getLong(4).takeIf { it > 0 }
                    // Unknown provider revision must not accidentally skip changed source bytes.
                    val revision = modified?.let { "$it:$size" } ?: "unverified:$scanNonce:$id"
                    result.add(BackupItem(ContentRef(DocumentsContract.buildDocumentUriUsingTree(tree, id).toString()), revision,
                        name, size, relativeDirectory = frame.path,
                        sourceTime = modified?.let { FileTime(it, FileTimeOrigin.FILE_MODIFIED) },
                        sourceFileTimes = com.hea.cli.mobile.media.SourceFileTimes(modifiedAt = modified)))
                }
            }
        } finally { stack.forEach { it.cursor.close() } }
        return Page(result, page.page, page.perPage)
    }
}
