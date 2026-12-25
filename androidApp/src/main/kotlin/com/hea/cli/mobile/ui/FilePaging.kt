package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.testhost.R

/** Cursor changes drive continuation; a failed request waits for explicit retry. */
@Composable
internal fun AutoListPaging(scope: Any?, cursor: Any?, busy: Boolean, failed: Boolean,
    nearEnd: () -> Boolean, next: () -> Unit) {
    val currentCursor by rememberUpdatedState(cursor)
    val blocked by rememberUpdatedState(busy || failed)
    val viewport by rememberUpdatedState(nearEnd)
    val load by rememberUpdatedState(next)
    LaunchedEffect(scope) {
        snapshotFlow { if(!blocked && viewport()) currentCursor else null }
            .collect { if(it != null) load() }
    }
}

@Composable
internal fun ListPagingFooter(busy: Boolean, failed: Boolean, retry: () -> Unit) {
    if(!busy && !failed) return
    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        if(busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else TextButton(onClick = retry) { Text(stringResource(R.string.mobile_retry)) }
    }
}

/** Observe native viewport state, leaving page fetching and cache merging to the model/FS. */
@Composable
internal fun AutoFilePaging(state: AppModel.State, nearEnd: () -> Boolean, model: AppModel) {
    val current by rememberUpdatedState(state)
    val viewport by rememberUpdatedState(nearEnd)
    LaunchedEffect(model, state.activeSession, state.fileNavigation?.identity, state.directory,
        state.fileListOptions(), state.documentsOnly) {
        snapshotFlow {
            val s = current
            if (viewport() && !s.busy && !s.filesLoading && !s.fileLoadFailed && s.fileMore && s.filePage > 0)
                s else null
        }.collect { page -> if (page != null) model.requestFilePage(page, retry = false) }
    }
}

@Composable
internal fun AutoGalleryPaging(s: AppModel.State, albums: Boolean, nearEnd: () -> Boolean, model: AppModel) {
    val current by rememberUpdatedState(s)
    val viewport by rememberUpdatedState(nearEnd)
    LaunchedEffect(model, s.account?.scope, albums, s.album?.id, s.mediaFilter) {
        snapshotFlow {
            val state = current
            val page = if(albums) state.albumPage else state.mediaPage
            val more = if(albums) state.albumMore else state.mediaMore
            val loading = if(albums) state.albumsLoading else state.mediaLoading
            val failed = if(albums) state.albumsLoadFailed else state.mediaLoadFailed
            if(viewport() && page > 0 && more && !loading && !failed && !state.busy) page else null
        }.collect { page -> if(page != null) {
            if(albums) model.albums(true) else model.media(current.album, true)
        } }
    }
}

@Composable
internal fun GalleryPagingFooter(s: AppModel.State, albums: Boolean, model: AppModel) {
    val loading = if(albums) s.albumsLoading else s.mediaLoading
    val appending = if(albums) s.albumsAppending else s.mediaAppending
    val failed = if(albums) s.albumsLoadFailed else s.mediaLoadFailed
    if (loading && !appending && LocalPagePull.current != null) return
    if (!loading && !failed) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        when {
            loading -> {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.mobile_loading_data), style = MaterialTheme.typography.bodySmall)
            }
            failed -> {
                Text(stringResource(R.string.mobile_page_failed), style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !s.busy, onClick = {
                    if(albums) model.albums(s.albumsAppending) else model.media(s.album, s.mediaAppending)
                }) { Text(stringResource(R.string.mobile_retry)) }
            }
        }
    }
}

@Composable
internal fun FilePagingFooter(s: AppModel.State, model: AppModel) {
    if (!s.filesLoading && !s.fileLoadFailed && !s.missingOfflinePage) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        when {
            s.missingOfflinePage -> Text(stringResource(R.string.mobile_no_offline_content),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            s.filesLoading -> {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.mobile_loading_data), style = MaterialTheme.typography.bodySmall)
            }
            s.fileLoadFailed -> {
                Text(stringResource(if (s.offlineBrowsing) R.string.mobile_no_offline_content else R.string.mobile_page_failed), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f, fill = false))
                TextButton(onClick = { model.requestFilePage(s, retry = true) }, enabled = !s.busy) {
                    Text(stringResource(R.string.mobile_retry))
                }
            }

        }
    }
}
