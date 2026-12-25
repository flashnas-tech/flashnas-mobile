package com.hea.cli.mobile.sdk.miniapp

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebResourceError
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.*
import com.hea.cli.mobile.miniapp.*
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CopyOnWriteArrayList

class MiniProbeActivity : Activity()

/** Actual supplied release bytes, real Android WebView/bridge, isolated test sandbox. */
@RunWith(AndroidJUnit4::class)
class MiniPublishedPageTest {
    @Test fun publishedManagementMountsThroughNativeBridge() = runBlocking {
        val i=InstrumentationRegistry.getInstrumentation()
        val context=i.context
        val packages=AndroidMiniPackages(context, AndroidNetworkMonitor(context,Logger("fixture",LogSink {})))
        val app=requireNotNull(packages.bundled("management")) { "Supply actual packages with -PminiTestAssets" }
        packages.stage(app.release.ui,MiniPackageSource.BUNDLED)
        packages.stage(app.release.app,MiniPackageSource.BUNDLED)
        val console=CopyOnWriteArrayList<String>()
        val calls=CopyOnWriteArrayList<String>()
        val resources=CopyOnWriteArrayList<String>()
        val activity=i.startActivitySync(Intent(context,MiniProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var view:MiniWebView
        lateinit var client:WebViewClient
        var created=false
        try {
            i.runOnMainSync {
                val bridge=MiniBridge("management","fixture",{"fixture"},MiniHost { op,params ->
                    calls += op+":"+(params["method"]?.jsonPrimitive?.content ?: "")
                    buildJsonObject { put("user",buildJsonObject {put("role","admin");put("userName","Fixture");put("nickname","Fixture")}) }
                },locale={"zh"},serverPlatform={com.hea.cli.mobile.client.ClientServerPlatform("macos","arm64")})
                view=MiniWebView(activity,app,packages,bridge)
                created=true
                val originalClient=view.webViewClient
                client=originalClient
                view.webViewClient=object:WebViewClient(){
                    override fun onPageFinished(web:WebView,url:String) = originalClient.onPageFinished(web,url)
                    override fun shouldOverrideUrlLoading(web:WebView,request:WebResourceRequest):Boolean = originalClient.shouldOverrideUrlLoading(web,request)
                    override fun onReceivedError(web:WebView,request:WebResourceRequest,error:WebResourceError) = originalClient.onReceivedError(web,request,error)
                    override fun onReceivedHttpError(web:WebView,request:WebResourceRequest,response:WebResourceResponse) = originalClient.onReceivedHttpError(web,request,response)
                    override fun shouldInterceptRequest(web:WebView,request:WebResourceRequest):WebResourceResponse? {
                        val response=originalClient.shouldInterceptRequest(web,request)
                        resources += "${request.method} ${request.url.path} ${response?.statusCode}"
                        return response
                    }
                }
                view.webChromeClient=object:WebChromeClient(){
                    override fun onConsoleMessage(message:ConsoleMessage):Boolean {
                        console += message.message();return true
                    }
                }
                activity.setContentView(view)
            }
            fun js(source:String):String {
                val done=CountDownLatch(1);val result=AtomicReference<String>()
                i.runOnMainSync {view.evaluateJavascript(source){result.set(it);done.countDown()}}
                assertTrue(done.await(5,TimeUnit.SECONDS));return result.get()
            }
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(12)
            var body=""
            do { Thread.sleep(200);body=js("document.body ? document.body.innerText : ''") } while(!body.contains("服务器信息") && System.nanoTime()<deadline)
            fun request(path:String,methodName:String="GET"):WebResourceResponse? {
                val request=object:WebResourceRequest {
                    override fun getUrl()=Uri.parse(path)
                    override fun isForMainFrame()=false
                    override fun isRedirect()=false
                    override fun hasGesture()=false
                    override fun getMethod()=methodName
                    override fun getRequestHeaders()=emptyMap<String,String>()
                }
                return client.shouldInterceptRequest(view,request)
            }
            val origin="https://${app.release.app.id}.mini.local"
            assertEquals(204,request("$origin/favicon.ico")?.statusCode)
            for((path,method) in listOf("$origin/missing.js" to "GET", "$origin/favicon.ico?x=1" to "GET",
                "https://other.mini.local/favicon.ico" to "GET", "$origin/favicon.ico" to "POST")) {
                assertEquals("$method $path",403,request(path,method)?.statusCode)
            }
            // Declared favicon must still follow the normal file inventory path.
            val declared=app.copy(release=app.release.copy(app=app.release.app.copy(
                files=app.release.app.files+MiniResource("favicon.ico","0".repeat(64),0))))
            lateinit var declaredView:MiniWebView
            lateinit var declaredClient:WebViewClient
            i.runOnMainSync {
                declaredView=MiniWebView(activity,declared,packages,
                    MiniBridge("management","fixture",{"fixture"},MiniHost { _,_ -> JsonNull }))
                declaredClient=declaredView.webViewClient
            }
            try {
                val missingDeclared=object:WebResourceRequest {
                    override fun getUrl()=Uri.parse("$origin/favicon.ico")
                    override fun isForMainFrame()=false
                    override fun isRedirect()=false
                    override fun hasGesture()=false
                    override fun getMethod()="GET"
                    override fun getRequestHeaders()=emptyMap<String,String>()
                }
                assertEquals(403,declaredClient.shouldInterceptRequest(declaredView,missingDeclared)?.statusCode)
            } finally { i.runOnMainSync { declaredView.release() } }
            val evidence="body=$body calls=$calls console=$console resources=$resources capabilities="+js("JSON.stringify({native:typeof MiniNative,hasOwn:typeof Object.hasOwn,lang:document.documentElement.lang})")
            java.io.File(context.getExternalFilesDir(null),"mini-webview-evidence.txt").writeText(evidence)
            assertTrue(evidence,body.contains("服务器信息"))
            assertTrue(evidence,calls.contains("rpc:management.overview"))
            assertTrue(evidence,console.isEmpty())
            assertTrue(evidence,resources.none { !it.endsWith(" 200") && !it.endsWith(" 204") })
        } finally {i.runOnMainSync {if(created)view.release();activity.finish()};packages.close()}
    }
}
