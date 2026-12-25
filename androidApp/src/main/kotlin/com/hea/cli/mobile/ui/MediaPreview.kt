package com.hea.cli.mobile.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import kotlinx.coroutines.launch
import com.hea.cli.mobile.testhost.R
import com.hea.cli.fs.PreviewFiles
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Preview(s: AppModel.State, model: AppModel, more: () -> Unit, close: () -> Unit = model::closePreview, location: FileLocationPresentation, move: (Int) -> Unit = model::movePreview) {
    val node = s.preview ?: return
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val visual = node.mimeType?.startsWith("image/") == true || node.mimeType?.startsWith("video/") == true
    val cacheMode = s.localFileSource
    val automatic = PreviewFiles.automatic(node.name, node.mimeType.orEmpty())
    var details by rememberSaveable(s.activeSession, node.path.value) { mutableStateOf(false) }
    var remove by rememberSaveable(s.activeSession, node.path.value) { mutableStateOf(false) }
    val documentAction: @Composable () -> Unit = {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(ImageVector.vectorResource(R.drawable.material_symbol_doc), null, Modifier.size(52.dp), tint = Color.White)
            Text(node.name, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (s.previewDocument != null) {
                Text(stringResource(if (PreviewFiles.isPdf(node.name, node.mimeType.orEmpty()))
                    R.string.mobile_preview_missing else R.string.mobile_preview_ready),
                    style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                Button(onClick = { model.exportPreview(false, open = true) }, enabled = !s.busy) {
                    Text(stringResource(R.string.mobile_preview_open))
                }
            } else if (s.busy) {
                if (automatic && !cacheMode) key(node.path.value) { DelayedWaitMark(com.hea.cli.mobile.client.WaitScene.ORIGINAL) }
                CircularProgressIndicator()
            }
            else {
                Text(stringResource(if (cacheMode) R.string.mobile_no_offline_content else R.string.mobile_preview_unavailable), color = Color.White)
                if (!cacheMode) Button(onClick = model::reloadVisiblePreview) { Text(stringResource(R.string.mobile_retry)) }
            }
        }
    }
    var loadedMode by remember(s.activeSession, node.path) { mutableStateOf(cacheMode) }
    LaunchedEffect(cacheMode, s.busy) {
        if ((visual || automatic) && !s.busy && cacheMode != loadedMode) {
            loadedMode = cacheMode
            model.reloadVisiblePreview()
        }
    }
    val missingVideo = cacheMode && node.mimeType?.startsWith("video/") == true && !s.previewOffline
    val cachedTitle: @Composable () -> Unit = {
        if (visual && cacheMode) Text(stringResource(R.string.mobile_gallery_offline_cache), style = MaterialTheme.typography.labelMedium)
    }
    val orientation = rememberMediaOrientationState(enabled = visual)
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var controls by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(landscape) { if (landscape && visual) { fullscreen = true; controls = true } }
    fun exitFullscreen() { fullscreen = false; controls = true; orientation.automatic() }
    LaunchedEffect(node.id) { controls = true }
    val index = s.wallPosition?.index ?: s.previewItems.indexOfFirst { it.id == node.id }
    val itemCount = s.wallPosition?.total ?: s.previewItems.size
    var scale by remember(node.id) { mutableFloatStateOf(1f) }
    var offsetX by remember(node.id) { mutableFloatStateOf(0f) }
    var offsetY by remember(node.id) { mutableFloatStateOf(0f) }
    val mediaContent: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
                    when {
                        missingVideo && !s.busy -> {
                            s.previewImage?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                            key(s.activeSession, node.path) {
                                val notices = remember { SnackbarHostState() }
                                val scope = rememberCoroutineScope()
                                val message = stringResource(R.string.mobile_offline_video_connect)
                                FilledIconButton(
                                    onClick = {
                                        if (notices.currentSnackbarData == null) scope.launch { notices.showSnackbar(message) }
                                    },
                                    modifier = Modifier.size(48.dp),
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = Color.Black.copy(alpha = .6f), contentColor = Color.White)
                                ) {
                                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_play),
                                        stringResource(androidx.media3.ui.R.string.exo_controls_play_description))
                                }
                                SnackbarHost(notices, Modifier.align(Alignment.BottomCenter)
                                    .padding(bottom = if (fullscreen && controls) 56.dp else 0.dp))
                            }
                        }
                        s.previewHtml != null -> DocumentPreview(s.previewHtml)
                        s.player != null -> PlaybackSurface(s.player, Modifier.fillMaxSize(), retry = { model.preview(node, s.previewOrigin) })
                        s.previewDocument != null && PreviewFiles.isPdf(node.name, node.mimeType.orEmpty()) ->
                            key(s.previewDocument) { PdfPages(s.previewDocument, documentAction) }
                        automatic -> documentAction()
                        s.previewImage != null -> Image(s.previewImage.asImageBitmap(), node.name, Modifier.fillMaxSize().semantics {
                            onClick { if (fullscreen) controls = !controls else { fullscreen = true; controls = true }; true }
                        }.pointerInput(node.id, s.busy, fullscreen) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var travel = Offset.Zero
                                var transformed = scale > 1f
                                var cancelled = false
                                var moved = false
                                var multiple = false
                                do {
                                    val event = awaitPointerEvent()
                                    if(event.changes.any { it.isConsumed }) { cancelled = true; break }
                                    if (event.changes.size > 1) multiple = true
                                    if (event.changes.any { (it.position - it.previousPosition).getDistance() > 0f }) {
                                        travel += event.calculatePan()
                                        if (travel.getDistance() > viewConfiguration.touchSlop) moved = true
                                    }
                                    val change = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    if(change != 1f || scale > 1f) {
                                        transformed = true
                                        scale = (scale * change).coerceIn(1f, 4f)
                                        val fit = minOf(size.width.toFloat() / s.previewImage.width, size.height.toFloat() / s.previewImage.height)
                                        val boundX = ((s.previewImage.width * fit * scale - size.width) / 2f).coerceAtLeast(0f)
                                        val boundY = ((s.previewImage.height * fit * scale - size.height) / 2f).coerceAtLeast(0f)
                                        offsetX = if(scale == 1f) 0f else (offsetX + pan.x).coerceIn(-boundX, boundX)
                                        offsetY = if(scale == 1f) 0f else (offsetY + pan.y).coerceIn(-boundY, boundY)
                                        event.changes.filter { it.positionChanged() }.forEach { it.consume() }
                                    } else {
                                        if(kotlin.math.abs(travel.x) > viewConfiguration.touchSlop && kotlin.math.abs(travel.x) > kotlin.math.abs(travel.y) * 1.3f)
                                            event.changes.filter { it.positionChanged() }.forEach { it.consume() }
                                    }
                                } while(event.changes.any { it.pressed })
                                if(!cancelled && !transformed && kotlin.math.abs(travel.x) > 55.dp.toPx() && kotlin.math.abs(travel.x) > kotlin.math.abs(travel.y) * 1.3f)
                                    if (!s.busy) move(if(travel.x < 0) 1 else -1)
                                if (!cancelled && !multiple && !moved) {
                                    if (fullscreen) controls = !controls else { fullscreen = true; controls = true }
                                }
                            }
                        }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = offsetX; translationY = offsetY }, contentScale = ContentScale.Fit)
                        s.busy || s.previewImageLoading && !s.localFileSource -> CircularProgressIndicator()
                        else -> Text(stringResource(if (s.localFileSource && node.mimeType?.startsWith("image/") == true)
                            R.string.mobile_no_offline_content else R.string.mobile_preview_unavailable), color = Color.White, modifier = Modifier.padding(16.dp))
                    }
        }
    }
    if (fullscreen) {
        val pane = LocalDialogPane.current
        val folded = LocalHasFold.current
        val density = LocalDensity.current
        Dialog(onDismissRequest = ::exitFullscreen, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            ImmersiveMediaWindow()
            val bounds = if (!folded) Modifier.fillMaxSize() else Modifier
                .offset { IntOffset(pane.left, pane.top) }
                .size(with(density) { pane.width.coerceAtLeast(1).toDp() }, with(density) { pane.height.coerceAtLeast(1).toDp() })
            Box(Modifier.fillMaxSize().background(Color.Black)) {
              Box(bounds) {
                mediaContent()
                if (controls) CompositionLocalProvider(LocalContentColor provides Color.White) {
                    Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = .55f))
                        .windowInsetsPadding(WindowInsets.displayCutout).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = ::exitFullscreen) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_back), stringResource(R.string.mobile_back)) }
                        Column(Modifier.weight(1f)) {
                            Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            cachedTitle()
                        }
                        MediaOrientationButton(orientation)
                    }
                    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = .55f))
                        .windowInsetsPadding(WindowInsets.displayCutout).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        IconButton(onClick = { move(-1) }, enabled = !s.busy && index > 0) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_previous), stringResource(R.string.mobile_previous)) }
                        Text("${index + 1} / ${itemCount}${if(s.previewMore) "+" else ""}", style = MaterialTheme.typography.bodySmall)
                        if (node.mimeType?.startsWith("image/") == true) TextButton(onClick = model::originalPreview, enabled = !s.busy && !s.previewOriginal && (!s.localFileSource || s.previewOffline),
                            colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) { Text(stringResource(R.string.mobile_original_image)) }
                        IconButton(onClick = { move(1) }, enabled = !s.busy && index >= 0 && (index + 1 < itemCount || s.previewMore)) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_next), stringResource(R.string.mobile_next)) }
                    }
                }
            }
        }
      }
    } else
        Surface(Modifier.fillMaxSize()) { Column {
            TopAppBar(expandedHeight = 57.dp, windowInsets = WindowInsets(0, 0, 0, 0), title = {
                Column {
                    Text(node.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    cachedTitle()
                }
            }, navigationIcon = { IconButton(onClick = close) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_back), stringResource(R.string.mobile_back)) } },
                actions = { IconButton(onClick = { details = true }) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_info), stringResource(R.string.mobile_preview_info))
                }
                if(com.hea.cli.mobile.client.ClientMediaRules.image(node.name,node.mimeType.orEmpty()) || com.hea.cli.mobile.client.ClientMediaRules.playable(node.name,node.mimeType.orEmpty())) MediaOrientationButton(orientation) })
            Column(Modifier.fillMaxWidth().weight(1f)) {
              if (!landscape && com.hea.cli.mobile.client.ClientMediaRules.showPreviewNavigation(index,itemCount,s.previewMore)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = { move(-1) }, enabled = !s.busy && index > 0) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_previous), stringResource(R.string.mobile_previous)) }
                    Text("${index + 1} / ${if(s.wallPosition != null) itemCount.toString() else if(s.previewOrigin == PreviewOrigin.MEDIA && s.mediaFilter == 0 && (s.album?.count ?: -1) >= 0) s.album!!.count.toString() else s.previewItems.size.toString() + if(s.previewMore) "+" else ""}", style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = { move(1) }, enabled = !s.busy && index >= 0 && (index + 1 < itemCount || s.previewMore)) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_next), stringResource(R.string.mobile_next)) }
                }
              }
                Box(Modifier.fillMaxWidth().weight(1f).background(if(s.previewHtml != null) Color.White else Color.Black), contentAlignment = Alignment.Center) {
                    mediaContent()
                }
              Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceEvenly) {
                  if (s.previewOrigin == PreviewOrigin.MEDIA) IconButton(onClick = model::favoritePreview, enabled = !s.busy) {
                      Icon(ImageVector.vectorResource(R.drawable.material_symbol_heart),
                          stringResource(if (node.favorite) R.string.mobile_favorited else R.string.mobile_favorite),
                          tint = if (node.favorite) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                  }
                  if (node.mimeType?.startsWith("image/") == true)
                      TextButton(onClick = model::originalPreview, modifier = Modifier.weight(1f, fill = false), enabled = !s.busy && !s.previewOriginal && (!cacheMode || s.previewOffline)) {
                          Text(stringResource(R.string.mobile_original_image), maxLines = 1, overflow = TextOverflow.Ellipsis)
                      }
                  else if (s.player != null && PreviewFiles.isAudio(node.name, node.mimeType.orEmpty()) ||
                      s.previewDocument != null && PreviewFiles.isPdf(node.name, node.mimeType.orEmpty())) {
                      TextButton(onClick = { model.exportPreview(false, open = true) }, enabled = !s.busy,
                          modifier = Modifier.weight(1f, fill = false)) {
                          Text(stringResource(R.string.mobile_preview_open), maxLines = 1, overflow = TextOverflow.Ellipsis)
                      }
                  }
                  IconButton(onClick = { model.exportPreview(false, saveAs = true) }, enabled = !s.busy) {
                      Icon(ImageVector.vectorResource(R.drawable.material_symbol_download), stringResource(R.string.mobile_preview_save_as))
                  }
                  IconButton(onClick = { model.exportPreview(false) }, enabled = !s.busy) {
                      Icon(ImageVector.vectorResource(R.drawable.material_symbol_share), stringResource(R.string.mobile_share))
                  }
                  IconButton(onClick = more, enabled = !s.busy) {
                      Icon(ImageVector.vectorResource(R.drawable.material_symbol_more), stringResource(R.string.mobile_preview_more_actions))
                  }
              }
            }
        } }
    if (remove) ConfirmLocalRemoval(node.name, { remove = false }, model::clearVisiblePreview)
    if (details) PaneSheet(onDismiss = { details = false }, compactHandle = true) {
        val phone = LocalCompactNavigation.current && !LocalHasFold.current
        val image = node.mimeType?.startsWith("image/") == true
        val info = listOfNotNull(
            (node.takenAt ?: node.modifiedAt)?.toLongOrNull()?.let {
                java.text.DateFormat.getDateInstance(java.text.DateFormat.DEFAULT, appLocale()).format(java.util.Date(it))
            },
            node.sizeBytes?.let { com.hea.cli.mobile.client.ClientStorageCapacity.format(it) },
            if (node.width != null && node.height != null) "${node.width} × ${node.height}" else null,
        ).joinToString("  ·  ")
        Column(Modifier.fillMaxWidth().then(if (phone) Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp)
            else Modifier), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    ExpandableDetailText(node.name, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                }
                if (s.previewOrigin == PreviewOrigin.MEDIA) IconToggleButton(
                    checked = node.favorite, onCheckedChange = { model.favoritePreview() }, enabled = !s.busy,
                ) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_heart),
                        stringResource(if (node.favorite) R.string.mobile_favorited else R.string.mobile_favorite),
                        tint = if (node.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    if (info.isNotEmpty()) {
                        Text(stringResource(R.string.mobile_media_information), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(info, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
                        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    FileLocationField(location, R.string.mobile_location, preview = true)
                }
            }
            if (image) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = model::originalPreview,
                    enabled = !s.busy && !s.previewOriginal && (!s.localFileSource || s.previewOffline)) {
                    Icon(ImageVector.vectorResource(R.drawable.material_symbol_original), null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.mobile_original_image))
                }
                Spacer(Modifier.weight(1f))
                if (node.motionPhoto && s.player == null && !cacheMode) IconButton(
                    onClick = { details = false; model.preview(node, s.previewOrigin) }, enabled = !s.busy,
                ) { Icon(ImageVector.vectorResource(R.drawable.material_symbol_play), stringResource(R.string.mobile_play_motion)) }
                IconButton(enabled = s.previewImage != null, onClick = {
                    details = false
                    scale = if (scale == 1f) 2.5f else 1f
                    offsetX = 0f
                    offsetY = 0f
                }) {
                    Icon(ImageVector.vectorResource(if (scale == 1f) R.drawable.material_symbol_zoom else R.drawable.material_symbol_fit),
                        stringResource(if (scale == 1f) R.string.mobile_zoom else R.string.mobile_fit_image))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PreviewAction(R.drawable.material_symbol_download, R.string.mobile_download, !s.busy) { model.download(node) }
                PreviewAction(R.drawable.material_symbol_share, R.string.mobile_share, !s.busy) { model.exportPreview(false) }
            }
            Column {
                if (image) PreviewCommand(R.drawable.material_symbol_photos, R.string.mobile_save_photo, !s.busy) {
                    model.exportPreview(true)
                }
                PreviewCommand(R.drawable.material_symbol_folder, R.string.mobile_preview_save_as, !s.busy) {
                    details = false
                    model.exportPreview(false, saveAs = true)
                }
                if (automatic && !cacheMode) PreviewCommand(R.drawable.material_symbol_refresh,
                    R.string.mobile_preview_replace, !s.busy) {
                    details = false
                    model.replacePreview()
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                PreviewCommand(R.drawable.material_symbol_trash, R.string.mobile_preview_remove, !s.busy, destructive = true) {
                    details = false
                    remove = true
                }
            }
        }
    }
}

@Composable private fun RowScope.PreviewAction(icon: Int, label: Int, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) {
        Icon(ImageVector.vectorResource(icon), null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(label))
    }
}

@Composable private fun PreviewCommand(icon: Int, label: Int, enabled: Boolean, destructive: Boolean = false, onClick: () -> Unit) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
        .heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        val ink = if (enabled) color else color.copy(alpha = .38f)
        Icon(ImageVector.vectorResource(icon), null, Modifier.size(21.dp), tint = ink)
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, color = ink)
    }
}

@Composable private fun DocumentPreview(html: String) {
    androidx.compose.ui.viewinterop.AndroidView(modifier=Modifier.fillMaxSize(),factory={context ->
        android.webkit.WebView(context).apply {
            settings.javaScriptEnabled=false;settings.allowFileAccess=false;settings.allowContentAccess=false
            settings.blockNetworkLoads=true
            webViewClient=object:android.webkit.WebViewClient() {
                override fun shouldOverrideUrlLoading(view:android.webkit.WebView?,request:android.webkit.WebResourceRequest?)=true
            }
            loadDataWithBaseURL(null,html,"text/html","UTF-8",null)
            tag=html
        }
    },update={view -> if(view.tag != html) {view.tag=html;view.loadDataWithBaseURL(null,html,"text/html","UTF-8",null)}},onRelease={it.destroy()})
}

/** This dialog owns its bars; closing it leaves the Activity window untouched. */
@Composable private fun ImmersiveMediaWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val previous = controller?.systemBarsBehavior
        controller?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()); if (previous != null) controller?.systemBarsBehavior = previous }
    }
}
