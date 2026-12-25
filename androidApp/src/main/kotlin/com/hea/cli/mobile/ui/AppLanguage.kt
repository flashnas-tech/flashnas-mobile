package com.hea.cli.mobile.ui

import android.content.res.Configuration
import android.os.LocaleList
import android.view.ContextThemeWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hea.cli.mobile.app.AppLanguage
import com.hea.cli.mobile.app.AppLanguages
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.LocalAppResources
import com.hea.cli.mobile.ui.localization.appResources
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.Locale

internal val LocalSelectedLanguage = compositionLocalOf<AppLanguage?> { null }
private val LocalSystemName = compositionLocalOf { "" }

@Composable
@ReadOnlyComposable
internal fun appLocale(): Locale = appResources().configuration.locales[0] ?: Locale.ENGLISH

/** Keep the Activity, navigation stack and session alive. Resolve only this
 * composition's resources, leaving Android and the system picker untouched. */
@Composable
internal fun AppLanguageProvider(model: AppModel, content: @Composable () -> Unit) {
    if (!isFlashNas) {
        content()
        return
    }
    val tag by model.languageTag.collectAsStateWithLifecycle()
    AppLanguageResources(tag, content)
}

@Composable
internal fun AppLanguageResources(tag: String?, content: @Composable () -> Unit) {
    val selected = AppLanguages.selected(tag)
    val base = LocalContext.current
    val configuration = LocalConfiguration.current
    val system = configuration.locales[0] ?: Locale.ENGLISH
    val matched = remember(system) { AppLanguages.match(system.toLanguageTag()) }
    val systemName = remember(system) {
        matched?.nativeName ?: system.getDisplayLanguage(system).ifBlank { system.toLanguageTag() }
    }
    val resourceTag = (selected ?: matched)?.tag ?: "en-US"
    val context = remember(base, configuration, resourceTag) {
        // Use an Activity-backed wrapper so intents and window services keep
        // working. Only override locales, preserving font scale and night mode.
        ContextThemeWrapper(base, 0).apply {
            applyOverrideConfiguration(Configuration().apply {
                setLocales(LocaleList(Locale.forLanguageTag(resourceTag)))
            })
        }
    }
    CompositionLocalProvider(
        LocalContext provides context,
        LocalConfiguration provides context.resources.configuration,
        LocalAppResources provides context.resources,
        LocalSelectedLanguage provides selected,
        LocalSystemName provides systemName,
        content = content,
    )
}

@Composable
internal fun LanguageChoices(model: AppModel, back: () -> Unit) {
    val selected = LocalSelectedLanguage.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun choose(tag: String?) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                val saved = model.selectLanguage(tag)
                ensureActive()
                if (saved) back() else failed = true
            } finally {
                saving = false
            }
        }
    }
    Column(Modifier.selectableGroup().padding(top = 8.dp, bottom = 24.dp)) {
        if (failed) Text(stringResource(R.string.mobile_failed), color = MaterialTheme.colorScheme.error)
        LanguageChoice(stringResource(R.string.mobile_follow_system), selected == null, !saving, LocalSystemName.current) {
            choose(null)
        }
        Spacer(Modifier.height(12.dp))
        AppLanguages.options.forEach { language ->
            LanguageChoice(language.nativeName, language == selected, !saving) { choose(language.tag) }
        }
    }
}

@Composable
private fun LanguageChoice(name: String, checked: Boolean, enabled: Boolean, system: String? = null, select: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
            .then(if (checked) Modifier.background(accent.copy(alpha = 0.10f)) else Modifier)
            .selectable(selected = checked, enabled = enabled, role = Role.RadioButton, onClick = select)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
            color = if (checked) accent else LocalContentColor.current)
        if (system != null) Text(system, Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (checked) Icon(ImageVector.vectorResource(R.drawable.material_symbol_check), null, Modifier.size(22.dp), tint = accent)
        else Spacer(Modifier.size(22.dp))
    }
}
