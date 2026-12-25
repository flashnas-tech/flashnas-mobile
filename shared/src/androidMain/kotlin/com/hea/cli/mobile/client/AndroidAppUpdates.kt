package com.hea.cli.mobile.client

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.hea.cli.mobile.app.*
import com.hea.cli.mobile.network.closeOwnedPoolOnIo
import com.hea.cli.mobile.network.interruptibleHttpRead
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class AppUpdateStage { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, PERMISSION, FAILED }
data class AppUpdatePresentation(val stage: AppUpdateStage = AppUpdateStage.IDLE,
    val release: ClientAppRelease? = null, val downloaded: Long = 0, val error: String? = null,
    val source: String? = null)

/** Platform file/installer adapter. Selection and response validation stay in common code. */
class AndroidAppUpdates(context: Context, private val runtime: AndroidClientRuntime,
    private val scope: CoroutineScope, private val checkIntervalMs: Long, private val provider: suspend () -> ClientAppUpdates) {
    private val context=context.applicationContext
    private val mutable=MutableStateFlow(AppUpdatePresentation())
    val state: StateFlow<AppUpdatePresentation> = mutable.asStateFlow()
    private var job: Job? = null
    @Volatile private var generation=0L
    private var selection: ClientAppUpdates?=null
    private var ready: File?=null
    private var lastContext: String?=null
    private var lastChecked=0L
    private val root=File(context.cacheDir,"mobile-client/app-update")
    private val http=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(20,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).build()
    init { require(checkIntervalMs > 0) }

    fun invalidate() {
        generation++; job?.cancel(); job=null; selection=null; ready?.delete(); ready=null
        lastContext=null; mutable.value=AppUpdatePresentation()
    }
    fun cancel() { invalidate() }
    private fun launch(operation:String, action: suspend (Long) -> Unit) {
        if(job?.isActive==true) return
        val ticket=generation
        job=scope.launch {
            val trace=RequestDiagnostics(com.hea.cli.common.logging.Logger("mobile.update",runtime.logs),UUID.randomUUID().toString(),"appUpdate.$operation","cloud")
            trace.started()
            try { action(ticket);trace.completed(mapOf("stage" to mutable.value.stage.name.lowercase())) }
            catch(e: CancellationException) {trace.failed(e);throw e }
            catch(e: Exception) {trace.failed(e);if(ticket==generation) mutable.value=mutable.value.copy(stage=AppUpdateStage.FAILED,
                error=(e as? ClientException)?.code ?: "update_failed") }
        }
    }
    private suspend fun guard(ticket: Long, selected: ClientAppUpdates) {
        currentCoroutineContext().ensureActive()
        if(ticket!=generation) fail("operation_cancelled")
        selected.checkCurrent()
        currentCoroutineContext().ensureActive()
        if(ticket!=generation) fail("operation_cancelled")
    }
    private suspend fun saveCheck(ticket: Long, selected: ClientAppUpdates, value: UpdateCheckState) {
        repeat(8) {
            val app=runtime.appStore.load().valueOrThrow()
            guard(ticket, selected)
            when(val saved=runtime.appStore.save(app.copy(update=value),app.revision)) {
                is Outcome.Success -> return
                is Outcome.Failure -> if(saved.reason!=ProtocolFailure.Conflict) saved.valueOrThrow()
            }
        }
        fail("operation_failed")
    }
    fun check(manual: Boolean) = launch("check") { ticket ->
        if(!manual && !runtime.businessNetworkAllowed()) return@launch
        val selected=provider(); val now=System.currentTimeMillis()
        val version=runtime.clientVersion()
        val checkKey=selected.contextKey+":"+version
        val previous=runtime.appStore.load().valueOrThrow().update
        if(!manual && ((lastContext==checkKey && now-lastChecked in 0 until checkIntervalMs) ||
            (previous.updatePlan==checkKey && previous.availableVersion==null && previous.nextCheckAtEpochMillis?.let {it>now && it-now<=checkIntervalMs}==true))) return@launch
        ready?.delete(); ready=null; selection=selected
        mutable.value=AppUpdatePresentation(AppUpdateStage.CHECKING)
        lastContext=checkKey; lastChecked=now
        try {
            val release=selected.query(version); guard(ticket,selected)
            saveCheck(ticket, selected, UpdateCheckState(lastCheckedAtEpochMillis=now,availableVersion=release?.version,
                updatePlan=checkKey,nextCheckAtEpochMillis=now+checkIntervalMs))
            guard(ticket,selected)
            mutable.value=AppUpdatePresentation(if(release==null) AppUpdateStage.CURRENT else AppUpdateStage.AVAILABLE,release,source=selected.resolvedSource)
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) {
            guard(ticket,selected)
            saveCheck(ticket, selected, UpdateCheckState(lastCheckedAtEpochMillis=now,updatePlan=checkKey,
                nextCheckAtEpochMillis=now+checkIntervalMs,lastFailureAtEpochMillis=now,
                failureCode=(e as? ClientException)?.code ?: "update_failed"))
            throw e
        }
    }
    fun download() = launch("download") { ticket ->
        val release=mutable.value.release ?: fail("unavailable")
        val selected=selection ?: fail("unavailable"); guard(ticket,selected)
        val trace=RequestDiagnostics(com.hea.cli.common.logging.Logger("mobile.update",runtime.logs),UUID.randomUUID().toString(),"appUpdate.downloadPackage","cloud",mapOf("version" to release.version,"channel" to if(release.test) "test" else "main","totalBytes" to release.size.toString()))
        var source = selected.resolvedSource
        mutable.value=AppUpdatePresentation(AppUpdateStage.DOWNLOADING,release,source=source)
        val file=withContext(Dispatchers.IO) {
            check(root.mkdirs() || root.isDirectory)
            // This directory contains only disposable installer files from this controller.
            root.listFiles()?.filter { it.isFile && it.extension == "apk" }?.forEach { it.delete() }
            File(root,UUID.randomUUID().toString()+".apk")
        }
        trace.started()
        try {
            withContext(Dispatchers.IO) {
                val urls = listOf(release.url) + release.alternateUrls
                for ((index, url) in urls.withIndex()) {
                    guard(ticket, selected)
                    runtime.networks.requireAccess()
                    try {
                        val offset = file.length()
                        if (offset == release.size) break
                        source = selected.sourceAt(index)
                        publicObject(http, url, source == "github", offset) { call, response ->
                            trace.received(response.code)
                            val body = response.body
                            val start = resumeOffset(offset, release.size, response.code,
                                response.headers.values("Content-Range"), body.contentLength())
                            val work = currentCoroutineContext()
                            interruptibleHttpRead(call::cancel) {
                                body.byteStream().use { input -> java.io.FileOutputStream(file, start > 0).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    var bytes = start
                                    var last = 0L
                                    while (true) {
                                        work.ensureActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        bytes += count
                                        if (bytes > release.size) fail("update_integrity")
                                        output.write(buffer, 0, count)
                                        val now = android.os.SystemClock.elapsedRealtime()
                                        if (now - last >= 100 || bytes == release.size) {
                                            if (ticket == generation) mutable.value = AppUpdatePresentation(
                                                AppUpdateStage.DOWNLOADING, release, bytes, source = source)
                                            last = now
                                        }
                                    }
                                    output.fd.sync()
                                    if (bytes < release.size) throw SourceUnavailable()
                                } }
                            }
                        }
                        break
                    } catch (_: SourceUnavailable) {
                        if (index == urls.lastIndex) fail(if (source == null) "update_download_failed" else "source_unavailable")
                    }
                }
                validateFile(file, release)
            }
            guard(ticket,selected); ready=file
            mutable.value=AppUpdatePresentation(AppUpdateStage.READY,release,release.size,source=source)
            trace.completed(mapOf("bytes" to release.size.toString()))
        } catch(error:Exception) {trace.failed(error);throw error} finally { if(ready!=file) file.delete() }
    }
    fun install() = launch("install") { ticket ->
        val selected=selection ?: fail("unavailable"); val release=mutable.value.release ?: fail("unavailable")
        val file=ready ?: fail("unavailable"); guard(ticket,selected)
        withContext(Dispatchers.IO) {
            validateFile(file, release)
        }
        guard(ticket,selected)
        if(Build.VERSION.SDK_INT>=26 && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            mutable.value=mutable.value.copy(stage=AppUpdateStage.PERMISSION); return@launch
        }
        val uri=FileProvider.getUriForFile(context,context.packageName+".hea.files",file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        mutable.value=mutable.value.copy(stage=AppUpdateStage.READY)
    }
    private suspend fun validateFile(file: File, release: ClientAppRelease) {
        if (file.length() != release.size) fail("update_integrity")
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                hash.update(buffer, 0, read)
            }
        }
        if (hash.digest().hex() != release.sha256) fail("update_integrity")
        validateApk(file, release)
        validateEmbeddedApk(file, release.embedded)
    }
    @Suppress("DEPRECATION")
    private fun validateApk(file: File, release: ClientAppRelease) {
        val pm=context.packageManager
        val flags=if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val incoming=pm.getPackageArchiveInfo(file.path,flags) ?: fail("update_invalid_apk")
        val current=pm.getPackageInfo(context.packageName,flags)
        val code=if(Build.VERSION.SDK_INT>=28) incoming.longVersionCode else incoming.versionCode.toLong()
        val oldCode=if(Build.VERSION.SDK_INT>=28) current.longVersionCode else current.versionCode.toLong()
        if(incoming.packageName!=context.packageName || incoming.versionName!=release.version ||
            code!=appVersionCode(release.version) || code<=oldCode) fail("update_identity")
        fun signatures(info: android.content.pm.PackageInfo): Set<String> =
            (if(Build.VERSION.SDK_INT>=28) info.signingInfo?.apkContentsSigners else info.signatures)
                ?.map {MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex()}?.toSet().orEmpty()
        val installed=signatures(current); if(installed.isEmpty() || signatures(incoming)!=installed) fail("update_signature")
    }
    private fun ByteArray.hex()=joinToString("") {"%02x".format(it)}
    fun close() { invalidate(); http.closeOwnedPoolOnIo() }
}
