package com.hea.cli.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.window.layout.FoldingFeature
import com.hea.cli.mobile.testhost.BuildConfig
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.client.WindowPartition
import com.hea.cli.mobile.client.WindowPartition.Span

internal val LocalCompactNavigation = staticCompositionLocalOf { true }
internal val LocalHasFold = staticCompositionLocalOf { false }
internal val LocalDialogPane = staticCompositionLocalOf { IntRect.Zero }
internal val LocalProductDark = staticCompositionLocalOf { false }
internal val isFlashNas = BuildConfig.DISCOVERY_BRAND_ID == "flashnas"

// The website's lime is a fill. Text, focus and unfilled actions need a darker ink in light mode.
internal val FlashAction = Color(0xFFC8F751)
internal val FlashActionInk = Color(0xFF171815)

@Composable
internal fun productButtonColors(): ButtonColors = if (isFlashNas) ButtonDefaults.buttonColors(
    containerColor = FlashAction, contentColor = FlashActionInk,
) else ButtonDefaults.buttonColors()

private fun flashColors(dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val ink = if (dark) Color(0xFFF5F6F8) else Color(0xFF141410)
    val accent = if (dark) Color(0xFFCAE987) else Color(0xFF405D14)
    val tint = if (dark) Color(0xFF344323) else Color(0xFFE9F4D4)
    val paper = if (dark) Color(0xFF1D1E20) else Color.White
    val group = if (dark) Color(0xFF252628) else Color(0xFFF3F5F7)
    val raised = if (dark) Color(0xFF313337) else Color(0xFFE8EBEF)
    return base.copy(
        primary = accent, onPrimary = if (dark) FlashActionInk else Color.White,
        primaryContainer = tint, onPrimaryContainer = accent,
        secondary = accent, onSecondary = if (dark) FlashActionInk else Color.White,
        secondaryContainer = tint, onSecondaryContainer = accent,
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceContainerLowest = paper, surfaceContainerLow = group, surfaceContainer = group,
        surfaceContainerHigh = raised, surfaceContainerHighest = raised,
        surfaceVariant = group, surfaceTint = accent,
        onSurfaceVariant = if (dark) Color(0xFFBCC1C7) else Color(0xFF5B626B),
        outline = if (dark) Color(0xFF949AA3) else Color(0xFF757B84),
        outlineVariant = if (dark) Color(0xFF414449) else Color(0xFFDFE3E8),
        error = if (dark) Color(0xFFFF9B9E) else Color(0xFFB72E35),
    )
}

/** Visual tokens from UI-INTERACTION-SPEC, rather than Material's default purple scheme. */
@Composable
internal fun ProductTheme(
    appearance: com.hea.cli.mobile.app.Appearance = com.hea.cli.mobile.app.Appearance.SYSTEM,
    showingIntro: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (appearance) { com.hea.cli.mobile.app.Appearance.SYSTEM -> isSystemInDarkTheme(); com.hea.cli.mobile.app.Appearance.DARK -> true; com.hea.cli.mobile.app.Appearance.LIGHT -> false }
    SystemBarAppearance(dark || showingIntro)
    val colors = if (isFlashNas) remember(dark) { flashColors(dark) } else if (dark) darkColorScheme(
        primary = Color(0xFF8DBBFF), onPrimary = Color(0xFF102F59),
        primaryContainer = Color(0xFF263C59), onPrimaryContainer = Color(0xFFEAF2FF),
        secondaryContainer = Color(0xFF263C59), onSecondaryContainer = Color(0xFFEAF2FF),
        background = Color(0xFF191D22), surface = Color(0xFF191D22),
        surfaceContainer = Color(0xFF22272E), surfaceVariant = Color(0xFF22272E),
        onBackground = Color(0xFFEFF2F5), onSurface = Color(0xFFEFF2F5),
        onSurfaceVariant = Color(0xFFB0BAC7), error = Color(0xFFFF9B9E),
    ) else lightColorScheme(
        primary = Color(0xFF225DAF), onPrimary = Color.White,
        primaryContainer = Color(0xFFE7EFFC), onPrimaryContainer = Color(0xFF225DAF),
        secondaryContainer = Color(0xFFE7EFFC), onSecondaryContainer = Color(0xFF225DAF),
        background = Color.White, surface = Color.White,
        surfaceContainer = Color(0xFFF5F6F8), surfaceVariant = Color(0xFFF5F6F8),
        onBackground = Color(0xFF20242C), onSurface = Color(0xFF20242C),
        outlineVariant = Color(0xFFE8EAEE),
        onSurfaceVariant = Color(0xFF626A76), error = Color(0xFFB72E35),
    )
    // Prototype tokens: navigation 15, page heading 22, dialog/empty heading 18,
    // body 15, supporting text 13. Keep sp and the OS font scale for accessibility.
    val typography = Typography(
        headlineMedium = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
        headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = TextStyle(fontSize = 18.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
        titleSmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp),
        bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 22.sp),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
        labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp),
    )
    CompositionLocalProvider(LocalProductDark provides dark) {
        MaterialTheme(colorScheme = colors, typography = typography, content = content)
    }
}

@Composable
private fun SystemBarAppearance(dark: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current
    SideEffect {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: activity?.window
        window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        } }
    }
}

/** WindowManager supplies physical folds; never infer them from model names or screen ratios.
 * The content stays in one composition slot while its bounds change, preserving forms/navigation.
 */
@Composable
internal fun AppWindow(
    folds: List<FoldingFeature>, selected: Int, onSelect: (Int) -> Unit,
    computer: String, twoPane: Boolean, showNavigation: Boolean = true, preferences: Boolean = false,
    windowReported: Boolean = true, recreated: Boolean = false, recordLayout: ((Map<String, String>) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    var windowSize by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .onGloballyPositioned { windowSize = it.size }
        .windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
        .onGloballyPositioned { origin = it.positionInWindow() }) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val buffer = with(density) { 24.dp.roundToPx() }
        val rail = with(density) { 80.dp.roundToPx() }
        val barriers = folds.filter {
            (it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL) &&
                it.bounds.right >= origin.x && it.bounds.left <= origin.x + width &&
                it.bounds.bottom >= origin.y && it.bounds.top <= origin.y + height
        }
        val fold = barriers.firstOrNull()
        val several = barriers.size > 1
        var left = 0; var top = 0; var right = width; var bottom = height
        var contextWidth = 0; var contextHeight = 0
        if (several) {
            // The navigation rail and dialogs must also fit. Use one intact region for a multi-hinge window.
            val (vertical, horizontal) = barriers.partition { it.orientation == FoldingFeature.Orientation.VERTICAL }
            val x = origin.x.toInt()
            val y = origin.y.toInt()
            val across = WindowPartition.largest(width, buffer, vertical.map { Span(it.bounds.left - x, it.bounds.right - x) })
            val down = WindowPartition.largest(height, buffer, horizontal.map { Span(it.bounds.top - y, it.bounds.bottom - y) })
            left = across.start
            right = across.end
            top = down.start
            bottom = down.end
        } else if (fold != null) {
            val bounds = fold.bounds
            if (fold.orientation == FoldingFeature.Orientation.VERTICAL) {
                val cut = Span(bounds.left - origin.x.toInt(), bounds.right - origin.x.toInt())
                val panes = WindowPartition.vertical(width, buffer, cut, with(density) { 280.dp.roundToPx() }, rail)
                left = panes.content.start
                right = panes.content.end
                contextWidth = panes.navigation?.length ?: 0
            } else {
                val before = (bounds.top - origin.y.toInt() - buffer).coerceIn(0, height)
                val after = (bounds.bottom - origin.y.toInt() + buffer).coerceIn(0, height)
                // Keyboard can consume the lower region: retain a usable pane above it.
                val minimum = with(density) { 200.dp.roundToPx() }
                if(preferences && before >= minimum) { bottom = before }
                else if (height - after >= minimum || height - after > before) { top = after; contextHeight = before }
                else { bottom = before }
            }
        }
        val useRail = showNavigation && !several && (if (fold == null) maxWidth >= 600.dp else contextWidth >= rail)
        if (useRail && fold == null) left = rail
        if (fold == null && twoPane && maxWidth >= 840.dp) {
            left = width / 2
            contextWidth = left
        }
        val expandedNav = useRail && !twoPane && contextWidth >= rail * 3
        if (expandedNav) {
            Column(Modifier.width(with(density) { contextWidth.toDp() }).fillMaxHeight()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NavigationItems(selected, onSelect, rail = false)
            }
        } else if (useRail) Box(Modifier.width(80.dp).fillMaxHeight()) {
            NavigationRail(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Spacer(Modifier.height(24.dp))
                NavigationItems(selected, onSelect, rail = true)
            }
        }
        if (twoPane && (contextWidth > rail * 2 || contextHeight > 0)) {
            val x = if(contextWidth > 0 && useRail) rail else 0
            Box(Modifier.offset { IntOffset(x, 0) }
                .size(with(density) { (if(contextWidth > 0) contextWidth - x else width).toDp() },
                    with(density) { (if(contextHeight > 0) contextHeight else height).toDp() }), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Computer, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(20.dp))
                    Text(computer.ifBlank { stringResource(R.string.app_name) }, style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground)
                    if(selected != 2) Text(stringResource(R.string.mobile_connect_intro), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val pane = IntRect(left + origin.x.toInt(), top + origin.y.toInt(), right + origin.x.toInt(), bottom + origin.y.toInt())
        if (recordLayout != null) {
            val safe = IntRect(origin.x.toInt(), origin.y.toInt(), origin.x.toInt() + width, origin.y.toInt() + height)
            RecordWindowLayout(windowSize, safe, pane, folds, windowReported, recreated, selected, twoPane,
                when { expandedNav -> "wide"; useRail -> "rail"; showNavigation -> "bottom"; else -> "hidden" },
                recordLayout)
        }
        CompositionLocalProvider(LocalCompactNavigation provides !useRail, LocalHasFold provides (fold != null), LocalDialogPane provides pane) {
            // Closed drawers translate outside this pane. Keep them from drawing
            // over the navigation rail or the other side of a physical fold.
            Box(Modifier.offset { IntOffset(left, top) }.size(with(density) { (right-left).coerceAtLeast(1).toDp() }, with(density) { (bottom-top).coerceAtLeast(1).toDp() }).clipToBounds()) {
                content()
            }
        }
    }
}

@Composable
internal fun NavigationItems(selected: Int, onSelect: (Int) -> Unit, rail: Boolean) {
    listOf(R.string.mobile_files to ImageVector.vectorResource(R.drawable.material_symbol_files), R.string.mobile_albums to ImageVector.vectorResource(R.drawable.material_symbol_photos),
        R.string.mobile_more to ImageVector.vectorResource(R.drawable.material_symbol_apps),
        R.string.mobile_mine to ImageVector.vectorResource(R.drawable.material_symbol_mine)).forEachIndexed { index, (label, icon) ->
        if (rail) NavigationRailItem(selected == index, { onSelect(index) },
            icon = { Icon(icon, null) }, label = { Text(stringResource(label)) }, modifier = Modifier.padding(vertical = 8.dp))
        else NavigationDrawerItem(selected = selected == index, onClick = { onSelect(index) },
            icon = { Icon(icon, null) }, label = { Text(stringResource(label)) },
            colors = NavigationDrawerItemDefaults.colors(unselectedContainerColor = MaterialTheme.colorScheme.surfaceContainer))
    }
}

/** A real Android dialog, positioned inside the same unobstructed pane as the active form. */
@Composable
internal fun PaneDialog(onDismiss: () -> Unit, scrollable: Boolean = true, maxWidth: Dp = 480.dp,
                        fitKeyboard: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val pane = LocalDialogPane.current
    val density = LocalDensity.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // The host pane may already exclude the keyboard. Intersect both window bounds only once.
            val bottom = if (fitKeyboard) minOf(pane.bottom, constraints.maxHeight - WindowInsets.ime.getBottom(density)) else pane.bottom
            val paneHeight = (bottom - pane.top).coerceAtLeast(1)
            Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss))
            Box(Modifier.offset { IntOffset(pane.left, pane.top) }
                .size(with(density) { pane.width.coerceAtLeast(1).toDp() }, with(density) { paneHeight.toDp() })
                .padding(if (fitKeyboard) 8.dp else 24.dp), contentAlignment = Alignment.Center) {
                Surface(Modifier.widthIn(max = maxWidth).fillMaxWidth()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                    shape = MaterialTheme.shapes.extraLarge, tonalElevation = 0.dp) {
                    Column((if(scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(if (fitKeyboard) 0.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
                }
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaneSheet(onDismiss: () -> Unit, scrollable: Boolean = true, compactHandle: Boolean = false, fitKeyboard: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    if (LocalCompactNavigation.current && !LocalHasFold.current) {
        ModalBottomSheet(onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = compactHandle),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            dragHandle = { if (compactHandle) Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(34.dp, 4.dp).background(MaterialTheme.colorScheme.outlineVariant, androidx.compose.foundation.shape.RoundedCornerShape(2.dp)))
            }
                else BottomSheetDefaults.DragHandle() },
            content = { SystemBarAppearance(MaterialTheme.colorScheme.surface.luminance() < 0.5f); if (scrollable) Column(Modifier.verticalScroll(rememberScrollState()), content = content) else content() })
    } else PaneDialog(onDismiss, scrollable, fitKeyboard = fitKeyboard, content = content)
}

@Composable
internal fun PaneFullScreenDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val pane = LocalDialogPane.current
    val density = LocalDensity.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.offset { IntOffset(pane.left, pane.top) }
                .size(with(density) { pane.width.coerceAtLeast(1).toDp() }, with(density) { pane.height.coerceAtLeast(1).toDp() })) { content() }
        }
    }
}
