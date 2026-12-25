package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.hea.cli.mobile.ui.localization.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.hea.cli.mobile.app.LegalDocument
import com.hea.cli.mobile.app.LegalReading
import com.hea.cli.mobile.testhost.R

/** Explicitly opened public cloud page, independent of NAS consent and credentials. */
@Composable
internal fun LegalScreen(document: LegalDocument, documentUrl: String, reading: LegalReading? = null, back: () -> Unit) {
    var retry by remember(documentUrl) { mutableIntStateOf(0) }
    var failed by remember(documentUrl, retry) { mutableStateOf(false) }
    var loading by remember(documentUrl, retry) { mutableStateOf(true) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.mobile_back)) }
            Text(stringResource(if(document == LegalDocument.PRIVACY_POLICY) R.string.mobile_privacy else R.string.mobile_terms),
                Modifier.weight(1f).padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        }
        if (reading != null || documentUrl.startsWith("bundled://")) {
            val language = stringResource(R.string.mini_locale)
            val context = LocalContext.current
            val selected = reading ?: remember(documentUrl, language) {
                runCatching {
                    val texts = JSONObject(context.assets.open("legal-documents.json").bufferedReader().use { it.readText() })
                    val code = if (texts.has(language)) language else "en"
                    val text = texts.getJSONObject(code).getString(documentUrl.substringAfterLast('/'))
                    LegalReading(code, text.also { require(it.isNotBlank()) })
                }.getOrNull()
            }
            key(documentUrl, language, selected) {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                    if (isFlashNas && language != "en" && selected?.language == "en") {
                        Text(stringResource(R.string.mobile_legal_english), Modifier.padding(bottom = 12.dp))
                    }
                    Text(selected?.text ?: stringResource(R.string.mobile_legal_load_failed))
                }
            }
        } else if (failed) {
            Text(stringResource(R.string.mobile_legal_load_failed), Modifier.padding(16.dp))
            TextButton(onClick = { retry++ }) { Text(stringResource(R.string.mobile_retry)) }
        } else {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val scale = LocalConfiguration.current.fontScale
            key(documentUrl, retry) {
                AndroidView(factory = { context -> WebView(context).apply {
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.textZoom = (scale * 100).toInt()
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                            request?.url?.scheme != "https"
                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) { loading = true }
                        override fun onPageFinished(view: WebView?, url: String?) { loading = false }
                        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                            if (request?.isForMainFrame == true) { failed = true; loading = false }
                        }
                        override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                            if (request?.isForMainFrame == true) { failed = true; loading = false }
                        }
                        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                            handler?.cancel(); failed = true; loading = false
                        }
                    }
                    // No token/cookie injection from the NAS client. This is not a consent action.
                    loadUrl(documentUrl)
                } }, update = { it.settings.textZoom = (scale * 100).toInt() },
                    onRelease = { it.stopLoading(); it.destroy() }, modifier = Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}
