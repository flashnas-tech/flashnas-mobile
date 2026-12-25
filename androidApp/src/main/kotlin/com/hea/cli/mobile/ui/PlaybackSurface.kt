package com.hea.cli.mobile.ui

import android.content.res.Configuration
import android.os.LocaleList
import android.view.ContextThemeWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hea.cli.mobile.media.AndroidPlayback
import com.hea.cli.mobile.media.PlaybackPhase
import com.hea.cli.mobile.testhost.R
import java.text.NumberFormat

/** Render the core player's asynchronous failure, including errors after load succeeds. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@Composable internal fun PlaybackSurface(player: AndroidPlayback, modifier: Modifier, showRates: Boolean = true, retry: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var menu by remember(player) { mutableStateOf(false) }
    var visible by remember(player) { mutableStateOf(true) }
    val state by player.state.collectAsState()
    val locale = appLocale()
    val rateFormat = remember(locale) { NumberFormat.getNumberInstance(locale) }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (state.phase == PlaybackPhase.FAILED) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.mobile_playback_failed), color = Color.White)
                if (retry != null) FilledTonalButton(onClick = retry) { Text(stringResource(R.string.mobile_retry)) }
            }
        } else {
            // Media3 inflates its controls from the window context. Rebind only
            // the view when its language changes, keeping the active player.
            key(locale) {
                AndroidView(factory = { context ->
                    val localized = if (!isFlashNas || context.resources.configuration.locales[0] == locale) context
                    else ContextThemeWrapper(context, 0).apply {
                        applyOverrideConfiguration(Configuration().apply { setLocales(LocaleList(locale)) })
                    }
                    androidx.media3.ui.PlayerView(localized).apply {
                        setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener {
                            visible = it == android.view.View.VISIBLE
                        })
                        setShowBuffering(androidx.media3.ui.PlayerView.SHOW_BUFFERING_NEVER)
                    }
                }, update = { it.player = player.nativePlayer() }, onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize())
            }
            if(state.phase == PlaybackPhase.PREPARING || state.phase == PlaybackPhase.BUFFERING) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(20.dp)) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = Color.White)
                    Text(stringResource(R.string.mobile_playback_loading), color = Color.White)
                }
            }
        }
        if ((visible || state.phase == PlaybackPhase.FAILED) && showRates) {
            Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                FilledTonalButton(onClick = { menu = true }) { Text("${rateFormat.format(state.speed)}×") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    for (rate in player.videoPolicy.rates) {
                        DropdownMenuItem(text = { Text("${rateFormat.format(rate)}×") },
                            onClick = { menu = false; scope.launch { player.speed(rate) } })
                    }
                    if (player.canAdapt) HorizontalDivider()
                    if (player.canAdapt) DropdownMenuItem(text = { Text(stringResource(if (player.videoPolicy.compatible) R.string.mobile_original_playback else R.string.mobile_compatible_playback)) },
                        onClick = { menu = false; scope.launch { player.switchSource(!player.videoPolicy.compatible) } })
                }
            }
        }
    }
}
