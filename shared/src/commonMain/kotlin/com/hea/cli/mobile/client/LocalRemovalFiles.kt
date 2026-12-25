package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.task.*

/** A task reference is not a backup. Only a successful publication covers a staged file.
 * A cancelled task may still contain the only copy, so examine the files independently. */
internal class LocalRemovalFiles(private val scope: AccountScope) {
    private val published = mutableSetOf<String>()
    private val unfinished = mutableSetOf<RemovalTask>()
    private val names = mutableMapOf<String, String>()
    val pending: Set<RemovalTask> get() = unfinished.toSet()
    fun stagedName(id: String): String? = names[id]
    fun needsCopy(id: String): Boolean = id !in published

    fun accept(row: TaskRecord) {
        require(row.ref.scope == scope && row.request.scope == scope)
        val payload = row.request.payload
        val kind = when (payload) {
            is TaskPayload.Download, is TaskPayload.RemoteDownload -> return
            is TaskPayload.AlbumMetadataBackup -> RemovalTaskKind.ALBUM
            is TaskPayload.Upload -> RemovalTaskKind.UPLOAD
            is TaskPayload.Backup -> RemovalTaskKind.BACKUP
        }
        val sources = mutableListOf<String>()
        val motion = when (payload) {
            is TaskPayload.Upload -> {
                names[payload.source.id] = payload.fileName
                sources += payload.source.id
                payload.motionPhoto
            }
            is TaskPayload.Backup -> {
                names[payload.source.id] = payload.fileName
                sources += payload.source.id
                payload.motionPhoto
            }
            else -> null
        }
        // The merged motion-photo artifact is derived. Protect both source parts.
        motion?.source?.video?.let { sources += it.content.id }
        when (row.state) {
            TaskState.SUCCEEDED -> {
                published += sources
                motion?.mergedArtifact?.let { published += it.id }
            }
            TaskState.CANCELLED -> Unit
            else -> unfinished += RemovalTask(row.ref, row.revision, row.state, kind, sources,
                payload !is TaskPayload.AlbumMetadataBackup || payload.sourceRevision == "rescan")
        }
    }

    fun atRisk(staged: Sequence<String>, privateSyncFiles: Boolean): Boolean =
        unfinished.isNotEmpty() || privateSyncFiles || staged.any(::needsCopy)
}
