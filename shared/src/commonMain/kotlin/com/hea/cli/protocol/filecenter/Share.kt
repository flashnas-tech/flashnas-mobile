package com.hea.cli.protocol.filecenter

import com.hea.cli.protocol.common.RemotePath

data class Share(
    val id: String,
    val targetPath: RemotePath? = null,
    val targetAlbumId: String? = null,
    val memberUserNames: List<String> = emptyList(),
)

data class CreateShare(
    val targetPath: RemotePath? = null,
    val targetAlbumId: String? = null,
    val memberUserNames: List<String> = emptyList(),
)
