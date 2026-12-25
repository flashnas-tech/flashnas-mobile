package com.hea.cli.mobile.sdk.miniapp

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.webkit.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.File

@SuppressLint("SetJavaScriptEnabled")
class MiniWebView(context: Context, private val app: InstalledMiniApp, private val files: AndroidMiniPackages,
    private val bridge: MiniBridge, private val openExternal: (String) -> Unit = { url ->
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }, diagnosticSink: com.hea.cli.common.logging.LogSink = com.hea.cli.common.logging.LogSink {}) : WebView(context) {
    private val lifetime=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val log=com.hea.cli.common.logging.Logger("mobile.miniapp",diagnosticSink)
    private val identity=mapOf("miniAppId" to app.release.app.id,"version" to app.release.app.version)
    private val origin="https://${app.release.app.id}.mini.local"
    init {
        require(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) { "webview_update_required" }
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled=true
        settings.allowFileAccess=false;settings.allowContentAccess=false
        settings.domStorageEnabled=false;settings.databaseEnabled=false
        settings.javaScriptCanOpenWindowsAutomatically=false
        settings.setSupportMultipleWindows(false)
        settings.mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.mediaPlaybackRequiresUserGesture=true
        CookieManager.getInstance().setAcceptThirdPartyCookies(this,false)
        log.info("miniapp.webview_created",identity)
        webChromeClient=object:WebChromeClient(){
            override fun onConsoleMessage(message:ConsoleMessage):Boolean {
                if(message.messageLevel()==ConsoleMessage.MessageLevel.ERROR) {
                    // Console text may contain user data. Keep the known error class and
                    // declared source asset, never arbitrary console text or external URLs.
                    val code=when {
                        message.message().contains("operation_failed") -> "operation_failed"
                        message.message().contains("session_closed") -> "session_closed"
                        else -> "javascript_error"
                    }
                    log.warn("miniapp.script_failed",identity+mapOf("code" to code,"asset" to asset(message.sourceId()),"line" to message.lineNumber().toString()))
                }
                return true
            }
        }
        webViewClient=object:WebViewClient(){
            override fun onPageFinished(view:WebView,url:String) { log.info("miniapp.document_loaded",identity) }
            override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError) {
                log.warn("miniapp.resource_failed",identity+mapOf("code" to error.errorCode.toString(),"asset" to asset(request.url.toString())))
            }
            override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,response:WebResourceResponse) {
                log.warn("miniapp.resource_failed",identity+mapOf("httpStatus" to response.statusCode.toString(),"asset" to asset(request.url.toString())))
            }
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest): Boolean {
                val url=request.url.toString()
                if(request.isForMainFrame && request.hasGesture() && MiniExternalLinks.isAllowed(app.release.app.id,url)) {
                    try { openExternal(url) }
                    catch(_: Exception) { evaluateJavascript("window.dispatchEvent(new Event('mini-external-open-failed'))",null) }
                    return true
                }
                return url != "$origin/index.html"
            }
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse {
                val url=request.url
                if(request.method!="GET" || url.scheme!="https" || url.authority!=Uri.parse(origin).authority || url.query!=null) return denied()
                val path=url.path.orEmpty().removePrefix("/")
                if(!safeMiniPath(path))return denied()
                val shared=path.startsWith("shared/")
                val relative=if(shared)path.removePrefix("shared/") else path
                val bundle=if(shared)app.release.ui else app.release.app
                if(bundle.files.none{it.path==relative}) {
                    // Chromium probes a favicon even when the native host owns the app icon.
                    // Only the exact same-origin default icon is optional; all other assets
                    // still require the verified bundle manifest.
                    if(path=="favicon.ico")return WebResourceResponse("image/x-icon","UTF-8",204,"No Content",emptyMap(),ByteArrayInputStream(ByteArray(0)))
                    return denied()
                }
                val file=File(files.directory(bundle, app.storageRevision),relative)
                if(!file.isFile)return denied()
                val mime=when(file.extension){"html"->"text/html";"js"->"application/javascript";"css"->"text/css";"svg"->"image/svg+xml";"json"->"application/json";else->"application/octet-stream"}
                return WebResourceResponse(mime,"UTF-8",200,"OK",mapOf(
                    "Content-Security-Policy" to "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'none'; media-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
                    "X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store"),try { file.inputStream() } catch(e:java.io.IOException) {
                        log.warn("miniapp.resource_failed",identity+mapOf("code" to "resource_read_failed","asset" to asset(url.toString()),"type" to e.javaClass.simpleName));return denied()
                    })
            }
        }
        WebViewCompat.addWebMessageListener(this,"MiniNative",setOf(origin)){_,message,source,isMainFrame,reply ->
            if(!isMainFrame || source.toString()!=origin || message.data==null)return@addWebMessageListener
            lifetime.launch { val response=bridge.handle(message.data!!); if(isActive)reply.postMessage(response) }
        }
        loadUrl("$origin/index.html")
    }
    private fun asset(url:String):String {
        val uri=Uri.parse(url)
        if(uri.scheme!="https" || uri.authority!=Uri.parse(origin).authority)return "external"
        val path=uri.path.orEmpty().removePrefix("/")
        return if(app.release.app.files.any{it.path==path} || (path.startsWith("shared/") && app.release.ui.files.any{it.path==path.removePrefix("shared/")})) path else "undeclared"
    }
    private fun denied():WebResourceResponse {
        log.warn("miniapp.resource_denied",identity+mapOf("code" to "resource_denied"))
        return WebResourceResponse("text/plain","UTF-8",403,"Forbidden",emptyMap(),ByteArrayInputStream(ByteArray(0)))
    }
    fun back(exit: () -> Unit) {
        evaluateJavascript("""(() => { if (document.querySelector('.sheet')) { window.dispatchEvent(new KeyboardEvent('keydown', {key:'Escape'})); return true; } return !window.dispatchEvent(new Event('mini-back', {cancelable:true})); })()""") { handled -> if(handled != "true") exit() }
    }
    fun release(){bridge.close();lifetime.cancel();stopLoading();WebViewCompat.removeWebMessageListener(this,"MiniNative");destroy()}
}
