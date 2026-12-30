@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.common.logging.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import platform.Photos.*
import platform.UIKit.*
import platform.darwin.NSObject

internal class AppleBackupEngine(
    private val configuration:AppleBackupConfiguration,
    private val remote:AppleFsRemote,
    private val tasks:TaskCenter,
    private val store:AppleTaskStore,
    private val check:()->Unit,
    private val wake:()->Unit,
    private val logger: Logger? = null,
    private val contentPublished: suspend () -> Unit = {},
) {
    private val lifetime=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var scan:Job?=null
    val scanning: Boolean get() = scan?.isActive == true
    private var rescan=false
    private var ticker:Job?=null
    private val queueDrain=BackupQueueDrain()
    private var foreground=false
    private var configurationChanging=false
    private var path:ApplePath?=null
    private val conditions=MutableSharedFlow<Unit>(extraBufferCapacity=1)
    val conditionChanges:Flow<Unit> get()=conditions.onStart { emit(Unit) }
    private val monitor=ApplePathMonitor { value ->
        path = value
        conditions.tryEmit(Unit)
        lifetime.launch { recheckNetwork() }
        automatic()
    }
    private var queue: Set<PhotoQueueItem> = emptySet()
    private val writers = MutableStateFlow<Set<Any>>(emptySet())
    private fun beginWrite(): () -> Unit {
        val token = Any()
        writers.update { it + token }
        return { writers.update { it - token } }
    }

    val headline: String? get() = photoBackupStatus(queue, scanning, writers.value.isNotEmpty(),
        path?.online, configuration.currentNetwork == NetworkRequirement.WIFI_ONLY, path?.wifi)?.name

    private suspend fun recheckNetwork() {
        if (store.recheckPhotoNetwork() is Outcome.Failure) logger?.warn("backup.network_wake_deferred")
        wake()
    }

    suspend fun saveNetwork(wifiOnly: Boolean) {
        check()
        configuration.saveNetwork(wifiOnly)
        conditions.tryEmit(Unit)
        recheckNetwork()
    }
    private val photos=AppleBackupPhotos(configuration.directory+"/work", configuration.scope)
    private val api=ServerAccountApi {method,params,replay -> remote.authenticated(method,params,replay)}
    private val scope=configuration.scope
    private val controlFile = configuration.directory + "/control.plist"
    private val savedControl = AppleIO.readPlist(controlFile)
    private var paused = savedControl?.get("paused") as? Boolean ?: false
    private var pendingScan = savedControl?.get("manualScan") as? String
    private var scanError:String?=null
    private var summary:BackupRunSummary?=null
    private var observedLibrary: PHPhotoLibrary? = null
    private val photoObserver=object:NSObject(),PHPhotoLibraryChangeObserverProtocol {
        override fun photoLibraryDidChange(changeInstance:PHChange) {
            lifetime.launch { if (observedLibrary != null) automatic() }
        }
    }
    // Registering with PhotoKit can itself prompt. Only observe an authorized automatic backup.
    private fun updatePhotoObserver(policy: BackupPolicy?) {
        val observe = foreground && !paused && !configurationChanging && policy != null &&
            BackupTrigger.APP_FOREGROUND in policy.conditions.triggers &&
            IosPhotoBrowser.access() in listOf("full", "limited")
        if (observe && observedLibrary == null) {
            observedLibrary = PHPhotoLibrary.sharedPhotoLibrary().also { it.registerChangeObserver(photoObserver) }
        } else if (!observe) {
            observedLibrary?.unregisterChangeObserver(photoObserver)
            observedLibrary = null
        }
    }
    private var batteryObserver:Any?=null
    init {
        monitor.start()
        lifetime.launch { store.changes().collect { rows ->
            queue = rows.asSequence().filter { it.isPhotoBackupTask() && !it.sourceRemoved() }
                .map { PhotoQueueItem(it.state, it.failureCode) }.toSet()
            if(queueDrain.update(rows)) automatic()
        } }
        batteryObserver=NSNotificationCenter.defaultCenter.addObserverForName(UIDeviceBatteryStateDidChangeNotification,null,null) {
            lifetime.launch {conditions.tryEmit(Unit);wake();automatic()}
        }
    }
    private fun persistControl(pause: Boolean, pending: String?) {
        AppleIO.mkdir(configuration.directory)
        AppleIO.writePlist(controlFile, buildMap {
            put("paused", pause)
            pending?.let { put("manualScan", it) }
        })
        paused = pause
        pendingScan = pending
    }

    private fun scanKey(policy: BackupPolicy) =
        backupIdentity(policy.ledgerId(), *policy.sources.filterIsInstance<BackupSource.MediaAlbum>()
            .map { it.albumId }.sorted().toTypedArray())

    private val catalog=object:BackupCatalog {
        override suspend fun baseline(key:String):Outcome<Boolean> = attempt { withContext(Dispatchers.Default) { AppleIO.fm.fileExistsAtPath(configuration.directory+"/baseline-"+sha256(key.encodeToByteArray())) } }
        override suspend fun completeBaseline(key:String):Outcome<Unit> = attempt { withContext(Dispatchers.Default) { AppleIO.mkdir(configuration.directory); if(!"ok".encodeToByteArray().data().writeToFile(configuration.directory+"/baseline-"+sha256(key.encodeToByteArray()),true)) fail("storage_write_failed"); Unit } }
        override val scope=this@AppleBackupEngine.scope
        private fun file(policy:String,source:LocalContentRef)=configuration.directory+"/mappings/"+sha256((policy+"\n"+source.id).encodeToByteArray())+".json"
        override suspend fun find(policyId:String,source:LocalContentRef):Outcome<BackupMapping?> = attempt {
            withContext(Dispatchers.Default) {
                val data=NSData.dataWithContentsOfFile(file(policyId,source)) ?: return@withContext null
                val v=Json.parseToJsonElement(data.bytesArray().decodeToString()).jsonObject
                BackupMapping(scope,policyId,source,v.text("revision"),v.text("id").takeIf(String::isNotBlank),RemotePath(v.text("path")),v.number("at") ?: fail("invalid_mapping"),v.number("size"))
            }
        }
        override suspend fun save(mapping:BackupMapping):Outcome<Unit> = attempt {
            require(mapping.scope==scope)
            withContext(Dispatchers.Default) {
                AppleIO.mkdir(configuration.directory+"/mappings")
                val value=fields("revision" to mapping.sourceRevision,"id" to mapping.remoteFileId,"path" to mapping.remotePath.value,"at" to mapping.verifiedAtEpochMillis,"size" to mapping.publishedSizeBytes)
                if(!value.toString().encodeToByteArray().data().writeToFile(file(mapping.policyId,mapping.source),true)) fail("storage_write_failed")
            }
        }
        override suspend fun list(policyId:String,page:PageRequest):Outcome<Page<BackupMapping>> = Outcome.Failure(ProtocolFailure.InvalidInput)
    }
    private suspend fun <T> attempt(block:suspend ()->T):Outcome<T> = try {check();Outcome.Success(block())} catch(e:CancellationException){throw e} catch(e:ClientException){Outcome.Failure(ProtocolFailure.Remote(e.code))} catch(_:Exception){Outcome.Failure(ProtocolFailure.Unavailable)}
    private fun networkAllows(requirement:NetworkRequirement):Boolean {
        val current=path ?: return false
        return current.online && (requirement!=NetworkRequirement.WIFI_ONLY || current.wifi)
    }
    private fun charged():Boolean = UIDevice.currentDevice.let {it.batteryMonitoringEnabled=true;it.batteryState==UIDeviceBatteryState.UIDeviceBatteryStateCharging || it.batteryState==UIDeviceBatteryState.UIDeviceBatteryStateFull}
    suspend fun blockReason(record: TaskRecord): String? {
        if (record.request.payload !is TaskPayload.Backup && !record.isPhotoBackupTask()) return null
        val requirement = if (record.isPhotoBackupTask()) configuration.photoNetwork() else record.request.constraints.network
        val current = path
        return when {
            paused -> "paused"
            current?.online != true -> "network_unavailable"
            record.isPhotoBackupTask() -> networkBlockReason(requirement, current.online, current.wifi,
                current.metered, record.request.limits.allowMeteredNetwork)
                ?: "charging_required".takeIf { record.request.constraints.chargingOnly && !charged() }
            requirement == NetworkRequirement.WIFI_ONLY && !current.lan -> "wifi_required"
            record.request.constraints.chargingOnly && !charged() -> "charging_required"
            else -> null
        }
    }
    fun setForeground(value:Boolean) {
        foreground=value
        ticker?.cancel()
        if(value) ticker=lifetime.launch { while(isActive) {delay(60_000);automatic()} }
        if(value) automatic() else {updatePhotoObserver(null);rescan=false;scan?.cancel()}
        conditions.tryEmit(Unit)
    }
    suspend fun automaticWindow() {
        val policy=configuration.policy() ?: return
        if(BackupTrigger.SYSTEM_BACKGROUND !in policy.conditions.triggers || paused) return
        scan?.join()
        configurationChanging=false
        scan=lifetime.launch {run(BackupTrigger.SYSTEM_BACKGROUND)}
        scan?.join()
    }
    fun checkpoint() = automatic()
    private fun automatic() {
        if(!foreground || paused || configurationChanging) return
        if(scan?.isActive==true) {rescan=true;return}
        scan=lifetime.launch {run(BackupTrigger.APP_FOREGROUND)}
    }
    suspend fun start() {
        val policy = configuration.policy() ?: return
        persistControl(false, scanKey(policy))
        configurationChanging=false
        automatic()
    }
    suspend fun stopScanning() {
        configurationChanging=true
        updatePhotoObserver(null)
        scan?.cancelAndJoin()
        scan=null
    }
    fun configurationSaved() {configurationChanging=false;automatic()}
    suspend fun control(action:String) {
        require(action in setOf("pause","resume","retry","cancel"))
        stopScanning()
        val pending = when (action) {
            "cancel" -> null
            "resume" -> configuration.policy()?.let(::scanKey)
            else -> pendingScan
        }
        persistControl(action !in setOf("resume","retry"), pending)
        conditions.tryEmit(Unit)
        var page=1
        val records=mutableListOf<TaskRecord>()
        do {val rows=store.list(PageRequest(page++,100),emptySet()).required();records+=rows.items;if(records.size>=(rows.totalItems ?: records.size.toLong())) break}while(true)
        for(record in records.filter {it.request.payload is TaskPayload.Backup}) {
            when(action) {
                "pause" -> if(record.state in setOf(TaskState.QUEUED,TaskState.RUNNING,TaskState.WAITING_NETWORK,TaskState.RETRY_SCHEDULED)) tasks.pause(record.ref).required()
                "cancel" -> if(!record.state.terminal()) tasks.cancel(record.ref).required()
                "retry" -> if(record.state==TaskState.FAILED) tasks.retry(record.ref).required()
                "resume" -> if("resume" in ClientTaskPresentation.actions(record.state.name)) tasks.resume(record.ref).required()
            }
        }
        if(action=="retry") {configurationChanging=false;updatePhotoObserver(configuration.currentPolicy);wake()}
        if(action=="resume") {configurationChanging=false;wake();scan=lifetime.launch {run(BackupTrigger.MANUAL,recreateRemoved=false)}}
    }
    suspend fun status():IosBackupStatus {
        val records=mutableListOf<TaskRecord>();var page=1
        do {val rows=store.list(PageRequest(page++,100),emptySet()).required();records+=rows.items;if(records.size>=(rows.totalItems ?: records.size.toLong()))break}while(true)
        val policy=configuration.currentPolicy
        val selected = policy?.sources.orEmpty().filterIsInstance<BackupSource.MediaAlbum>()
            .mapTo(mutableSetOf()) { it.albumId }
        val backupTasks = records.filter { record ->
            val payload = record.request.payload as? TaskPayload.Backup ?: return@filter false
            policy != null && payload.policyId == policy.id &&
                (payload.backupRoot ?: payload.destination) == policy.destination &&
                (record.state == TaskState.SUCCEEDED || photos.belongsToAlbum(payload.source, selected))
        }
        val progress = BackupProgress.from(backupTasks)
        val waiting = when {
            path?.online == false -> TaskState.WAITING_NETWORK
            else -> listOf(TaskState.WAITING_AUTHENTICATION, TaskState.WAITING_PERMISSION, TaskState.WAITING_NETWORK)
                .firstOrNull { state -> backupTasks.any { it.state == state } }
        }
        return IosBackupStatus(scanning,pendingScan!=null,paused,progress.total,progress.completed,progress.failed,summary?.skipped ?: 0,scanError,waiting?.name,headline,progress.remainingText(scanning || pendingScan != null))
    }
    private suspend fun run(requested:BackupTrigger,recreateRemoved:Boolean=requested.recreateRemovedSourceAlbum) {
        try {
            check();scanError=null
            val policy=configuration.policy()
            currentCoroutineContext().ensureActive()
            check()
            updatePhotoObserver(policy)
            val key = policy?.let(::scanKey)
            if (pendingScan != null && pendingScan != key) persistControl(paused, null)
            if (policy == null) return
            val continuingManual = pendingScan != null && requested != BackupTrigger.SYSTEM_BACKGROUND
            val trigger = if (continuingManual) BackupTrigger.MANUAL else requested
            if(trigger !in policy.conditions.triggers) return
            // Discovery is local; the queue enforces transfer conditions.
            val policies=object:BackupPolicyStore {
        override val scope=this@AppleBackupEngine.scope
                override suspend fun list()=Outcome.Success(listOf(policy))
                override suspend fun save(policy:BackupPolicy)=Outcome.Failure(ProtocolFailure.InvalidInput)
                override suspend fun remove(policyId:String)=Outcome.Failure(ProtocolFailure.InvalidInput)
            }
            val probe=probe(if (continuingManual && requested == BackupTrigger.APP_FOREGROUND) true else recreateRemoved)
            summary=DefaultBackupCoordinator(scope,policies,photos,DefaultBackupPlanner(scope),tasks,catalog,logger ?: Logger("ios.backup",LogSink {}),check,
                allowed={foreground && !paused && !configurationChanging && networkAllows(it.conditions.network) && (!it.conditions.chargingOnly || charged())},verifyLocation=configuration::verify,now=::nowMillis).run(trigger,probe).required()
            if (continuingManual && pendingScan == key) persistControl(paused, null)
            wake()
        }catch(e:CancellationException){throw e}catch(e:ClientException){scanError=e.code}catch(_:Exception){scanError="backup_failed"}
        finally {if(rescan && foreground && !paused && !configurationChanging) {rescan=false;scan=null;automatic()}}
    }
    private fun probe(recreateRemoved:Boolean)=object:BackupRemoteProbe {
        override val scope=this@AppleBackupEngine.scope
        private val albums=mutableMapOf<String,String>()
        override suspend fun probe(policy:BackupPolicy,item:BackupItem):Outcome<RemoteBackupProbe> = when(val result=probeBatch(policy,listOf(item))) {
            is Outcome.Failure -> result
            is Outcome.Success -> Outcome.Success(result.value.single())
        }
        override suspend fun probeBatch(policy:BackupPolicy,items:List<BackupItem>):Outcome<List<RemoteBackupProbe>> = attempt {
            verifyBackupBatch(api,policy,items,catalog) { item ->
                val photo=photos.photo(item.source,item.revision)
                val key=policy.id+"\n"+photo.album.toString()+"\n"+policy.destinationFor(item).value
                albums.getOrPutSuspend(key) {api.syncSource(photo.album,policy.destinationFor(item).value,recreateRemoved,policy.profile)}
            }.required()
        }
    }

    suspend fun execute(record:TaskRecord,checkpoint:suspend (TaskCheckpoint,TransferProgress)->Unit):TaskExecutionResult {
        if (!record.isPhotoBackupTask()) return executeUpload(record, checkpoint)
        val wifiOnly = configuration.photoNetwork() == NetworkRequirement.WIFI_ONLY
        val policy = ApplePhotoNetwork(wifiOnly, {
            val required = configuration.currentNetwork
            networkAllows(required) && (wifiOnly || required != NetworkRequirement.WIFI_ONLY)
        }, ::beginWrite)
        return withContext(policy) { executeUpload(record, checkpoint) }
    }

    private suspend fun executeUpload(record:TaskRecord,checkpoint:suspend (TaskCheckpoint,TransferProgress)->Unit):TaskExecutionResult {
        val payload=record.request.payload as? TaskPayload.Backup ?: return TaskExecutionResult.Failed("invalid_task",false)
        var photo:AppleBackupPhotos.Photo?=null
        var published=false
        photos.retain(payload.source,payload.sourceRevision)
        return try {
            UploadSessionRunner(logger).run(record,object:UploadSessionIo {
                override suspend fun query(uploadId:String)=decodeUploadSession(remote.backupUploadQuery(uploadId))
                override suspend fun prepare(checkpoint:suspend (TaskCheckpoint,TransferProgress)->Unit):UploadPreparation {
                    configuration.verifyDestination(payload.backupRoot ?: fail("backup_root_missing"), payload.profile).required()
                    val value=photos.photo(payload.source,payload.sourceRevision,materialize=true);photo=value
                    val size = value.item.sizeBytes ?: fail("invalid_source")
                    val target = if (record.checkpoint?.transferId == null) {
                        val window = currentCoroutineContext()[BackupAlbumRecovery.Window] ?: BackupAlbumRecovery.Window(record.ref.scope)
                        window.forTask(record.ref.scope, api, roots = configuration::verifiedPhotoRoots)
                            .resolve(value.album, record, size)
                    } else BackupAlbumTarget(record.checkpoint.albumId ?: fail("album_missing"), replaceRevision = record.checkpoint.remoteRevision)
                    val saved = (record.checkpoint ?: TaskCheckpoint(0)).copy(sourceRevision = payload.sourceRevision,
                        sourceMetadata = record.checkpoint?.sourceMetadata ?: value.metadata, albumId = target.albumId,
                        remoteRevision = target.replaceRevision)
                    target.existing?.let { return UploadPreparation.Reused(saved, it.itemId, it.path, it.size) }
                    return UploadPreparation.Ready(saved, size)
                }
                override suspend fun verifyPrefix(status:UploadSessionStatus.Receiving):Boolean {
                    if(status.prefixBytes==0L)return true
                    val source=AppleFileSource(requireNotNull(photo).file);val reader=source.open(0)
                    return try {val bytes=reader.read(status.prefixBytes.toInt()) ?: return false;bytes.size.toLong()==status.prefixBytes && sha256(bytes)==status.prefixSha256}finally{reader.close()}
                }
                override suspend fun send(checkpoint:TaskCheckpoint,total:Long,count:Long,idempotencyKey:String,progress:suspend (TransferProgress)->Unit):UploadSessionStatus {
                    val source = photo?.let { AppleFileSource(it.file) } ?: object:BinarySource {
                        override val sizeBytes=total
                        override suspend fun open(offset:Long):BinaryReader = error("published upload has no source")
                    }
                    val metadata = if (checkpoint.transferId == null) JsonObject(photoBackupConflict(checkpoint.remoteRevision) +
                        fields("target" to fields("kind" to "path", "target" to ServerContract.target(payload.destination.value.trimEnd('/') + "/" + payload.fileName)),
                            "totalBytes" to total, "chunkBytes" to count, "metadata" to checkpoint.sourceMetadata,
                            "album" to fields("albumId" to checkpoint.albumId)))
                    else fields("uploadId" to checkpoint.transferId, "offsetBytes" to checkpoint.completedBytes, "chunkBytes" to count)
                    return decodeUploadSession(remote.backupUploadChunk(source,metadata,checkpoint.completedBytes,count,if(checkpoint.transferId==null)idempotencyKey else null))
                }
                override suspend fun recordExisting(file: UploadPreparation.Reused) =
                    saveMapping(file.itemId, file.path, file.sizeBytes)
                override suspend fun recordPublication(receipt: UploadPublication) =
                    saveMapping(requireNotNull(receipt.itemId), receipt.path, receipt.sizeBytes)
                private suspend fun saveMapping(itemId: String, path: String, size: Long) {
                    catalog.save(BackupMapping(scope,payload.ledgerId(),payload.source,payload.sourceRevision,itemId,RemotePath(path),nowMillis(),size)).required()
                    published=true
                    contentPublished()
                }
            },checkpoint)
        }catch(e:CancellationException){throw e}
        catch(_:ApplePhotoNetworkWait){TaskExecutionResult.Blocked(TaskState.WAITING_NETWORK,
            if (path?.online == true) "wifi_required" else "network_unavailable")}
        catch(e:ClientException){TaskExecutionResult.Failed(e.code,e.code !in setOf("permission_denied","upload_source_changed","backup_live_photo_unsupported"))}catch(_:Exception){TaskExecutionResult.Failed("backup_failed",true)}
        finally {photos.release(payload.source,payload.sourceRevision,published)}
    }
    suspend fun close() {
        foreground = false
        monitor.close()
        updatePhotoObserver(null)
        batteryObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        lifetime.coroutineContext.job.cancelAndJoin()
    }
}
class IosBackupStatus(val scanning:Boolean,val discoveryPending:Boolean,val paused:Boolean,val total:Int,val completed:Int,val failed:Int,val skipped:Long,val error:String?,val waitingState:String?,val headline:String?,val remainingText:String)
private fun TaskState.terminal()=this in setOf(TaskState.SUCCEEDED,TaskState.FAILED,TaskState.CANCELLED,TaskState.ORPHANED)
private suspend fun <K,V> MutableMap<K,V>.getOrPutSuspend(key:K,block:suspend ()->V):V=get(key) ?: block().also {put(key,it)}
private fun <T> Outcome<T>.required():T=when(this){is Outcome.Success->value;is Outcome.Failure->fail((reason as? ProtocolFailure.Remote)?.code ?: "backup_failed")}
