package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hea.cli.fs.CachedPreview
import com.hea.cli.mobile.client.ClientStorageCapacity
import com.hea.cli.mobile.testhost.R
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Render only visible pages, with an independent read-only descriptor per page.
 * This avoids closing a renderer on the UI thread while a page is still being drawn. */
private suspend fun <T> readPdf(file: File, block: (PdfRenderer) -> T): T? = withContext(Dispatchers.IO) {
    try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use(block)
        }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
}

@Composable internal fun PdfPages(file: File, unavailable: @Composable () -> Unit) {
    val count by produceState<Int?>(null, file) {
        value = readPdf(file) { it.pageCount } ?: 0
    }
    val pages = count
    when {
        pages == null -> CircularProgressIndicator()
        pages < 1 -> unavailable()
        else -> BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = constraints.maxWidth.coerceIn(1, 1600)
            val scroll = rememberLazyListState()
            LazyColumn(Modifier.fillMaxSize(), state = scroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(pages, key = { it }) { pageNumber ->
                    var failed by remember(file, pageNumber, width) { mutableStateOf(false) }
                    val bitmap by produceState<Bitmap?>(null, file, pageNumber, width) {
                        value = readPdf(file) { document ->
                            document.openPage(pageNumber).use { page ->
                                val ratio = page.height.toDouble() / page.width.coerceAtLeast(1)
                                val w = minOf(width, (2400 / ratio).toInt()).coerceIn(1, 1600)
                                val h = (w * ratio).toInt().coerceIn(1, 2400)
                                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                                    eraseColor(android.graphics.Color.WHITE)
                                    page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                }
                            }
                        }
                        failed = value == null
                    }
                    val rendered = bitmap
                    when {
                        rendered != null -> Image(rendered.asImageBitmap(), "${pageNumber + 1} / $pages",
                            Modifier.fillMaxWidth().aspectRatio(rendered.width.toFloat() / rendered.height))
                        failed -> Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) { unavailable() }
                        else -> Box(Modifier.fillMaxWidth().aspectRatio(.71f).background(Color.White),
                            contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                }
            }
            Surface(Modifier.align(Alignment.BottomCenter).padding(12.dp), color = Color.Black.copy(.68f),
                contentColor = Color.White, shape = MaterialTheme.shapes.large) {
                val firstPage by remember { derivedStateOf { scroll.firstVisibleItemIndex + 1 } }
                Text("$firstPage / $pages", Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable internal fun ConfirmLocalRemoval(name: String, dismiss: () -> Unit, confirm: () -> Unit) {
    PaneDialog(dismiss) {
        Text(stringResource(R.string.mobile_preview_remove), style = MaterialTheme.typography.titleLarge)
        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(stringResource(R.string.mobile_preview_remove_note))
        TextButton(onClick = { dismiss(); confirm() }) {
            Text(stringResource(R.string.mobile_preview_remove), color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = dismiss) { Text(stringResource(R.string.mobile_cancel)) }
    }
}

@Composable internal fun PreviewCacheList(s: AppModel.State, model: AppModel) {
    var expanded by rememberSaveable(s.activeSession) { mutableStateOf(false) }
    var selected by remember(s.activeSession) { mutableStateOf<CachedPreview?>(null) }
    val entries = s.cachedPreviews
    if (entries.isEmpty()) return
    TextButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.mobile_preview_files), Modifier.weight(1f))
        Text(ClientStorageCapacity.format(entries.sumOf { it.bytes }))
    }
    if (expanded) PaneSheet({ expanded = false }, scrollable = false) {
        Text(stringResource(R.string.mobile_preview_files), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.mobile_preview_local), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(entries, key = { it.path.value }) { item ->
                ListItem(headlineContent = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Text(item.path.value, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(ClientStorageCapacity.format(item.bytes))
                    },
                    trailingContent = {
                        IconButton(onClick = { selected = item }, enabled = !s.busy && !s.cacheLoading) {
                            Icon(ImageVector.vectorResource(R.drawable.material_symbol_trash),
                                stringResource(R.string.mobile_preview_remove))
                        }
                    })
            }
        }
    }
    selected?.let { item ->
        ConfirmLocalRemoval(item.name, { selected = null }) { model.removeCachedPreview(item) }
    }
}
