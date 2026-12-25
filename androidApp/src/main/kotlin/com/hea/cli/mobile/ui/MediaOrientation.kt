package com.hea.cli.mobile.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import com.hea.cli.mobile.testhost.R

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Keep orientation ownership outside a dialog so moving controls does not reset it. */
@Stable internal class MediaOrientationState(val activity: Activity?, val forced: MutableState<Boolean>) {
    fun automatic() { forced.value = false; activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER }
}
@Composable internal fun rememberMediaOrientationState(enabled: Boolean = true): MediaOrientationState {
    val activity = LocalContext.current.activity()
    val forced = rememberSaveable { mutableStateOf(false) }
    val original = rememberSaveable { activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    DisposableEffect(activity, enabled) { onDispose { if (enabled) activity?.requestedOrientation = original } }
    LaunchedEffect(activity, forced.value, enabled) {
        if (!enabled) return@LaunchedEffect
        activity?.requestedOrientation = if (forced.value) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_FULL_USER
    }
    return remember(activity) { MediaOrientationState(activity, forced) }
}

/** One owner per visible media viewer. Rotation never creates or closes a media session. */
@Composable internal fun MediaOrientationButton(state: MediaOrientationState = rememberMediaOrientationState()) {
    IconButton(onClick = { state.forced.value = !state.forced.value }, enabled = state.activity != null) {
        Icon(ImageVector.vectorResource(if (state.forced.value) R.drawable.material_symbol_fit else R.drawable.material_symbol_fullscreen),
            stringResource(if (state.forced.value) R.string.mobile_auto_rotate else R.string.mobile_force_landscape))
    }
}
