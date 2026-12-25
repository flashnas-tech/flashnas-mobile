package com.hea.cli.mobile.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.LocaleList
import androidx.activity.compose.setContent
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.window.Dialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AppLanguages
import com.hea.cli.mobile.testhost.BuildConfig
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.pluralStringResource
import com.hea.cli.mobile.ui.localization.stringResource
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Use real Compose windows without persisting settings or opening the browser. */
@RunWith(AndroidJUnit4::class)
class AppLanguageWindowTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val labels = listOf(R.string.mini_locale, R.string.mobile_computer_info, R.string.mobile_refresh,
        R.string.mobile_mini_redownload, R.string.mobile_rename, R.string.mobile_privacy, R.string.mobile_terms,
        R.string.mobile_feedback_message, R.string.mobile_feedback_app_logs, R.string.mobile_feedback_server_logs,
        R.string.mobile_feedback_consent, R.string.mobile_export_diagnostics, R.string.mobile_feedback_uploading,
        R.string.mobile_feedback_waiting_nas, R.string.mobile_submit_feedback, R.string.mobile_feedback_remove_title)

    private fun resourcesFor(tag: String) = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }
    ).resources

    @Composable
    private fun ReadLabels(result: AtomicReference<List<String>?>) {
        val strings = labels.map { stringResource(it) } + brandSupportTitle() + pluralStringResource(R.plurals.mobile_device_count, 2, 2)
        Text(strings.joinToString(" · "))
        SideEffect { result.set(strings) }
    }

    @Test fun openWindowsTrackTheSameChoiceAsTheirParent() = runBlocking {
        if (!isFlashNas) return@runBlocking
        val parent = AtomicReference<List<String>?>()
        val child = AtomicReference<List<String>?>()
        var tag by mutableStateOf("zh-CN")
        var window by mutableIntStateOf(0)
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AppLanguageResources(tag) {
                        MaterialTheme {
                            ReadLabels(parent)
                            when (window) {
                                0 -> Dialog(onDismissRequest = {}) { ReadLabels(child) }
                                1 -> DropdownMenu(expanded = true, onDismissRequest = {}) { ReadLabels(child) }
                                else -> PaneSheet(onDismiss = {}) { ReadLabels(child) }
                            }
                        }
                    }
                }
            }
            for (kind in 0..2) for (choice in AppLanguages.options.map { it.tag }) {
                val resources = resourcesFor(choice)
                val contact = com.hea.cli.mobile.client.BrandSupport.content(choice)?.labels?.get("title")
                    ?: resources.getString(R.string.mobile_feedback)
                val expected = labels.map { resources.getString(it) } + contact +
                    resources.getQuantityString(R.plurals.mobile_device_count, 2, 2)
                scenario.onActivity { window = kind; tag = choice }
                withTimeoutOrNull(5000) {
                    while (parent.get() != expected || child.get() != expected) delay(30)
                }
                assertEquals("parent, language=$choice", expected, parent.get())
                assertEquals("window=$kind, language=$choice", expected, child.get())
            }
        }
    }

    @Test fun guideFollowsApprovedDirectoriesAndDoesNotSendAccountData() {
        if (!isFlashNas) return
        for (option in AppLanguages.options) {
            val language = resourcesFor(option.tag).getString(R.string.mini_locale)
            assertEquals(if (option.resourceId == "zh-Hans") "zh" else option.resourceId, language)
            val uri = userGuideUri(language)
            if (language in BuildConfig.USER_GUIDE_LANGUAGES.split(',')) {
                assertEquals(BuildConfig.USER_GUIDE_URL + language + "/", uri.toString())
            } else {
                assertEquals(BuildConfig.USER_GUIDE_URL + "?lang=" + language, uri.toString())
            }
        }
    }
}
