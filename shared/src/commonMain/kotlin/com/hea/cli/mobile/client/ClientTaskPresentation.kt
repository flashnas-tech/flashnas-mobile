package com.hea.cli.mobile.client

import com.hea.cli.mobile.task.*

/** Common filter vocabulary; native views only choose localized labels. */
object ClientTaskPresentation {
    fun isHistory(state: String): Boolean = when (state) {
        "SUCCEEDED", "FAILED", "CANCELLED" -> true
        else -> false
    }
    fun actions(state: String): List<String> = when(state.uppercase()) {
        "SUCCEEDED", "FINISHED", "CANCELLED" -> emptyList()
        "PAUSED", "WAITING_PERMISSION", "WAITING_AUTHENTICATION", "AUTHENTICATION" -> listOf("resume","cancel")
        "FAILED" -> listOf("retry","cancel")
        "ORPHANED", "RECONCILIATION_REQUIRED" -> listOf("cancel")
        else -> listOf("pause","cancel")
    }
    fun amount(state:String, completed:Long?, total:Long?, archive:Boolean = false):String? {
        if(completed==null && total==null)return null
        if(state.uppercase() in setOf("SUCCEEDED","FINISHED"))return ClientStorageCapacity.format(total ?: completed ?: 0)
        if(archive && total==null && completed!=null)return ClientStorageCapacity.format(completed)
        return "${completed?.let(ClientStorageCapacity::format) ?: "—"} / ${total?.let(ClientStorageCapacity::format) ?: "—"}"
    }
    fun kind(record: TaskRecord): String = when (record.request.payload) {
        is TaskPayload.Upload -> "upload"
        is TaskPayload.Download, is TaskPayload.RemoteDownload -> "download"
        is TaskPayload.Backup, is TaskPayload.AlbumMetadataBackup -> "backup"
    }
    fun filtered(records: List<TaskRecord>, kind: String, filter: String): List<TaskRecord> =
        records.filter { (kind == "all" || this.kind(it) == kind) && matches(it.state.name, filter) }
    fun bulkActions(records: List<TaskRecord>): Set<String> = records.flatMap { actions(it.state.name) }.toSet()
    fun matches(state: String, filter: String): Boolean {
        val normalized=state.uppercase()
        val finished=normalized in setOf("SUCCEEDED", "FINISHED")
        val failed=normalized=="FAILED"
        val cancelled=normalized=="CANCELLED"
        return when(filter) {
            "active" -> !finished && !failed && !cancelled
            "finished" -> finished
            "failed" -> failed
            "cancelled" -> cancelled
            else -> true
        }
    }
}
