package com.hea.cli.mobile.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.hea.cli.common.session.AccountSession
import com.hea.cli.fs.FsNode

@Composable internal fun TinyThumbnail(node: FsNode, model: AppModel, session: AccountSession?,
                                       localFileSource: Boolean, refreshCompleted: Long, rank: Int) {
    if (session == null) return
    key(session, node.id, node.path, node.revision, node.sizeBytes, node.modifiedAt) {
        val initial = remember { model.cachedThumbnail(node, tiny = true, session = session)
            ?: model.cachedThumbnail(node, session = session) }
        val small by produceState(initial, localFileSource, refreshCompleted) {
            val loaded = model.thumbnail(node, session, tiny = true, rank = rank) as? ThumbnailResult.Ready
            if (model.state.value.activeSession == session) value = loaded?.bitmap ?: value
        }
        small?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}
