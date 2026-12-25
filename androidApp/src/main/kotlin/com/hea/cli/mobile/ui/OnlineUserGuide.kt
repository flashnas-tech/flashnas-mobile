package com.hea.cli.mobile.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import com.hea.cli.mobile.testhost.BuildConfig
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.ui.localization.stringResource

internal fun userGuideUri(language: String): Uri {
    val base = Uri.parse(BuildConfig.USER_GUIDE_URL).buildUpon()
    // Directory names come from the guide publisher, independently of legal texts.
    return if (language in BuildConfig.USER_GUIDE_LANGUAGES.split(',')) {
        base.appendPath(language).appendPath("").build()
    } else {
        base.appendQueryParameter("lang", language).build()
    }
}

@Composable
internal fun userGuideAction(): () -> Unit {
    val context = LocalContext.current
    val language = if (isFlashNas) stringResource(R.string.mini_locale)
        else LocalConfiguration.current.locales[0].toLanguageTag()
    val loadFailed = stringResource(R.string.mobile_guide_open_failed)
    return {
        if (BuildConfig.USER_GUIDE_URL.isNotBlank()) {
            val uri = userGuideUri(language)
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, loadFailed, Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                Toast.makeText(context, loadFailed, Toast.LENGTH_LONG).show()
            }
        }
    }
}
