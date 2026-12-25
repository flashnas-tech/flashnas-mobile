package com.hea.cli.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import com.hea.cli.mobile.client.AppUpdatePresentation
import com.hea.cli.mobile.client.AppUpdateStage
import com.hea.cli.mobile.client.UpdateOrigins
import com.hea.cli.mobile.client.androidReleaseNotes
import com.hea.cli.mobile.testhost.R

// A check or download can resolve to either mirror while the user's choice stays automatic.
internal fun AppUpdatePresentation.aboutSource(flashNas: Boolean, selected: String, sites: List<String>): String? =
    if (flashNas) downloadSourceSelection(selected, sites) else source

internal fun AppUpdatePresentation.showUpdateFailure(flashNas: Boolean, displayedSource: String?): Boolean =
    stage == AppUpdateStage.FAILED && !(flashNas && displayedSource == null && error == "source_disabled")

@Composable
internal fun AppUpdateControls(model: AppModel, app: AppModel.State) {
    val state by model.appUpdates.state.collectAsState()
    val sites = remember(app.miniTestUpdates) {
        if (isFlashNas) UpdateOrigins.available(app.miniTestUpdates) else emptyList()
    }
    val source = state.aboutSource(isFlashNas, app.updateSource, sites)
    val working=state.stage in setOf(AppUpdateStage.CHECKING,AppUpdateStage.DOWNLOADING)
    Column(Modifier.fillMaxWidth(), verticalArrangement=Arrangement.spacedBy(8.dp),
        horizontalAlignment = if (isFlashNas) Alignment.CenterHorizontally else Alignment.Start) {
        OutlinedButton(onClick={if(model.networkPermitted()) model.appUpdates.check(true)},enabled=!working) {
            Text(stringResource(if(state.stage==AppUpdateStage.CHECKING) R.string.mobile_app_update_checking else R.string.mobile_update_check))
        }
        if (isFlashNas || source != null) {
            Text(stringResource(R.string.mobile_source_label) + " · " + updateSourceName(source),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(state.stage==AppUpdateStage.CURRENT) Text(stringResource(R.string.mobile_app_update_current))
        state.release?.let { release ->
            Text(stringResource(R.string.mobile_app_update_available,release.version),style=MaterialTheme.typography.titleMedium)
            when(state.stage) {
                AppUpdateStage.DOWNLOADING -> {
                    val fraction = com.hea.cli.mobile.client.BrandMotion.progress(state.downloaded, release.size)?.toFloat()
                    key(release.version) { FlightProgress(fraction) }
                    Text(stringResource(R.string.mobile_app_update_progress,state.downloaded/1024,release.size/1024))
                    TextButton(onClick=model.appUpdates::cancel) {Text(stringResource(R.string.mobile_cancel))}
                }
                AppUpdateStage.READY,AppUpdateStage.PERMISSION -> {
                    if(state.stage==AppUpdateStage.PERMISSION) Text(stringResource(R.string.mobile_app_update_permission))
                    Button(onClick=model.appUpdates::install) {Text(stringResource(R.string.mobile_app_update_install))}
                }
                AppUpdateStage.AVAILABLE -> Button(onClick={if(model.networkPermitted()) model.appUpdates.download()}) {Text(stringResource(R.string.mobile_app_update_download))}
                else -> Unit
            }
            if (release.description.isNotBlank()) {
                val locale = appLocale().toLanguageTag()
                val notes = remember(release.description, locale) { androidReleaseNotes(release.description, locale) }
                Text(notes ?: stringResource(R.string.mobile_app_update_notes_unavailable),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (state.showUpdateFailure(isFlashNas, source)) Text(stringResource(when(state.error) {
            "update_integrity","update_invalid_apk","update_identity","update_signature" -> R.string.mobile_app_update_invalid
            "source_disabled" -> R.string.mobile_source_none
            "source_unavailable" -> R.string.mobile_source_unavailable
            "updates_paused" -> R.string.mobile_app_update_paused
            else -> R.string.mobile_app_update_failed
        }), color=MaterialTheme.colorScheme.error)
    }
}
