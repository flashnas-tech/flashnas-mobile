package com.hea.cli.mobile.ui

import android.content.res.Configuration
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.window.layout.FoldingFeature
import com.hea.cli.mobile.app.AppLanguages
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Only the stable geometry used by the shell. No view tree, account, document or device labels. */
@Composable
internal fun RecordWindowLayout(
    window: IntSize, safe: IntRect, pane: IntRect, folds: List<FoldingFeature>,
    reported: Boolean, recreated: Boolean, selected: Int, connection: Boolean,
    navigation: String, record: (Map<String, String>) -> Unit,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var previous by remember { mutableStateOf<Map<String, String>?>(null) }
    if (!lifecycle.isAtLeast(Lifecycle.State.STARTED) || window.width <= 0 || window.height <= 0 ||
        pane.width <= 0 || pane.height <= 0) return
    val activity = LocalActivity.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val language = AppLanguages.match(appLocale().toLanguageTag())?.tag
    val dark = LocalProductDark.current
    val fields = buildMap {
        put("windowWidth", window.width.toString())
        put("windowHeight", window.height.toString())
        put("safeWidthDp", (safe.width / density.density).roundToInt().toString())
        put("safeHeightDp", (safe.height / density.density).roundToInt().toString())
        put("densityDpi", (density.density * 160).roundToInt().toString())
        put("fontPercent", (density.fontScale * 100).roundToInt().toString())
        put("orientation", when (configuration.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> "portrait"
            Configuration.ORIENTATION_LANDSCAPE -> "landscape"
            else -> "unknown"
        })
        activity?.let { put("multiWindow", it.isInMultiWindowMode.toString()) }
        language?.let { put("appLanguage", it) }
        put("dark", dark.toString())
        put("navigation", navigation)
        put("surface", if (connection) "connection" else when (selected) {
            0 -> "files"; 1 -> "photos"; 2 -> "more"; else -> "mine"
        })
        fun rect(name: String, box: IntRect) {
            put(name + "Left", box.left.toString())
            put(name + "Top", box.top.toString())
            put(name + "Right", box.right.toString())
            put(name + "Bottom", box.bottom.toString())
        }
        rect("safe", safe)
        rect("pane", pane)
        put("foldReported", reported.toString())
        if (reported) put("foldCount", folds.size.toString())
        folds.take(2).forEachIndexed { index, fold ->
            val key = "fold$index"
            val box = fold.bounds
            rect(key, IntRect(box.left, box.top, box.right, box.bottom))
            put(key + "Axis", if (fold.orientation == FoldingFeature.Orientation.VERTICAL) "vertical" else "horizontal")
            put(key + "Posture", if (fold.state == FoldingFeature.State.HALF_OPENED) "half" else "flat")
            put(key + "Separating", fold.isSeparating.toString())
            put(key + "Occluded", (fold.occlusionType == FoldingFeature.OcclusionType.FULL).toString())
        }
    }
    LaunchedEffect(fields) {
        // Insets, hinge and window bounds can change in separate frames.
        delay(350)
        if (previous != fields) {
            val trigger = when { previous != null -> "changed"; recreated -> "recreated"; else -> "created" }
            previous = fields
            record(fields + ("layoutTrigger" to trigger))
        }
    }
}
