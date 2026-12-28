package com.hea.cli.mobile.miniapp

import android.content.Context
import android.util.Xml
import android.util.AtomicFile
import org.xmlpull.v1.XmlPullParser
import com.hea.cli.common.storage.AccountStorage
import com.hea.cli.common.logging.Logger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.TimeUnit

internal fun syncMobileId(context: Context, accountScope: com.hea.cli.common.scope.AccountScope): String? {
    val systemId = android.provider.Settings.Secure.getString(
        context.contentResolver, android.provider.Settings.Secure.ANDROID_ID
    ) ?: return null
    if (!systemId.matches(Regex("[0-9a-fA-F]{1,16}")) || systemId.all { it == '0' } ||
        systemId.equals("9774d56d682e549c", ignoreCase = true)) return null
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    for (part in listOf("FlashNAS.sync.mobile.v1", systemId.lowercase(), accountScope.server.deviceId, accountScope.userId)) {
        val bytes = part.encodeToByteArray()
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
}

/** Executes only the APK-installed PIE library. Never downloads executable code. */
internal class AndroidSyncNative(context: Context, locations: AccountStorage,
    private val log: Logger,
    private val activity: () -> com.hea.cli.mobile.interaction.AndroidActivityGateway,
    private val checkSession: suspend () -> Unit,
    internal val diagnosticOutput: ((String)->Unit)? = null,
    private val syncAccount: () -> com.hea.cli.mobile.network.AndroidTailcatAccount? = { null },
    private val retainedRoot: File? = null) : SyncNative, SyncSummaryNative {
    private val accountStorage = locations
    internal val accountScope = locations.scope
    override val mobileId: String? by lazy { syncMobileId(context, accountScope) }
    internal fun retainedEngine(directory: File) =
        AndroidSyncNative(context, accountStorage, log, { error("capability_denied") }, checkSession, retainedRoot = directory)
    private val context=context.applicationContext
    private val binary = File(context.applicationInfo.nativeLibraryDir,"libflashnas_syncthing.so")
    // Android may expose the same private sandbox through /data/data and /data/user/0.
    // Normalize the trusted account base once, then reject redirects inside sync.
    private val root=retainedRoot ?: File(File(locations.root.value).canonicalFile,"sync")
    private var selected: String? = null
    internal var legacyFolder: String? = null
        private set
    private var selectionLoaded = false
    private val folderRoot get() = selected?.let(::home) ?: root
    private fun home(id:String) = if(id==legacyFolder) root else File(root,if(locations.isGuest(id)) "shared-folders/$id" else "folders/$id")
    internal val locations=AndroidSyncLocations(this.context,root.path)
    private val external get()=selected?.let{locations.binding(it)}
    private val files get() = external?.get("path")?.jsonPrimitive?.content?.let(::File) ?: File(folderRoot,"files")
    override suspend fun location():JsonObject=withContext(Dispatchers.IO){
        val b=external
        buildJsonObject {
            put("locationSupported",true)
            put("locationBound",b!=null||rootBinding.baseFile.exists())
            if(b!=null)put("localPath",b.getValue("path"))
            else if(rootBinding.baseFile.exists())put("privateLocation",true)
        }
    }
    override suspend fun directories(path:String,page:Int,requestPermission:Boolean):JsonObject =
        reviewedDirectories(path,page,requestPermission) { _,_ -> false }

    internal suspend fun reviewedDirectories(path:String,page:Int,requestPermission:Boolean,
        sharedAllowed:suspend (JsonObject,JsonObject)->Boolean):JsonObject {
        checkSession()
        creation = null
        if(requestPermission)check(activity().requestSyncStorage()){"sync_storage_permission_required"}
        checkSession();return withContext(Dispatchers.IO){
            val trace = kotlinx.coroutines.currentCoroutineContext()[SyncSelectionTrace]
            val result=locations.browse(path,page,trace,onCandidate = { identity ->
                selected?.let { id -> remember(Directory(id, path, identity)) }
            }) {
                savedFolderIds().associateWith { id -> File(home(id),"root-binding.json") }
            }
            val id=result["registeredFolderId"]?.jsonPrimitive?.content ?: return@withContext result
            // A revoked folder can still have a private binding and a pause-only
            // state file. Read only this candidate without changing the selection.
            val record=try {
                val file=File(home(id),"state.json")
                check(file.canonicalFile==file.absoluteFile && file.isFile)
                val saved=Json.parseToJsonElement(file.readText()).jsonObject
                val row=requireNotNull(locations.binding(id))
                check(row["path"] == result["path"])
                check(if ("members" in row) sharedAllowed(row,saved) else "sharedGrant" !in saved)
                saved.phoneRecord(id).also { record ->
                    if (record == null) trace?.record(when {
                        "pendingRevoke" in saved || "leaving" in saved -> "revocation_pending"
                        "pending" in saved -> "unverified_request"
                        else -> "state_unverified"
                    }, true)
                }
            } catch(cancel:CancellationException) { throw cancel }
              catch(_:Exception) { trace?.record("binding_unreadable",true); null }
            checkSession()
            if (record != null) JsonObject(result + ("reviewPhone" to JsonPrimitive(true)))
            else JsonObject((result-"registeredFolderId")+buildJsonObject {
                put("canSelect",false);put("rootConflict","mismatch")
            })
        }
    }
    private data class Directory(val folder: String, val path: String, val identity: String)
    private data class Creation(val ticket: String, val parent: Directory)
    private var creation: Creation? = null
    // Browse may visit several directories before the user returns to an earlier
    // selection. A missing proof requires reselection, never a path-only bind.
    private val candidates = linkedMapOf<Pair<String, String>, String>()
    private fun remember(directory: Directory) {
        val key = directory.folder to directory.path
        candidates.remove(key)
        candidates[key] = directory.identity
        if (candidates.size > 64) candidates.remove(candidates.keys.first())
    }

    private suspend fun unboundFolder(): String {
        checkSession()
        val id = selected ?: error("invalid_sync_folder")
        check(external == null && !rootBinding.baseFile.exists() && saved()?.let {
            "enrollment" in it || "pending" in it || "pendingRevoke" in it
        } != true) { "sync_location_already_bound" }
        return id
    }

    override suspend fun creationParent(path: String, page: Int, requestPermission: Boolean): JsonObject {
        creation = null
        checkSession()
        if (requestPermission) check(activity().requestSyncStorage()) { "sync_storage_permission_required" }
        return withContext(Dispatchers.IO) {
            val id = unboundFolder()
            val listing = locations.browse(path, page, forCreation = true)
            if (path.isEmpty()) return@withContext listing
            val proof = try { locations.creationParent(path) } catch (e: IllegalStateException) {
                if (e.message != "sync_location_overlap" && e.message != "sync_foreign_root") throw e
                return@withContext JsonObject(listing + ("rootConflict" to JsonPrimitive("occupied")))
            }
            checkSession()
            val ticket = newOperationId()
            creation = Creation(ticket, Directory(id, path, proof))
            JsonObject(listing + ("parentTicket" to JsonPrimitive(ticket)))
        }
    }

    override suspend fun createDirectory(path: String, name: String): JsonObject = withContext(Dispatchers.IO) {
        val id = unboundFolder()
        val parent = creation?.takeIf { it.ticket == path && it.parent.folder == id }?.parent
            ?: error("sync_location_required")
        creation = null
        checkSession()
        val (child, identity) = locations.create(id, parent.path, parent.identity, name)
        checkSession()
        remember(Directory(id, child, identity))
        buildJsonObject { put("path", child); put("pathLabel", name); put("canSelect", true) }
    }

    override suspend fun setLocation(path:String,acceptExisting:Boolean, previousMarker:String?):JsonObject=withContext(Dispatchers.IO){
        checkSession();val id=selected?:error("invalid_sync_folder")
        check(saved()?.let{it["enrollment"]!=null||it["pending"]!=null||it["pendingRevoke"]!=null}!=true){"sync_location_already_bound"}
        check(!rootBinding.baseFile.exists()||external!=null){"sync_location_already_bound"}
        val proof = candidates[id to path] ?: error("sync_location_required")
        locations.bind(id, path, acceptExisting, previousMarker, proof)
        candidates.keys.removeAll { it.first == id }
        creation = null
        log.info("sync.location_bound",mapOf("folderId" to id,"storage" to "shared"))
        location()
    }
    private val config=File(root,"config")
    private val database=File(root,"database")
    private val state get() = AtomicFile(File(folderRoot,"state.json"))
    internal val rootBinding get() = AtomicFile(File(folderRoot,"root-binding.json"))
    private var engineLock:java.nio.channels.FileLock?=null
    private var lockFile:java.io.RandomAccessFile?=null
    private var process:Process?=null
    private var origin=""
    private var apiKey=""
    private var identity=""
    private val control = AndroidSyncControl(log, ::call, checkSession)
    private val health = AndroidSyncFolderHealth(log)
    private data class Applied(val enrollment: JsonObject, val paused: Boolean, val direct: AndroidSyncDirect?) {
        fun projected() = direct?.project(enrollment) ?: enrollment
    }
    private val enrollments=mutableMapOf<String,Applied>()
    private var bridge:com.hea.cli.mobile.network.AndroidSyncBridge?=null
    private var bridgeOwner:com.hea.cli.mobile.network.AndroidTailcatAccount?=null
    private var appliedBridgeAddress:String?=null
    private suspend fun bridgeAddress():String? {
        val owner=syncAccount()
        if(owner !== bridgeOwner) {
            bridge?.close();bridge=null;bridgeOwner=null
            if(owner!=null) {
                bridge=com.hea.cli.mobile.network.AndroidSyncBridge(
                    transfer={ block -> checkSession();owner.useSync(block) },
                    observe={ stage, failure ->
                        val fields = mapOf("endpointTransport" to "TAILCAT", "bridgeStage" to stage)
                        if (failure == null) log.info("sync.transport_connected", fields)
                        else log.warn("sync.transport_failed", fields + ("code" to failure))
                    })
                bridgeOwner=owner
            }
        }
        return bridge?.address
    }
    private suspend fun refreshBridge() {
        if(enrollments.isEmpty())return
        val address=bridgeAddress()
        if(address==appliedBridgeAddress)return
        control.update { value ->
            SyncEngineConfiguration.refreshAddresses(value,enrollments.values.map { it.projected() },address)
        }
        appliedBridgeAddress=address
        log.info("sync.bridge_configured",mapOf("enabled" to (address!=null).toString()))
    }
    private val applied get() = (selected ?: legacyFolder ?: enrollments.keys.singleOrNull())?.let(enrollments::get)
    private val enrollment get() = applied?.enrollment
    private val http=OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .connectTimeout(3,TimeUnit.SECONDS).callTimeout(10,TimeUnit.SECONDS).build()
    override val available get()=binary.isFile&&binary.canExecute()
    override val deviceName get()=android.os.Build.MODEL.take(120).ifBlank {"Android"}
    override fun newOperationId()=UUID.randomUUID().toString()
    override suspend fun select(folderId:String?) = withContext(Dispatchers.IO) {
        if(!selectionLoaded) {
            val legacy=AtomicFile(File(root,"state.json"))
            if(legacy.baseFile.exists()) {
                val value=Json.parseToJsonElement(legacy.openRead().bufferedReader().use{it.readText()}).jsonObject
                legacyFolder=(value["enrollment"] as? JsonObject)?.get("folderId")?.jsonPrimitive?.content
            }
            // Keep the original directory mapping after leave/rejoin as well.
            val mapping=AtomicFile(File(root,"legacy-folder.json"))
            if(mapping.baseFile.exists()) legacyFolder=Json.parseToJsonElement(mapping.openRead().bufferedReader().use{it.readText()}).jsonObject.getValue("folderId").jsonPrimitive.content
            else legacyFolder?.let { id ->
                val out=mapping.startWrite()
                try {out.write(buildJsonObject{put("folderId",id)}.toString().toByteArray());mapping.finishWrite(out)}catch(e:Exception){mapping.failWrite(out);throw e}
            }
            selectionLoaded=true
        }
        require(folderId==null || folderId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {"invalid_sync_folder"}
        selected=folderId
        check(folderRoot.canonicalFile==folderRoot.absoluteFile) {"sync_root_changed"}
    }
    private fun savedFolderIds():List<String> {
        val ids=File(root,"folders").listFiles()?.filter{it.isDirectory && File(it,"state.json").isFile && it.name.matches(Regex("[A-Za-z0-9_-]{1,128}"))}?.map{it.name}.orEmpty()
        val guests=locations.groups().map { it.getValue("folderId").jsonPrimitive.content }
            .filter { locations.isGuest(it) && File(home(it),"state.json").isFile }
        return (ids+guests+listOfNotNull(legacyFolder)).distinct()
    }
    override suspend fun folders():List<String> = withContext(Dispatchers.IO) {
        val previous=selected;select(previous)
        savedFolderIds()
    }
    override suspend fun saved():JsonObject?=withContext(Dispatchers.IO){
        if(!state.baseFile.exists()) null else Json.parseToJsonElement(state.openRead().bufferedReader().use{it.readText()}).jsonObject
    }
    override suspend fun save(value:JsonObject)=withContext(Dispatchers.IO){
        check(folderRoot.isDirectory||folderRoot.mkdirs()){"sync_storage_unavailable"}
        val out=state.startWrite();try{out.write(value.toString().toByteArray());state.finishWrite(out)}catch(e:Exception){state.failWrite(out);throw e}
    }
    internal suspend fun ensureFiles()=withContext(Dispatchers.IO){
        check(folderRoot.canonicalFile==folderRoot.absoluteFile) {"sync_root_changed"}
        check(folderRoot.isDirectory||folderRoot.mkdirs()) {"sync_storage_unavailable"}
        val bindingLocation=external
        if (retainedRoot != null) {
            check(bindingLocation?.get("retained") == JsonPrimitive(true) &&
                bindingLocation["certificate"] == JsonPrimitive(retainedRoot.name) &&
                bindingLocation["anchor"] == JsonPrimitive(locations.key(requireNotNull(selected))) &&
                rootBinding.baseFile.isFile) { "sync_root_changed" }
        }
        val previousBinding=if(rootBinding.baseFile.exists()) Json.parseToJsonElement(rootBinding.openRead().bufferedReader().use{it.readText()}).jsonObject else null
        val markerProof=previousBinding?.takeIf{it["initialized"]?.jsonPrimitive?.boolean==true}?.get("marker")?.jsonPrimitive?.content
        val sharedId = bindingLocation?.let { requireNotNull(selected) }
        val files = if (sharedId != null) {
            locations.verify(sharedId,markerProof).also {
                check(bindingLocation["path"] == JsonPrimitive(it.absolutePath)) { "sync_root_changed" }
            }
        } else {
            check(selected==null||selected==legacyFolder||rootBinding.baseFile.exists()){"sync_location_required"}
            File(folderRoot,"files")
        }
        val marker = File(files,".stfolder/flashnas-root")
        fun identity():String {
            check(files.isDirectory && files.canonicalFile==files.absoluteFile) {"sync_root_missing"}
            return AndroidSyncIdentity.read(context,files).first
        }
        fun writeBinding(value:JsonObject) {
            val out=rootBinding.startWrite()
            try{out.write(value.toString().toByteArray());rootBinding.finishWrite(out)}catch(e:Exception){rootBinding.failWrite(out);throw e}
        }
        var binding=previousBinding ?: run {
            val existing=saved()
            check(existing?.get("enrollment") !is JsonObject &&
                (bindingLocation?.get("members")==null || existing==null)) {"sync_root_missing"}
            if(bindingLocation==null)check(files.isDirectory||files.mkdirs()) {"sync_storage_unavailable"}
            else check(files.isDirectory){"sync_root_missing"}
            val adopted=(bindingLocation?.get("adoptMarker") ?: bindingLocation?.get("marker"))?.jsonPrimitive?.content
            if(adopted!=null){
                check(locations.previousMarker(files)==adopted) {"sync_foreign_root"}
            }else check(!marker.parentFile!!.exists()) {"sync_foreign_root"}
            buildJsonObject{put("identity",identity());put("marker",adopted?:UUID.randomUUID().toString());put("initialized",adopted!=null)}.also(::writeBinding)
        }
        val expectedIdentity=binding.getValue("identity").jsonPrimitive.content
        val currentIdentity=AndroidSyncIdentity.verified(context,files,expectedIdentity,markerProof)
        if(currentIdentity!=expectedIdentity) {
            binding=JsonObject(binding+("identity" to JsonPrimitive(currentIdentity)))
            writeBinding(binding)
            log.info("sync.root_identity_upgraded",mapOf("folderId" to (selected?:"")))
        }
        if(binding["initialized"]?.jsonPrimitive?.boolean==false) {
            // Durable initial intent can complete after interruption. An established
            // binding must never recreate a marker or a missing directory.
            check(marker.parentFile!!.canonicalFile==marker.parentFile!!.absoluteFile) {"sync_root_changed"}
            check(marker.parentFile!!.isDirectory||marker.parentFile!!.mkdir()) {"sync_storage_unavailable"}
            if(!marker.exists()) {
                check(marker.parentFile!!.list()?.isEmpty()==true) {"sync_foreign_root"}
                val pending=AtomicFile(marker);val out=pending.startWrite()
                try{out.write(binding.getValue("marker").jsonPrimitive.content.toByteArray());pending.finishWrite(out)}catch(e:Exception){pending.failWrite(out);throw e}
            }
        }
        check(marker.isFile && marker.length()<=64 && marker.canonicalFile==marker.absoluteFile && marker.readText()==binding.getValue("marker").jsonPrimitive.content) {"sync_root_missing"}
        if(binding["initialized"]?.jsonPrimitive?.boolean==false)writeBinding(JsonObject(binding+("initialized" to JsonPrimitive(true))))
        if(bindingLocation?.containsKey("adoptMarker")==true)locations.finishAdoption(selected!!)
        AndroidSyncRoot(files.absolutePath, sharedId)
    }
    /** Only recover folder IDs and paths. The account restores peer trust after validating each root. */
    private fun indexedFolders(file: AtomicFile): Map<String, String> {
        val input = try {
            file.openRead()
        } catch (e: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return emptyMap()
        }
        return input.use { stream ->
            val parser = Xml.newPullParser()
            parser.setInput(stream, null)
            check(parser.nextTag() == XmlPullParser.START_TAG && parser.name == "configuration")
            val folders = mutableMapOf<String, String>()
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType == XmlPullParser.START_TAG && parser.depth == 2 && parser.name == "folder") {
                    val id = requireNotNull(parser.getAttributeValue(null, "id"))
                    val path = requireNotNull(parser.getAttributeValue(null, "path"))
                    check(folders.put(id, path) == null)
                }
            }
            folders
        }
    }
    override suspend fun start():String=withContext(Dispatchers.IO){
        check(available){"sync_engine_unavailable"}
        check(selected?.let(locations::isGuest)!=true) { "sync_identity_mismatch" }
        ensureFiles()
        if(process?.isAlive==true)return@withContext identity
        if(process!=null || engineLock!=null)shutdown()
        check(root.isDirectory||root.mkdirs()) {"sync_storage_unavailable"}
        val lock=java.io.RandomAccessFile(File(root,"engine.lock"),"rw")
        try { engineLock=lock.channel.tryLock() ?: error("sync_engine_in_use");lockFile=lock }
        catch(error:Exception){lock.close();throw error}
        try {
        ensureFiles()
        // A crash may have left the only index at its new address just before registry
        // publication. Never start the old identity with an empty replacement index.
        check(config.canonicalFile == config && database.canonicalFile == database)
        if (retainedRoot != null) {
            check(config.isDirectory && database.isDirectory && certificate() == retainedRoot.name)
        } else {
            if (File(config, "cert.pem").exists()) {
                val retained = retainedSyncRoot(context.noBackupFilesDir, certificate())
                check(!File(retained, "database").exists()) { "sync_identity_changed" }
            }
            check(config.isDirectory || config.mkdirs())
            check(database.isDirectory || database.mkdirs())
        }
        val api=ServerSocket(0,0,java.net.InetAddress.getLoopbackAddress()).use{it.localPort}
        val port=ServerSocket(0).use{it.localPort}
        apiKey=UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","")
        origin="http://127.0.0.1:$api"
        // Start unpaired on every launch. Persisted trust is applied only by the account coordinator.
        val conf=AtomicFile(File(config,"config.xml"))
        val folders = if (retainedRoot == null) indexedFolders(conf) else {
            locations.groups().filter { it["retained"] == JsonPrimitive(true) &&
                it["certificate"] == JsonPrimitive(retainedRoot.name) }.associate {
                it.getValue("folderId").jsonPrimitive.content to it.getValue("path").jsonPrimitive.content
            }.also { check(requireNotNull(selected) in it.keys) { "sync_root_changed" } }
        }
        val xml=SyncEngineSecurity.configuration(api,port,apiKey,folders)
        val output=conf.startWrite()
        try{output.write(xml.toByteArray());conf.finishWrite(output)}catch(e:Exception){conf.failWrite(output);throw e}
        val builder=ProcessBuilder(binary.absolutePath,"--config",config.absolutePath,"--data",database.absolutePath,"serve","--no-browser","--no-upgrade","--no-restart","--internal-inner-process","--log-file=-").redirectErrorStream(true)
        builder.environment().keys.removeAll { !SyncEngineSecurity.inheritedVariableAllowed(it) }
        val child=builder.start()
        process=child
        // Drain continuously. Never put raw engine lines (paths, peer names) into feedback.
        // A blocking pipe read cannot be a child of AccountResources.lifetime: account
        // shutdown joins that scope before closing resources and would deadlock here.
        kotlin.concurrent.thread(isDaemon=true,name="flashnas-sync-output") {
            try{child.inputStream.bufferedReader().use{reader->while(true){val line=reader.readLine()?:break;diagnosticOutput?.invoke(line)}}}catch(_:java.io.IOException){}
        }
        try {
            withTimeout(30_000){
                while(true){
                    check(child.isAlive) { "sync_engine_exited" }
                    val status=try{call("GET","system/status")}catch(e:CancellationException){throw e}catch(_:Exception){null}
                    if(status!=null){identity=status.getValue("myID").jsonPrimitive.content;break}
                    delay(100)
                }
            }
            verifyControlBoundary()
            log.info("sync.engine_started",mapOf("phase" to "ready"));identity
        } catch(e:Exception){shutdown();throw e}
        } catch(e:Exception){shutdown();throw e}
    }
    private fun verifyControlBoundary() {
        val requests=listOf(
            Request.Builder().url("$origin/rest/config"),
            Request.Builder().url("$origin/rest/config").header("X-API-Key","invalid-probe-key"),
            Request.Builder().url("$origin/rest/config").header("Authorization",Credentials.basic(SyncEngineSecurity.lockedUser,SyncEngineSecurity.lockedPassword)),
            Request.Builder().url("$origin/rest/config").header("X-API-Key",apiKey).header("Host","untrusted.invalid")
        )
        for(request in requests) http.newCall(request.build()).execute().use { response ->
            check(response.code==401 || response.code==403) {"sync_control_boundary_rejected"}
        }
    }
    override suspend fun apply(enrollment:JsonObject,paused:Boolean){
        val verified = ensureFiles()
        check(selected==null || enrollment.getValue("folderId").jsonPrimitive.content==selected) {"sync_folder_mismatch"}
        val bridgeAddress=bridgeAddress()
        val folderId=enrollment.getValue("folderId").jsonPrimitive.content
        val previous = enrollments.values.firstOrNull {
            it.enrollment["serverDeviceId"] == enrollment["serverDeviceId"] && it.enrollment["addresses"] == enrollment["addresses"]
        }
        val direct = if (paused) null else AndroidSyncDirect.from(enrollment, previous?.direct)
        val binding = Applied(enrollment,paused,direct)
        val projected = binding.projected()
        log.info("sync.config_lan_first",mapOf("enabled" to (projected != enrollment).toString()))
        control.update(verified) { value ->
            val updated=SyncEngineConfiguration.apply(value,projected,identity,verified.path,paused,bridgeAddress)
            SyncEngineSecurity.harden(updated,origin.removePrefix("http://"),apiKey)
        }
        enrollments[folderId]=binding
        appliedBridgeAddress=bridgeAddress
        log.info("sync.bridge_configured",mapOf("enabled" to (bridgeAddress!=null).toString()))
    }
    internal fun certificate():String {
        val cert = File(config,"cert.pem")
        for (file in listOf(cert, File(config,"key.pem"))) {
            check(file.isFile && file.canonicalFile == file.absoluteFile && file.length() in 1L..65536L) { "sync_identity_changed" }
        }
        return java.security.MessageDigest.getInstance("SHA-256").digest(cert.readBytes())
            .joinToString("") { "%02x".format(it) }
    }
    internal suspend fun replaceShared(id:String,members:List<SyncEngineConfiguration.Member>,expectedCertificate:String) {
        check(id==selected)
        if(members.isEmpty()){
            if(id in sharedIds || id in enrollments || (sharedIds.isEmpty() && enrollments.isEmpty())) stop()
            return
        }
        start()
        check(certificate()==expectedCertificate) { "sync_identity_changed" }
        if(sharedIds[id] == members) return
        val verified = ensureFiles()
        check(verified.sharedId == id) { "sync_folder_mismatch" }
        control.update(verified) { value ->
            val updated=SyncEngineConfiguration.replaceMembers(value,id,identity,verified.path,members)
            SyncEngineSecurity.harden(updated,origin.removePrefix("http://"),apiKey)
        }
        sharedIds[id]=members.toList()
        enrollments.remove(id)
    }
    private val sharedIds=mutableMapOf<String,List<SyncEngineConfiguration.Member>>()
    internal suspend fun scanShared(id:String) {
        check(id==selected && id in sharedIds)
        ensureFiles()
        call("POST","db/scan?folder=$id")
    }
    override suspend fun status() = progress(includePath = true)
    override suspend fun summaryStatus() = progress(includePath = false)

    private suspend fun progress(includePath: Boolean): JsonObject {
        try { if(external!=null||rootBinding.baseFile.exists()){ensureFiles()} }
        catch(e:CancellationException){throw e}
        catch(e:Exception){stop();log.warn("sync.location_unavailable",mapOf("folderId" to (selected?:""),"reason" to (e.message?:"unavailable")));return buildJsonObject{put("state","rootUnavailable");put("connectionPath","disconnected")}}
        if(process?.isAlive!=true){shutdown();return buildJsonObject{put("state","engineUnavailable");put("connectionPath","disconnected")}}
        val bound=applied ?: return buildJsonObject{put("state","disabled")}
        refreshBridge()
        return memberStatus(bound.enrollment,bound.paused,bridgeOwner,bridge?.address,includePath,bound.direct)
    }
    internal suspend fun memberStatus(bound:JsonObject,paused:Boolean,owner:com.hea.cli.mobile.network.AndroidTailcatAccount?,address:String?,
                                      includePath:Boolean = true, direct:AndroidSyncDirect? = null):JsonObject {
        val folderId = bound.getValue("folderId").jsonPrimitive.content
        val folder=call("GET","db/status?folder="+folderId)
        health.observe(folderId, folder)
        val server=bound.getValue("serverDeviceId").jsonPrimitive.content
        val connection=call("GET","system/connections")["connections"]?.jsonObject?.get(server)?.jsonObject
        val connected=connection?.get("connected")==JsonPrimitive(true)
        direct?.observe(connected) {
            control.update { value -> SyncEngineConfiguration.refreshAddresses(value,listOf(bound),address) }
            log.info("sync.config_discovery_restored")
        }
        val completion=if(connected)call("GET","db/completion?folder="+bound.getValue("folderId").jsonPrimitive.content+"&device="+server)else null
        if (!includePath) {
            checkSession()
            return syncProgress(folder,completion,connected,paused)
        }
        val path=if(!paused&&owner!=null&&syncUsesBridge(connection,address))try {
            withTimeoutOrNull(2_500){owner.probeSyncPath()}?:com.hea.cli.mobile.client.TailcatPath.UNKNOWN
        } catch(e:CancellationException){throw e}
          catch(_:Exception){com.hea.cli.mobile.client.TailcatPath.UNKNOWN}
        else com.hea.cli.mobile.client.TailcatPath.UNKNOWN
        checkSession()
        val currentPath=if(bound.getValue("folderId").jsonPrimitive.content in sharedIds || syncAccount()===owner)path else com.hea.cli.mobile.client.TailcatPath.UNKNOWN
        return JsonObject(syncProgress(folder,completion,connected,paused)+("connectionPath" to
            JsonPrimitive(if(paused)"disconnected" else syncConnectionPath(connection,address,currentPath))))
    }

    override suspend fun pause(paused:Boolean){if(paused)stop()else enrollment?.let{start();apply(it,false)}}
    override suspend fun scan(){ensureFiles();val folder=enrollment?.get("folderId")?.jsonPrimitive?.content?:error("sync_not_joined");call("POST","db/scan?folder=$folder")}
    /** Pause and remove peer trust, retaining the marker: deleting a native folder removes its marker. */
    override suspend fun stop() = withContext(NonCancellable+Dispatchers.IO) {
        val id=selected ?: legacyFolder ?: enrollments.keys.singleOrNull() ?: (saved()?.get("enrollment") as? JsonObject)?.get("folderId")?.jsonPrimitive?.content
        if(process?.isAlive!=true) {shutdown();return@withContext}
        if(id==null) {if(enrollments.isEmpty()&&sharedIds.isEmpty())shutdown();return@withContext}
        try {
            control.pause(id,identity)
            enrollments.remove(id);sharedIds.remove(id)
            health.forget(id)
            if(enrollments.isEmpty()&&sharedIds.isEmpty())shutdown()
        } catch(error:Exception) {shutdown();throw error}
    }
    override suspend fun shutdown()=withContext(NonCancellable+Dispatchers.IO){
        creation = null
        candidates.clear()
        bridge?.close();bridge=null;bridgeOwner=null;appliedBridgeAddress=null
        val child=process;process=null;enrollments.clear();sharedIds.clear();identity=""
        health.clear()
        if(child!=null){
            val requested = child.isAlive
            if (requested) {
                child.destroy()
                if (!child.waitFor(2,TimeUnit.SECONDS)) { child.destroyForcibly(); child.waitFor(1,TimeUnit.SECONDS) }
            } else {
                log.warn("sync.engine_exited", mapOf("exitCode" to child.exitValue().toString()))
            }
            child.inputStream.close()
            log.info("sync.engine_stopped",mapOf("reason" to if (requested) "requested" else "already_exited"))
        }
        engineLock?.release();engineLock=null;lockFile?.close();lockFile=null
    }
    private suspend fun call(method:String,path:String,body:JsonObject?=null):JsonObject=withContext(Dispatchers.IO){
        check(process?.isAlive==true){"sync_engine_unavailable"}
        val payload=if(method=="GET")null else (body?.toString()?:"").toRequestBody("application/json".toMediaType())
        val request=Request.Builder().url("$origin/rest/$path").header("X-API-Key",apiKey).method(method,payload).build()
        http.newCall(request).execute().use{response->
            if(!response.isSuccessful){log.warn("sync.engine_request_failed",mapOf("status" to response.code.toString()));throw java.io.IOException("sync_engine_request_failed")}
            val source=response.body?.source()?:return@use buildJsonObject{}
            check(!source.request(4L*1024*1024+1)){"sync_response_too_large"}
            val text=source.readUtf8();if(text.isBlank())buildJsonObject{}else Json.parseToJsonElement(text).jsonObject
        }
    }
    private fun resolve(relative:String,allowRoot:Boolean=false):File {
        require((allowRoot&&relative.isEmpty()) || relative.isNotBlank()&&relative.split('/').all{it.isNotEmpty()&&it!="."&&it!=".."&&!it.contains('\\')&&!it.contains('\u0000')&&!internal(it)}){"invalid_sync_path"}
        val target=if(relative.isEmpty())files else File(files,relative)
        val canonical=target.canonicalFile
        check(canonical==target.absoluteFile&&(canonical==files.canonicalFile||canonical.path.startsWith(files.canonicalPath+File.separator))){"sync_path_denied"}
        return target
    }
    private fun internal(name:String)=name in setOf(".stfolder",".stignore",".stversions")||((name.startsWith(".syncthing.")||name.startsWith("~syncthing~"))&&name.endsWith(".tmp"))
    override suspend fun files(path:String,page:Int):JsonObject=withContext(Dispatchers.IO){
        ensureFiles();checkSession();require(page in 1..100_000)
        val directory=resolve(path,true);check(directory.isDirectory){"sync_directory_missing"}
        val order=compareBy<File>{!it.isDirectory}.thenBy{it.name}
        val limit=page*50
        // Bound retained rows; never materialize every file in a very large folder.
        val entries=java.util.PriorityQueue<File>(order.reversed())
        var count=0
        java.nio.file.Files.newDirectoryStream(directory.toPath()).use { stream ->
            for(pathEntry in stream) {
                currentCoroutineContext().ensureActive()
                val file=pathEntry.toFile()
                if(internal(file.name)||file.canonicalFile!=file.absoluteFile)continue
                count++
                if(entries.size<limit)entries.add(file)
                else if(order.compare(file,entries.peek())<0){entries.poll();entries.add(file)}
            }
        }
        val selected=entries.sortedWith(order).drop((page-1)*50)
        buildJsonObject{put("path",path);put("page",page);put("hasMore",page*50<count);put("files",JsonArray(selected.map{file->buildJsonObject{put("name",file.name);put("path",if(path.isEmpty())file.name else "$path/${file.name}");put("directory",file.isDirectory);put("size",file.length())}}))}
    }
    override suspend fun importFile():JsonObject = importFileChecked {}
    internal suspend fun importFileChecked(authorize:suspend ()->Unit):JsonObject {
        val uri=activity().openDocument(arrayOf("*/*")) ?: return buildJsonObject{put("cancelled",true)}
        return withContext(Dispatchers.IO){
            authorize();ensureFiles();checkSession()
            val name=context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0)else null}?:error("source_name_unavailable")
            val target=resolve(name);check(!target.exists()){"sync_file_exists"}
            val staging=File.createTempFile(".syncthing.",".tmp",files)
            try {
                context.contentResolver.openInputStream(uri)?.use{input->java.io.FileOutputStream(staging).use{out->
                    val buffer=ByteArray(128*1024);while(true){currentCoroutineContext().ensureActive();val count=input.read(buffer);if(count<0)break;out.write(buffer,0,count)};out.fd.sync()
                }}?:error("source_unavailable")
                authorize();checkSession();ensureFiles();check(resolve(name)==target);check(!target.exists()){"sync_file_exists"}
                // Atomic no-replace publication on this same filesystem.
                android.system.Os.link(staging.absolutePath,target.absolutePath)
                buildJsonObject{put("cancelled",false)}
            } finally {staging.delete()}
        }
    }
    override suspend fun exportFile(path:String):JsonObject = exportFileChecked(path) {}
    internal suspend fun exportFileChecked(path:String,authorize:suspend ()->Unit):JsonObject {
        val source=withContext(Dispatchers.IO){ensureFiles();resolve(path).also{check(it.isFile){"sync_file_missing"}}}
        val uri=activity().createDocument(source.name,"application/octet-stream")?:return buildJsonObject{put("cancelled",true)}
        withContext(Dispatchers.IO){authorize();checkSession();ensureFiles();check(resolve(path)==source);source.inputStream().use{input->context.contentResolver.openOutputStream(uri)?.use{output->input.copyTo(output,128*1024)}?:error("destination_unavailable")}}
        return buildJsonObject{put("cancelled",false)}
    }
    override suspend fun removeFile(path:String):JsonObject=withContext(Dispatchers.IO){
        ensureFiles();checkSession();val target=resolve(path)
        // Recursive deletion has its own confirmation contract; never infer it here.
        check(target.isFile){"sync_file_missing"};check(target.delete()){"sync_delete_failed"}
        buildJsonObject{put("removed",true)}
    }
}
