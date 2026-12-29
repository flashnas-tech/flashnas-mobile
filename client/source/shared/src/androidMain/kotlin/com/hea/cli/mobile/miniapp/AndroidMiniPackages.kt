package com.hea.cli.mobile.miniapp

import android.content.Context
import android.util.AtomicFile
import com.hea.cli.mobile.client.ClientException
import com.hea.cli.mobile.client.miniCandidateUnavailable
import com.hea.cli.mobile.client.ClientMiniUpdates
import com.hea.cli.mobile.client.ClientMiniPlan
import com.hea.cli.mobile.client.MiniObjectTransport
import com.hea.cli.mobile.client.requireIdentifier
import com.hea.cli.mobile.network.AndroidNetworkMonitor
import com.hea.cli.mobile.network.closeOwnedPoolOnIo
import com.hea.cli.mobile.network.awaitResponse
import com.hea.cli.mobile.network.interruptibleHttpRead
import okhttp3.OkHttpClient
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Bundled seeds and remote updates share one verified, immutable install store. */
class AndroidMiniPackages(context: Context, private val networks: AndroidNetworkMonitor,
    private val allowPreview: Boolean = false,
    private val cloudUpdates: (suspend () -> ClientMiniUpdates?)? = null,
    private val diagnosticSink: com.hea.cli.common.logging.LogSink = com.hea.cli.common.logging.LogSink {}) : MiniPackagePlatform {
    private var pendingCloud: Pair<InstalledMiniApp, ClientMiniPlan>? = null
    private val assets = context.applicationContext.assets
    private val root = File(context.filesDir, "mini-apps").apply { mkdirs() }
    private val cloudHttp = lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(30, TimeUnit.SECONDS).build()
    }
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private var stagingRevision: String? = null
    fun directory(bundle: MiniBundle, revision: String? = null): File {
        require(revision == null || revision.matches(Regex("[a-f0-9-]{36}"))) { "invalid_revision" }
        val fingerprint = sha(bundle.files.joinToString("\n") { "${it.path}:${it.sha256}" }.toByteArray()).take(20)
        return File(root, "${bundle.id}/${bundle.version}-$fingerprint${revision?.let { "-$it" }.orEmpty()}")
    }
    private fun decode(text: String, id: String, permitBundledPreview: Boolean = false): InstalledMiniApp {
        val envelope = Json.parseToJsonElement(text).jsonObject
        val payload = envelope.getValue("payload").jsonPrimitive.content
        val release = MiniRelease.parse(payload, id)
        require(!release.preview || allowPreview || permitBundledPreview) { "preview_not_allowed" }
        return InstalledMiniApp(release, payload)
    }
    // Cloud storage URLs follow the default network, just like App Cloud RPC.
    // HTTP is a transport scheme, not a requirement for Wi-Fi or a NAS LAN route.
    private suspend fun cloudBytes(url: String, limit: Int, proof: String): ByteArray = withContext(Dispatchers.IO) {
        val trace=com.hea.cli.mobile.client.RequestDiagnostics(com.hea.cli.common.logging.Logger("mobile.miniapp",diagnosticSink),UUID.randomUUID().toString(),"miniapp.download","cloud",mapOf("totalBytes" to limit.toString()))
        trace.started()
        try {
            networks.requireAccess()
            val call = cloudHttp.value.newCall(Request.Builder().url(url).header("x-flash-build-proof", proof).build())
            call.awaitResponse().use { response ->
                trace.received(response.code)
                if (response.code in setOf(401,403)) throw ClientException("feedback_cloud_rejected")
                if (!response.isSuccessful) {
                    if(response.code == 404 || response.code >= 500) throw MiniRepositoryUnavailable()
                    throw ClientException("invalid_response")
                }
                interruptibleHttpRead(call::cancel) {
                    val source = response.body?.source() ?: throw MiniRepositoryUnavailable()
                    source.request(limit.toLong() + 1)
                    require(source.buffer.size <= limit) { "resource_too_large" }
                    source.readByteArray().also {trace.completed(mapOf("bytes" to it.size.toString()))}
                }
            }
        } catch(e:Exception) {
            trace.failed(e)
            if(e is IOException) {currentCoroutineContext().ensureActive();throw MiniRepositoryUnavailable(e)}
            throw e
        }
    }
    override suspend fun latest(id: String): InstalledMiniApp = query(id, false)
    override suspend fun repairCandidate(id: String): InstalledMiniApp = query(id, true)
    private suspend fun query(id: String, fresh: Boolean): InstalledMiniApp = withContext(Dispatchers.IO) {
        pendingCloud = null
        val provider = cloudUpdates ?: throw MiniRepositoryUnavailable()
        val updates = provider() ?: throw MiniRepositoryUnavailable()
        val current = if (fresh) null else installed(id)
        val plan = try { updates.query(id, null, currentVersion = current?.release?.app?.version) }
            catch (e: IOException) { currentCoroutineContext().ensureActive(); throw MiniRepositoryUnavailable(e) }
            catch (e: ClientException) { if(e.miniCandidateUnavailable()) throw MiniRepositoryUnavailable(e) else throw e }
            ?: throw MiniRepositoryUnavailable()
        val transport = MiniObjectTransport(::cloudBytes)
        val app = decode(plan.read("$id/descriptor.json", transport).decodeToString(), id)
            .copy(cloud = MiniCloudReference(plan.packageId, updates.originHash, plan.label))
        plan.validateRelease(app.release)
        plan.checkCurrent()
        pendingCloud = app to plan
        app
    }
    private fun assetBytes(path: String, limit: Int): ByteArray = assets.open("mini-apps/$path").use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16*1024)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(output.size() + count <= limit) { "resource_too_large" }
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        require(bytes.size <= limit) { "resource_too_large" }
        bytes
    }
    override suspend fun bundled(id: String): InstalledMiniApp? = withContext(Dispatchers.IO) {
        require(id in MINI_APP_IDS)
        val raw = try { assetBytes("$id/latest.json", 128*1024) }
            catch (_: java.io.FileNotFoundException) { return@withContext null }
        // Previews remain debug-only even when distributed inside a host APK.
        val app = decode(raw.decodeToString(), id, permitBundledPreview = true)
        app.takeIf { !it.release.preview || allowPreview }
    }
    private fun complete(bundle: MiniBundle, revision: String? = null) = bundle.files.all { resource ->
        val file = File(directory(bundle, revision), resource.path)
        file.isFile && file.length() == resource.size.toLong() && sha(file.readBytes()) == resource.sha256
    }
    override suspend fun installed(id: String): InstalledMiniApp? = withContext(Dispatchers.IO) {
        installedRecord(id)?.takeIf { complete(it.release.app, it.storageRevision) && complete(it.release.ui, it.storageRevision) }
    }
    override suspend fun installedRecord(id: String): InstalledMiniApp? =
        try { presentationRecord(id) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }

    /** Unlike the loader fallback, a broken/unreadable index is not an absent app in the UI. */
    suspend fun presentationRecord(id: String): InstalledMiniApp? = withContext(Dispatchers.IO) {
        require(id in MINI_APP_IDS)
        val record = File(root, "$id-active.json")
        if (!record.exists() && !File(root, "$id-active.json.bak").exists()) return@withContext null
        run {
            val text = AtomicFile(record).openRead().use { it.readBytes().decodeToString() }
            val cloud = Json.parseToJsonElement(text).jsonObject["cloud"]?.takeUnless { it == JsonNull }?.jsonObject?.let {
                val packageId = it.getValue("packageId").jsonPrimitive.content
                val originHash = it.getValue("originHash").jsonPrimitive.content
                requireIdentifier(packageId)
                require(originHash.matches(Regex("[a-f0-9]{64}")))
                MiniCloudReference.parse(it)
            }
            val revision = Json.parseToJsonElement(text).jsonObject["storageRevision"]?.jsonPrimitive?.contentOrNull
            require(revision == null || revision.matches(Regex("[a-f0-9-]{36}")))
            decode(text, id).copy(cloud = cloud, storageRevision = revision)
        }
    }
    override suspend fun stage(bundle: MiniBundle, source: MiniPackageSource) = withContext(Dispatchers.IO) {
        val cloud = if (source == MiniPackageSource.REPOSITORY) {
            val pending = checkNotNull(pendingCloud) { "missing_cloud_plan" }
            require(bundle == pending.first.release.app || bundle == pending.first.release.ui) { "identity_mismatch" }
            pending.second.also { it.checkCurrent() }
        } else null
        if(complete(bundle, stagingRevision)) return@withContext
        val path = "${bundle.id}/${bundle.version}/bundle.zip"
        val archive = when (source) {
            MiniPackageSource.BUNDLED -> assetBytes(path, 16*1024*1024)
            MiniPackageSource.REPOSITORY -> cloud?.read(path, MiniObjectTransport(::cloudBytes)) ?: throw MiniRepositoryUnavailable()
        }
        val staging = File(root, ".stage-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val expected = bundle.files.associateBy { it.path }
            val seen = mutableSetOf<String>()
            ZipInputStream(archive.inputStream()).use { zip ->
                while(true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    val resource = expected[entry.name] ?: error("unexpected_resource")
                    require(!entry.isDirectory && safeMiniPath(entry.name) && seen.add(entry.name)) { "invalid_archive" }
                    val target = File(staging, entry.name).apply { parentFile?.mkdirs() }
                    target.outputStream().use { output ->
                        val buffer = ByteArray(16*1024); var total = 0
                        while(true) { currentCoroutineContext().ensureActive(); val count=zip.read(buffer); if(count<0)break;total+=count;require(total<=resource.size);output.write(buffer,0,count) }
                        require(total == resource.size)
                    }
                    require(sha(target.readBytes()) == resource.sha256) { "invalid_digest" }
                }
            }
            require(seen == expected.keys) { "incomplete_archive" }
            cloud?.checkCurrent()
            val target = directory(bundle, stagingRevision); target.parentFile?.mkdirs()
            if(target.exists()) target.deleteRecursively() // Only this corrupt immutable bundle, never active account data.
            check(staging.renameTo(target)) { "install_failed" }
        } finally { staging.deleteRecursively() }
    }
    override suspend fun stageFresh(app: InstalledMiniApp): InstalledMiniApp = withContext(Dispatchers.IO) {
        check(stagingRevision == null) { "repair_busy" }
        val fresh = app.copy(storageRevision = UUID.randomUUID().toString())
        stagingRevision = fresh.storageRevision
        val log = com.hea.cli.common.logging.Logger("mobile.miniapp", diagnosticSink)
        val context = mapOf("miniAppId" to app.release.app.id, "version" to app.release.app.version)
        log.info("miniapp.repair_stage_started", context)
        try {
            stage(app.release.ui, MiniPackageSource.REPOSITORY)
            log.info("miniapp.repair_shared_verified", context)
            stage(app.release.app, MiniPackageSource.REPOSITORY)
            log.info("miniapp.repair_app_verified", context)
            fresh
        } catch (e: Exception) {
            withContext(NonCancellable) { discardFresh(fresh) }
            throw e
        } finally { stagingRevision = null }
    }
    override suspend fun discardFresh(app: InstalledMiniApp) = withContext(Dispatchers.IO) {
        val revision = requireNotNull(app.storageRevision)
        // Cancellation can arrive after AtomicFile committed but before withContext returns.
        // Never remove that now-active generation.
        if (installedRecord(app.release.app.id)?.storageRevision == revision) return@withContext
        // Only the unpublished generation owned by this repair. Shared baseline stays intact.
        for (bundle in listOf(app.release.app, app.release.ui)) {
            val target = directory(bundle, revision)
            if (target.exists() && !target.deleteRecursively()) {
                com.hea.cli.common.logging.Logger("mobile.miniapp", diagnosticSink).warn(
                    "miniapp.repair_cleanup_failed", mapOf("miniAppId" to app.release.app.id))
            }
        }
    }
    override suspend fun activate(app: InstalledMiniApp) = withContext(Dispatchers.IO) {
        check(complete(app.release.app, app.storageRevision) && complete(app.release.ui, app.storageRevision))
        currentCoroutineContext().ensureActive()
        if (app.cloud != null) {
            val pending = checkNotNull(pendingCloud) { "missing_cloud_plan" }
            require(pending.first == app.copy(storageRevision = null)) { "identity_mismatch" }
            pending.second.checkCurrent()
        }
        val pointer=AtomicFile(File(root,"${app.release.app.id}-active.json"))
        val output=pointer.startWrite()
        try {
            output.write(buildJsonObject {
                put("payload", app.payload)
                app.storageRevision?.let { put("storageRevision", it) }
                app.cloud?.let { cloud -> put("cloud", cloud.json()) }
            }.toString().toByteArray())
            pointer.finishWrite(output)
        }
        catch(e:Exception){pointer.failWrite(output);throw e}
    }
    fun close() {
        if (cloudHttp.isInitialized()) cloudHttp.value.closeOwnedPoolOnIo()
    }
}
