package com.hea.cli.mobile.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import com.hea.cli.mobile.client.FlightPalette
import androidx.compose.material3.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.layout.Layout
import androidx.window.layout.FoldingFeature
import com.hea.cli.mobile.client.WindowPartition
import kotlinx.coroutines.flow.first
import com.hea.cli.mobile.client.BrandMotion
import com.hea.cli.mobile.client.WaitScene
import com.hea.cli.mobile.testhost.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal val LocalReplayOpening = staticCompositionLocalOf<() -> Unit> { {} }

@Composable private fun flightPalette(): FlightPalette {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val context = LocalContext.current
    // Older systems apply display desaturation after drawing. Keep distinct paper values there too.
    val mono = if (android.os.Build.VERSION.SDK_INT >= 34) {
        val manager = remember(context) { context.getSystemService(android.app.UiModeManager::class.java) }
        var high by remember(manager) { mutableStateOf((manager?.contrast ?: 0f) >= .75f) }
        DisposableEffect(manager) {
            val listener = android.app.UiModeManager.ContrastChangeListener { high = it >= .75f }
            manager?.addContrastChangeListener(context.mainExecutor, listener)
            onDispose { manager?.removeContrastChangeListener(listener) }
        }
        high
    } else false
    return remember(dark, mono) { FlightPalette(dark, mono) }
}

private suspend fun readMotion(context: android.content.Context, id: String, palette: FlightPalette? = null): FlashMotion? =
    withContext(Dispatchers.Default) {
        try { FlashMotion.load(context.assets, id, palette.takeIf { id == BrandMotion.original }) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
    }

/** Both phrases reserve their final widths from the outset. Only their layers change opacity. */
@Composable internal fun BrandSignature(
    modifier: Modifier = Modifier, progress: (() -> Float)? = null, waiting: Boolean = false
) {
    val size = if (waiting) 13.sp else if (progress == null) 15.sp else 16.sp
    val ink = if (progress == null) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xffFFF9EC)
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = size, lineHeight = size * 1.35f,
        color = ink, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    val second = remember(ink, progress != null) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = if (progress == null) ink else Color(0xffFFDE59))) {
                append(BrandMotion.openingAccent)
            }
            append(BrandMotion.openingEnd)
        }
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        FlowRow(modifier.fillMaxWidth().clearAndSetSemantics {
            if (progress == null && !waiting) contentDescription = BrandMotion.signature
        }, horizontalArrangement = Arrangement.spacedBy(with(LocalDensity.current) { (size * .25f).toDp() },
            Alignment.CenterHorizontally)) {
            Text(BrandMotion.openingLead, style = style, modifier = Modifier.graphicsLayer {
                alpha = progress?.let { BrandMotion.leadOpacity(it().toDouble()).toFloat() } ?: 1f
            })
            Text(second, style = style, modifier = Modifier.graphicsLayer {
                alpha = progress?.let { BrandMotion.finishOpacity(it().toDouble()).toFloat() } ?: 1f
            })
        }
    }
}

@Composable private fun OpeningPane(folds: List<FoldingFeature>, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = with(density) { 24.dp.roundToPx() }
        val (vertical, horizontal) = folds.filter {
            it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL
        }.partition { it.orientation == FoldingFeature.Orientation.VERTICAL }
        val x = WindowPartition.largest(width, gap, vertical.map { WindowPartition.Span(it.bounds.left, it.bounds.right) })
        val y = WindowPartition.largest(height, gap, horizontal.map { WindowPartition.Span(it.bounds.top, it.bounds.bottom) })
        val pane = with(density) { Modifier.absoluteOffset(x.start.toDp(), y.start.toDp()).size(x.length.toDp(), y.length.toDp()) }
        Column(pane.safeDrawingPadding().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}

@Composable internal fun FirstOpenMark(manual: Boolean = false, folds: List<FoldingFeature> = emptyList(), done: () -> Unit) {
    val context = LocalContext.current
    val finish by rememberUpdatedState(done)
    val motion = android.animation.ValueAnimator.areAnimatorsEnabled()
    var clip by remember { mutableStateOf<FlashMotion?>(null) }
    var run by remember { mutableIntStateOf(0) }
    var ended by remember { mutableStateOf(false) }
    val opacity = remember { Animatable(if (motion) 0f else 1f) }
    var closing by remember { mutableStateOf(false) }
    val artwork = remember { Animatable(1f) }
    var playback by remember { mutableIntStateOf(0) }
    val playhead = remember { mutableFloatStateOf(if (motion) 0f else 1f) }
    LaunchedEffect(run, closing) {
        if (closing) {
            if (motion) opacity.animateTo(0f, tween(220))
            finish()
            return@LaunchedEffect
        }
        val first = clip ?: readMotion(context, BrandMotion.firstOpen)
        if (first == null) { finish(); return@LaunchedEffect }
        if (run != 0 && motion) artwork.animateTo(0f, tween(120))
        playhead.floatValue = if (motion) 0f else 1f
        clip = first
        playback = run
        if (motion) {
            if (run == 0) opacity.animateTo(1f, tween(180))
            else artwork.animateTo(1f, tween(180))
            snapshotFlow { playhead.floatValue }.first { it >= 1f }
            if (!manual) delay(180)
        }
        if (manual) ended = true else closing = true
    }
    androidx.activity.compose.BackHandler { closing = true }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = opacity.value }.background(Color(0xff09182B)),
        contentAlignment = Alignment.Center) {
        // Only the automatic intro is tap-to-skip. Absorb touches over the
        // previous page without advertising an invisible dismiss action.
        if (manual) Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } })
        else Box(Modifier.matchParentSize().clickable(interactionSource = null, indication = null,
            onClickLabel = stringResource(R.string.mobile_close), onClick = { closing = true }))
        OpeningPane(folds) {
            Column(Modifier.weight(1f).fillMaxWidth().graphicsLayer { alpha = artwork.value },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                clip?.let { item -> key(playback) {
                    MotionCanvas(item, Modifier.weight(1f, fill = false).widthIn(max = 540.dp)
                        .aspectRatio(item.width / item.height)) { playhead.floatValue = it }
                    BrandSignature(Modifier.padding(top = 6.dp), progress = { playhead.floatValue })
                } }
            }
            if (manual) {
                // Reserve both actions, including wrapped labels, so the artwork
                // stays put and neither action appears before the last frame.
                val ready = ended && !closing
                val visibility = if (ready) Modifier else Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics {}
                FlowRow(Modifier.fillMaxWidth().padding(bottom = 20.dp).then(visibility),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (motion) {
                        FilledTonalButton(onClick = { ended = false; run++ }, enabled = ready,
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color(0x20ffffff), contentColor = Color.White)) {
                            Text(stringResource(R.string.mobile_replay), textAlign = TextAlign.Center)
                        }
                    }
                    TextButton(enabled = ready, onClick = { closing = true }) {
                        Text(stringResource(R.string.mobile_close), color = Color.White, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable private fun MotionCanvas(clip: FlashMotion, modifier: Modifier, onFirstFrame: (() -> Unit)? = null, onProgress: ((Float) -> Unit)? = null) {
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { FlashMotionView(it) },
        update = {
            it.onFirstFrame = onFirstFrame
            it.onProgress = onProgress
            it.show(clip, android.animation.ValueAnimator.areAnimatorsEnabled())
        },
        modifier = modifier)
}

/** Owns only a visible scene. Progress updates never restart loading or consume a recovery turn. */
@Composable internal fun DelayedWaitMark(
    scene: WaitScene = WaitScene.RECOVERY,
    progress: Float? = null,
    onVisible: ((Boolean) -> Unit)? = null,
    placeholder: @Composable () -> Unit = {},
) {
    if (!isFlashNas) { placeholder(); return }
    if (scene == WaitScene.REFRESH || scene == WaitScene.UPGRADE || scene == WaitScene.FEEDBACK) {
        FlightProgress(progress)
        return
    }
    val context = LocalContext.current
    val state by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    val palette = flightPalette()
    var clip by remember(scene) { mutableStateOf<FlashMotion?>(null) }
    var selected by remember(scene) { mutableStateOf<String?>(null) }
    var tint by remember(scene) { mutableStateOf<FlightPalette?>(null) }
    LaunchedEffect(scene, visible, palette) {
        if (!visible || clip != null && (selected != BrandMotion.original || tint == palette)) return@LaunchedEffect
        if (clip == null) delay(BrandMotion.delayMillis.toLong())
        val prefs = context.getSharedPreferences("installation", android.content.Context.MODE_PRIVATE)
        val index = prefs.getInt("recoveryMotion", 0)
        val id = selected ?: BrandMotion.clip(scene, index)
        clip = readMotion(context, id, palette) ?: return@LaunchedEffect
        if (scene == WaitScene.RECOVERY && selected == null)
            prefs.edit().putInt("recoveryMotion", BrandMotion.next(index)).apply()
        selected = id
        tint = palette
    }
    val notify by rememberUpdatedState(onVisible)
    Box(Modifier.size(scene.side.dp), contentAlignment = Alignment.Center) {
        if (visible) clip?.let { item ->
            DisposableEffect(item) { onDispose { notify?.invoke(false) } }
            MotionCanvas(item, Modifier.fillMaxSize(), onFirstFrame = { notify?.invoke(true) })
        } ?: placeholder()
    }
}

/** A sibling of the list, so the header actions and category chips remain tappable. */
@Composable internal fun ConnectionStatusRow(attempting: Boolean, cached: Boolean, retry: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val status = when {
                attempting -> R.string.mobile_reconnecting
                retry != null -> R.string.mobile_offline_status
                else -> R.string.mobile_cached
            }
            Text(stringResource(status), Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (cached && status != R.string.mobile_cached)
                Text(stringResource(R.string.mobile_cached), Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (!attempting && retry != null) {
                Spacer(Modifier.weight(.05f))
                TextButton(onClick = retry) { Text(stringResource(R.string.mobile_retry)) }
            }
        }
        if (attempting) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    }
}

/** Reserve the signature with the art. The bottom edge belongs to the status alone. */
@Composable internal fun RecoveryWait(showingIntro: Boolean, status: @Composable () -> Unit) {
    var drawn by remember(showingIntro) { mutableStateOf(false) }
    val opacity = remember(showingIntro) { Animatable(0f) }
    LaunchedEffect(opacity, drawn) {
        if (!drawn || opacity.value == 1f) return@LaunchedEffect
        // Start the hold after FlashMotionView has painted, independent of asset loading.
        delay(150)
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) opacity.animateTo(1f, tween(150))
        else opacity.snapTo(1f)
    }
    Layout(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp), content = {
        Box(contentAlignment = Alignment.Center) {
            if (showingIntro) Spacer(Modifier.size(if (isFlashNas) WaitScene.RECOVERY.side.dp else 48.dp))
            else DelayedWaitMark(onVisible = { drawn = it }) { CircularProgressIndicator() }
        }
        Box { status() }
        Box(Modifier.graphicsLayer { alpha = if (drawn) opacity.value else 0f }) {
            if (isFlashNas && !showingIntro) BrandSignature(waiting = true)
        }
    }) { children, constraint ->
        val loose = constraint.copy(minWidth = 0, minHeight = 0)
        val gap = 16.dp.roundToPx()
        val text = children[1].measure(loose)
        val room = (loose.maxHeight - text.height - gap).coerceAtLeast(0)
        val signature = children[2].measure(loose)
        val show = signature.height > 0 && room >= signature.height + gap + 48.dp.roundToPx()
        val footer = if (show) signature.height + gap else 0
        val mark = children[0].measure(loose.copy(maxHeight = room - footer))
        val top = (room - mark.height - footer) / 2
        layout(constraint.maxWidth, constraint.maxHeight) {
            mark.place((constraint.maxWidth - mark.width) / 2, top)
            if (show) signature.place((constraint.maxWidth - signature.width) / 2, top + mark.height + gap)
            text.place((constraint.maxWidth - text.width) / 2, constraint.maxHeight - text.height)
        }
    }
}

internal const val PAGE_READ_DELAY_MS = 200L

internal const val PAGE_PULL_LENGTH = .24f

/** Fraction of the pane covered from its physical left edge. Never report completion for a pending read. */
internal fun pageReadPosition(ms: Long, fromPull: Boolean, reduced: Boolean): Float? {
    if (ms < PAGE_READ_DELAY_MS && !fromPull) return null
    if (reduced) return PAGE_PULL_LENGTH
    val initial = if (fromPull) PAGE_PULL_LENGTH else .04f
    val elapsed = (ms - PAGE_READ_DELAY_MS).coerceAtLeast(0L).toFloat()
    return initial + (.94f - initial) * (elapsed / (elapsed + 1100f))
}

/** A gesture and the subsequent read share one line, including the held and fading frames. */
@Composable internal fun FileRefreshLine(pull: Float? = null, running: Boolean = true, fromPull: Boolean = false) {
    val motion = android.animation.ValueAnimator.areAnimatorsEnabled()
    if (!running && !motion) return
    val alpha by animateFloatAsState(if (running) 1f else 0f, tween(if (running) 0 else 120), label = "File refresh fade")
    if (alpha == 0f && !running) return
    val palette = flightPalette()
    val ink = remember(palette) { Color(android.graphics.Color.parseColor("#" + palette.track)) }
    var length by remember { mutableFloatStateOf(0f) }
    val handoff = if (fromPull || !motion) PAGE_PULL_LENGTH else .04f
    val gesture = pull?.coerceIn(0f, 1f)?.times(PAGE_PULL_LENGTH)
    if (gesture != null) SideEffect { length = gesture }
    LaunchedEffect(running, pull != null, fromPull, motion) {
        if (!running || pull != null) return@LaunchedEffect
        length = handoff
        if (!motion) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (true) withFrameMillis { now ->
            length = checkNotNull(pageReadPosition(PAGE_READ_DELAY_MS + now - start, fromPull, false))
        }
    }
    Canvas(Modifier.fillMaxWidth().height(2.dp).semantics {
        if (running) progressBarRangeInfo = if (pull == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(pull, 0f..1f)
    }) {
        val fraction = gesture ?: if (running) maxOf(length, handoff) else length
        drawLine(ink, Offset(0f, center.y), Offset(size.width * fraction, center.y), size.height, alpha = if (running) 1f else alpha)
    }
}

/** One progress semantic. Move the layer and paint the wake without recomposing the page. */
@Composable internal fun FlightProgress(
    progress: Float? = null, modifier: Modifier = Modifier, compact: Boolean = false,
    delayMillis: Int = BrandMotion.delayMillis,
) {
    val fraction = progress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    if (!isFlashNas) {
        if (fraction == null) LinearProgressIndicator(modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { fraction }, modifier = modifier.fillMaxWidth())
        return
    }
    val context = LocalContext.current
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val active = lifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    val motion = android.animation.ValueAnimator.areAnimatorsEnabled()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val palette = flightPalette()
    val ink = remember(palette) { Color(android.graphics.Color.parseColor("#" + palette.track)) }
    val flight = remember { Animatable(0f) }
    var clip by remember { mutableStateOf<FlashMotion?>(null) }
    var tint by remember { mutableStateOf<FlightPalette?>(null) }
    LaunchedEffect(active, motion, palette, delayMillis) {
        if (!active || !motion || tint == palette) return@LaunchedEffect
        if (clip == null) delay(delayMillis.toLong())
        clip = readMotion(context, BrandMotion.original, palette) ?: return@LaunchedEffect
        tint = palette
    }
    var inbound by remember { mutableStateOf(false) }
    LaunchedEffect(active, motion, fraction == null) {
        if (!active || !motion || fraction != null) return@LaunchedEffect
        while (true) {
            flight.animateTo(if (inbound) 0f else 1f, tween(2200, easing = FastOutSlowInEasing))
            inbound = !inbound
        }
    }
    val side = if (compact) 20.dp else 36.dp
    val showPlane = active && motion && clip != null
    val arrival = remember { Animatable(0f) }
    LaunchedEffect(showPlane) {
        if (showPlane) arrival.animateTo(1f, tween(150)) else arrival.snapTo(0f)
    }
    fun position() = fraction ?: if (motion) flight.value else .6f
    BoxWithConstraints(modifier.fillMaxWidth().height(side).clipToBounds().semantics {
        progressBarRangeInfo = if (fraction != null) ProgressBarRangeInfo(fraction, 0f..1f) else ProgressBarRangeInfo.Indeterminate
    }) {
        val distance = (maxWidth - side).coerceAtLeast(0.dp)
        Canvas(Modifier.matchParentSize()) {
            val y = size.height / 2f
            val width = size.width
            val stroke = 3.dp.toPx()
            fun point(x: Float) = Offset(if (rtl) width - x else x, y)
            val center = if (showPlane) side.toPx().coerceAtMost(width) / 2f else 0f
            val x = center + position() * (width - 2f * center)
            val wake = if (fraction != null) 0f else
                (x + (if (inbound) 1 else -1) * width * .24f).coerceIn(0f, width)
            // Leave the paper transparent. Neither the track nor the old moving dot runs through it.
            fun segment(start: Float, end: Float, color: Color) {
                fun line(a: Float, b: Float) {
                    if (b > a) drawLine(color, point(a), point(b), stroke, StrokeCap.Round)
                }
                if (!showPlane) line(start, end) else {
                    line(start, minOf(end, x - center))
                    line(maxOf(start, x + center), end)
                }
            }
            segment(0f, width, ink.copy(alpha = .26f))
            val head = if (fraction == null) x else width * fraction
            segment(minOf(wake, head), maxOf(wake, head), ink)
            if (fraction == null && !showPlane)
                drawCircle(ink, 3.dp.toPx(), point(x.coerceIn(0f, width)))
        }
        if (showPlane) {
            val placement = Modifier.size(side).offset {
                androidx.compose.ui.unit.IntOffset((distance * position()).roundToPx(), 0)
            }.graphicsLayer {
                alpha = arrival.value
                scaleX = if (rtl.xor(!compact && fraction == null && inbound)) -1f else 1f
            }
            Box(placement) {
                MotionCanvas(requireNotNull(clip), Modifier.fillMaxSize().graphicsLayer {
                    scaleX = 1.4f; scaleY = 1.4f
                    translationX = -size.width * .065f
                })
            }
        }
    }
}

@Composable internal fun UpgradeWaitMark() {
    DelayedWaitMark(WaitScene.UPGRADE) { CircularProgressIndicator(Modifier.size(24.dp)) }
}
