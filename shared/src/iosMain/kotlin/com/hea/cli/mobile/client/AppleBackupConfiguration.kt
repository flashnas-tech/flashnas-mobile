@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client
import com.hea.cli.common.scope.*
import com.hea.cli.common.logging.*
import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.NetworkRequirement
import com.hea.cli.protocol.common.*
import com.hea.cli.mobile.app.IosPlatformStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import platform.Foundation.*
import platform.UIKit.UIDevice

class IosBackupConfiguration(val root:String?,val suggestion:String,val tag:String,val tags:List<String>,
    val selectionRequired:Boolean,val albums:List<String>,val wifiOnly:Boolean,val automatic:Boolean,val chargingOnly:Boolean)

internal class AppleBackupConfiguration(private val session:ClientSession, storage:IosPlatformStorage,
    remote:AppleFsRemote,private val check:()->Unit) {
    val scope=AccountScope(ServerIdentity(session.deviceId),session.userId)
    val directory="${storage.durable}/accounts/${sha256(AppleIO.json(listOf(scope.server.deviceId,scope.userId)).bytesArray())}/backup"
    private val lock=Mutex()
    private suspend fun <T> io(block:()->T):Outcome<T> = withContext(Dispatchers.Default) {
        try {Outcome.Success(block())} catch(e:CancellationException) {throw e} catch(_:Exception) {Outcome.Failure(ProtocolFailure.Unavailable)}
    }
    private val local=object:BackupRootStore {
        override val scope=this@AppleBackupConfiguration.scope
        private fun file(profile:BackupProfile)="$directory/root-${sha256(profile.storageKey.encodeToByteArray())}.plist"
        override suspend fun load(profile:BackupProfile)=io {AppleIO.readPlist(file(profile))?.get("root")?.let {BackupRoot(it as String)}}
        override suspend fun save(profile:BackupProfile,root:BackupRoot)=io {AppleIO.mkdir(directory);AppleIO.writePlist(file(profile),mapOf("root" to root.value))}
        override suspend fun selectedTag(deviceName:String)=io {AppleIO.readPlist("$directory/selection.plist")?.get("tag") as? String}
        override suspend fun selectTag(deviceName:String,tag:String)=io {AppleIO.mkdir(directory);AppleIO.writePlist("$directory/selection.plist",mapOf("tag" to normalizeBackupTag(tag)))}
    }
    private val roots=DefaultBackupRoots(scope,UIDevice.currentDevice.model.replace('/','_'),local,remote.backupRootRemote(),Logger("ios.backup",LogSink {}))
    private suspend fun profileSettings(profile:BackupProfile):PhotoBackupSettings = withContext(Dispatchers.Default) {
        val file="$directory/settings-${sha256(profile.storageKey.encodeToByteArray())}.json"
        if(!AppleIO.fm.fileExistsAtPath(file)) PhotoBackupSettings(emptySet())
        else PhotoBackupSettingsCodec.decode((NSData.dataWithContentsOfFile(file) ?: fail("storage_read_failed")).bytesArray().decodeToString())
    }
    // The account directory is independent of the selected tag. Capture its old setting
    // before any operation that can change selection. A missing preference defaults to Wi-Fi.
    private val networkFile = "$directory/photo-network.plist"
    private var network: NetworkRequirement? = null
    val currentNetwork get() = network ?: NetworkRequirement.WIFI_ONLY

    private suspend fun persistNetwork(value: NetworkRequirement) {
        check()
        withContext(Dispatchers.Default) {
            AppleIO.mkdir(directory)
            AppleIO.writePlist(networkFile, mapOf("network" to value.name))
        }
        check()
        network = value
        currentPolicy = currentPolicy?.let { it.copy(conditions = it.conditions.copy(network = value)) }
    }

    private suspend fun loadNetwork(): NetworkRequirement {
        network?.let { return it }
        val existing = withContext(Dispatchers.Default) {
            if (AppleIO.fm.fileExistsAtPath(networkFile))
                savedPhotoNetwork(AppleIO.readPlist(networkFile)?.get("network") as? String)
            else null
        }
        if (existing != null) {
            check()
            network = existing
        } else {
            val original = profileSettings(roots.profile().required())
            persistNetwork(if (original.wifiOnly) NetworkRequirement.WIFI_ONLY else NetworkRequirement.ANY)
        }
        return currentNetwork
    }

    suspend fun photoNetwork(): NetworkRequirement =
        network ?: lock.withLock { check(); loadNetwork() }

    suspend fun saveNetwork(wifiOnly: Boolean) = lock.withLock {
        persistNetwork(if (wifiOnly) NetworkRequirement.WIFI_ONLY else NetworkRequirement.ANY)
    }

    private suspend fun settings(profile: BackupProfile): PhotoBackupSettings =
        profileSettings(profile).copy(wifiOnly = loadNetwork() == NetworkRequirement.WIFI_ONLY)

    private suspend fun snapshot(init:BackupRootInitialization):IosBackupConfiguration {
        check();val value=settings(init.profile);check()
        return IosBackupConfiguration(init.root?.value,init.suggestedRoot.value,init.profile.tag,
            (roots.available().required().keys+init.profile.tag).sorted(),init.selectionRequired,
            value.albums.sorted(),value.wifiOnly,value.automatic,value.chargingOnly)
    }
    var currentPolicy:BackupPolicy?=null
        private set
    /** Mine must not initialize a remote root or request access to the photo library. */
    suspend fun localAutomatic(): Boolean = lock.withLock {
        check()
        val profile = roots.profile().required()
        val value = settings(profile)
        check()
        value.automatic && value.albums.isNotEmpty()
    }

    suspend fun policy():BackupPolicy?=lock.withLock {
        check();loadNetwork();val init=roots.initialize().required();val root=init.root ?: return@withLock null.also {currentPolicy=null}
        val value=settings(init.profile)
        (if(value.albums.isEmpty()) null else value.policy(scope,RemotePath(SpacePaths.personalRoot(scope.userId)+"/"+root.value),init.profile)).also {currentPolicy=it}
    }
    suspend fun verifiedPhotoRoots() = roots.verifiedPhotoRoots()
    suspend fun verify(policy:BackupPolicy):Outcome<Unit> = verifyDestination(policy.destination, policy.profile)
    suspend fun verifyDestination(destination:RemotePath, profile:BackupProfile?):Outcome<Unit> {
        check();profile ?: return Outcome.Failure(ProtocolFailure.InvalidInput)
        return when(val result=roots.refresh(profile)) {
            is Outcome.Failure -> result
            is Outcome.Success -> if(result.value?.value?.let {SpacePaths.personalRoot(scope.userId)+"/"+it}==destination.value) Outcome.Success(Unit) else Outcome.Failure(ProtocolFailure.Conflict)
        }
    }
    suspend fun load():IosBackupConfiguration=lock.withLock {check();loadNetwork();snapshot(roots.initialize().required())}
    suspend fun select(tag:String):IosBackupConfiguration=lock.withLock {
        check();loadNetwork();val previous=roots.profile().required();val init=roots.select(tag).required();check()
        if(previous!=init.profile) {
            val chosen=settings(init.profile).copy(automatic=false)
            withContext(Dispatchers.Default) {
                AppleIO.mkdir(directory)
                val file="$directory/settings-${sha256(init.profile.storageKey.encodeToByteArray())}.json"
                if(!PhotoBackupSettingsCodec.encode(chosen).encodeToByteArray().data().writeToFile(file,true)) fail("storage_write_failed")
            }
        }
        currentPolicy=null;snapshot(init)
    }
    suspend fun save(root:String,albums:List<String>,automatic:Boolean,charging:Boolean):IosBackupConfiguration=lock.withLock {
        check()
        // The tag form cannot overwrite an account preference saved since it opened.
        val chosen = PhotoBackupSettings(albums.toSet(), loadNetwork() == NetworkRequirement.WIFI_ONLY, automatic, charging)
        val profile=roots.profile().required()
        // Build the shared policy before writing either side, so invalid configuration never looks saved.
        chosen.policy(scope,RemotePath(SpacePaths.personalRoot(scope.userId)+"/"+BackupRoot(root).value),profile)
        roots.confirm(BackupRoot(root)).required();check()
        withContext(Dispatchers.Default) {
            AppleIO.mkdir(directory)
            val file="$directory/settings-${sha256(profile.storageKey.encodeToByteArray())}.json"
            if(!PhotoBackupSettingsCodec.encode(chosen).encodeToByteArray().data().writeToFile(file,true)) fail("storage_write_failed")
        }
        check()
        snapshot(roots.initialize().required())
    }
}
private fun <T> Outcome<T>.required():T=when(this) {is Outcome.Success->value;is Outcome.Failure->fail("backup_configuration_failed")}
