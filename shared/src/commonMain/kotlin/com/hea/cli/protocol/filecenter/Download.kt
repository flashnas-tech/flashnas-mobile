package com.hea.cli.protocol.filecenter

import com.hea.cli.protocol.common.RemotePath

enum class DownloadTaskStatus { WAITING, STARTING, RUNNING, STOPPING, STOPPED, SUCCEEDED, FAILED, UNKNOWN }

data class RemoteDownloadTask(
    val id: String,
    val sourceUrl: String,
    val fileName: String,
    val destination: RemotePath,
    val totalBytes: Long? = null,
    val completedBytes: Long = 0,
    val bytesPerSecond: Long? = null,
    val status: DownloadTaskStatus,
)

data class AddRemoteDownload(
    val url: String,
    val fileName: String? = null,
    val destination: RemotePath? = null,
)
