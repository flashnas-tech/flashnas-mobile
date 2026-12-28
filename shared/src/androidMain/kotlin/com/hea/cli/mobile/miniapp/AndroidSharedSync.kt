package com.hea.cli.mobile.miniapp

import android.content.Context
import android.os.SystemClock
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.app.AndroidClientRuntime
import com.hea.cli.mobile.network.*
import com.hea.cli.mobile.storage.atomicWrite
import com.hea.cli.mobile.storage.openAtomicReadOrNull
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest

/** Only an existing enrollment can use the account's transport. No mutation API. */
internal class SyncMemberChannel(
    private val route: AndroidRouteHttp,
    private val wire: AndroidAccountWire,
    val participant: SyncParticipant,
    val validate: suspend () -> Unit,
) {
    val owner get() = route.syncAccount()
    private var bridge: AndroidSyncBridge? = null
    suspend fun status(enrollment: JsonObject): JsonObject {
        validate()
        val request = org.json.JSONObject()
        for (field in listOf("folderId", "enrollmentId", "serverDeviceId")) {
            request.put(field, enrollment.getValue(field).jsonPrimitive.content)
        }
        val result = wire.call("sync.status", request)
        validate()
        return Json.parseToJsonElement(result.toString()).jsonObject
    }
    fun address(): String? {
        val transport = owner ?: return null
        if (bridge == null) bridge = AndroidSyncBridge { block ->
            validate()
            transport.useSync(block)
        }
        return bridge?.address
    }
    suspend fun close() {
        try { bridge?.close() } finally { route.awaitClosed() }
    }
}

/** Serialized by the owning SyncCoordinator. All ordinary methods still use the selected
 * account. Only the exact roots in the atomic location registry can enter the group path. */
internal class AndroidSharedSync(
    private val context: Context,
    private val local: AndroidSyncNative,
    private val runtime: AndroidClientRuntime,
    private val validate: suspend () -> Unit,
) : SharedSyncNative, SyncSummaryNative, PhoneRecoveryNative, SyncNative by local {
    companion object {
        suspend fun windowMember(context:Context, runtime:AndroidClientRuntime):AccountScope? = withContext(Dispatchers.IO) {
            val rows = AndroidSyncLocations(context, "").groups()
            if (rows.isEmpty()) return@withContext null
            runtime.accountSessions.common.accounts().firstOrNull { stored ->
                stored.session.permits(System.currentTimeMillis()) &&
                    File(runtime.storage.accountRoot(stored.scope), "sync").isDirectory &&
                    rows.any { row -> row.getValue("members").jsonObject.values.any {
                        it.jsonObject["device"] == JsonPrimitive(stored.scope.server.deviceId) &&
                            it.jsonObject["user"] == JsonPrimitive(stored.scope.userId)
                    } }
            }?.scope
        }
    }
    private val scope = local.accountScope
    private val registry = local.locations
    private val engines = mutableMapOf(scope to local)
    private val retainedEngines = mutableMapOf<String, AndroidSyncNative>()
    private val channels = mutableMapOf<AccountScope,SyncMemberChannel>()
    private val log = Logger("mobile.sync",runtime.logs)
    private var selected: String? = null
    private var choosingRoot=false
    private var currentMobileId: String? = null
    override val mobileId get() = currentMobileId
    private var sampleAt: Long? = null
    private data class Wanted(val row: JsonObject, val account: AccountScope, val enrollment: JsonObject)
    private var wanted = emptyList<Wanted>()
    private data class Choice(val root: JsonObject, val id: String, val source: AccountScope,
                              val enrollment: JsonObject, val grant: String, val certificate:String)
    private var choice: Pair<String,Choice>? = null
    private fun JsonObject.text(key:String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.account() = AccountScope(ServerIdentity(text("device")),text("user"))
    private fun JsonObject.members() = getValue("members").jsonObject
    private fun JsonObject.anchor() = if (this["retained"] == JsonPrimitive(true)) null
        else members().getValue(text("anchor")).jsonObject.account()
    private fun AccountScope.member(grant:String) = buildJsonObject {
        put("device",server.deviceId);put("user",userId);put("grant",grant)
    }
    private suspend fun grant(account:AccountScope):String {
        val session = requireNotNull(runtime.accountSessions.common.find(account)).session
        check(session.permits(System.currentTimeMillis())) { "authentication_required" }
        val ref = requireNotNull(session.credential).value
        return MessageDigest.getInstance("SHA-256").digest(ref.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
    private suspend fun engine(account: AccountScope): AndroidSyncNative {
        engines[account]?.let { return it }
        check(File(runtime.storage.accountRoot(account),"sync").isDirectory) { "sync_root_missing" }
        val storage = (runtime.storage.locate(account) as? Outcome.Success)?.value ?: error("sync_storage_unavailable")
        return AndroidSyncNative(context,storage,log,{ error("capability_denied") },validate)
            .also { engines[account]=it }
    }
    private suspend fun channel(account: AccountScope): SyncMemberChannel {
        val previous = channels[account]
        if (previous != null) {
            try { previous.validate(); return previous }
            catch (cancel:CancellationException) { throw cancel }
            catch (_:Exception) { channels.remove(account);previous.close() }
        }
        return runtime.syncMember(account).also { channels[account]=it }
    }
    private suspend fun <T> attempt(block:suspend ()->T):T? = try { block() }
        catch (cancel:CancellationException) { throw cancel }
        catch (_:Exception) { null }

    override suspend fun select(folderId:String?) {
        local.select(folderId)
        choosingRoot=folderId==null
        selected=folderId ?: withContext(Dispatchers.IO) { local.legacyFolder?.takeIf { group(it)!=null } }
        if(selected!=folderId) local.select(selected)
        // A guest uses another account's engine certificate. Using the ordinary identity
        // here would retire the target account's own key on every other folder.
        val row = withContext(Dispatchers.IO) { group() }
        currentMobileId = local.mobileId?.let { id ->
            val anchor = row?.anchor()
            when {
                row == null || anchor == scope -> id
                anchor != null -> guestMobileId(id, anchor)
                else -> row.members().getValue(registry.key(row.text("folderId"))).jsonObject["mobileId"]
                    ?.jsonPrimitive?.content ?: com.hea.cli.mobile.storage.storageKey(
                    "FlashNAS.sync.retained.v1\u0000$id\u0000" + row.text("certificate"))
            }
        }
    }
    private fun group(id:String?=selected) = id?.let(registry::binding)?.takeIf { it["members"] is JsonObject }
    override suspend fun shared(id:String?) = withContext(Dispatchers.IO) { group(id ?: local.legacyFolder)!=null }
    override suspend fun location():JsonObject = withContext(Dispatchers.IO) {
        val result=local.location()
        if(group()==null) result else JsonObject(result + ("sharedBinding" to JsonPrimitive(true)))
    }
    override suspend fun phoneState() = local.saved()
    private fun ownMember(row: JsonObject): Boolean {
        val key = registry.key(row.text("folderId"))
        return row.members()[key]?.jsonObject?.account() == scope
    }
    override suspend fun phoneProof(id: String, path: String): PhoneProof = withContext(Dispatchers.IO) {
        validate()
        check(selected == id) { "sync_foreign_root" }
        val binding = registry.verifiedRoot(id, path, local.rootBinding.baseFile)
        val row = group(id)
        val owner = if (row == null) local else verifiedOwner(row)
        val state = requireNotNull(local.saved()) { "sync_foreign_root" }
        check(if (row == null) "sharedGrant" !in state else ownMember(row)) { "sync_foreign_root" }
        val session = grant(scope)
        validate()
        PhoneProof(binding, owner.certificate(), session, row == null || permitted(row,scope,state))
    }
    private suspend fun requireMemberFiles() = withContext(Dispatchers.IO) {
        val row=group() ?: return@withContext
        validate()
        val state=requireNotNull(saved()) { "sync_not_joined" }
        val enrollment=requireNotNull(state["enrollment"] as? JsonObject) { "sync_not_joined" }
        check("leaving" !in state && "pendingRevoke" !in state && enrollment["folderId"]==row["folderId"])
        local.locations.verifiedRoot(row.text("folderId"),row.text("path"),local.rootBinding.baseFile)
        val status=channel(scope).status(enrollment)
        check(status.confirms(enrollment) && status["state"]?.jsonPrimitive?.content in
            setOf("scanning","syncing","waiting","upToDate","paused")) { "sync_not_joined" }
        validate()
    }
    override suspend fun files(path:String,page:Int):JsonObject {
        requireMemberFiles()
        return local.files(path,page)
    }
    override suspend fun importFile():JsonObject {
        requireMemberFiles()
        return local.importFileChecked(::requireMemberFiles)
    }
    override suspend fun exportFile(path:String):JsonObject {
        requireMemberFiles()
        return local.exportFileChecked(path,::requireMemberFiles)
    }
    override suspend fun removeFile(path:String):JsonObject {
        requireMemberFiles()
        return local.removeFile(path)
    }
    private suspend fun owner(row:JsonObject): AndroidSyncNative {
        val anchor = row.anchor()
        check(!draining(row)) { "sync_engine_in_use" }
        val native = if (anchor != null) engine(anchor) else {
            val certificate = row.text("certificate")
            retainedEngines.getOrPut(certificate) {
                local.retainedEngine(retainedSyncRoot(context.noBackupFilesDir, certificate))
            }
        }
        native.select(row.text("folderId"))
        return native
    }

    private suspend fun source(path:String, expected:Choice?=null):Choice? {
        for (stored in runtime.accountSessions.common.accounts()) {
            if (expected!=null && stored.scope!=expected.source) continue
            if (stored.scope.server==scope.server || !stored.session.permits(System.currentTimeMillis())) continue
            if(!File(runtime.storage.accountRoot(stored.scope),"sync").isDirectory) continue
            val peer=attempt { engine(stored.scope) } ?: continue
            for(id in attempt { peer.folders() }.orEmpty()) {
                if (!AndroidSyncLocations.uuid.matches(id)) continue
                val row=peer.locations.binding(id) ?: continue
                if(row["path"]!=JsonPrimitive(path) || registry.binding(id)!=null) continue
                if(row["members"] is JsonObject && row.members().values.any { it.jsonObject.account().server==scope.server }) continue
                val result=attempt {
                    peer.select(id)
                    val proof=peer.locations.verifiedRoot(id,path,peer.rootBinding.baseFile)
                    val saved=requireNotNull(peer.saved())
                    val enrollment=requireNotNull(saved["enrollment"] as? JsonObject)
                    val current=grant(stored.scope)
                    val savedGrant=saved["sharedGrant"] ?: (row["members"] as? JsonObject)
                        ?.get(peer.locations.key(id))?.jsonObject?.get("grant")
                    check(savedGrant==null || savedGrant==JsonPrimitive(current))
                    check(enrollment["folderId"]==JsonPrimitive(id) && "leaving" !in saved && "pendingRevoke" !in saved)
                    val anchor=if(row["members"] is JsonObject) owner(row) else peer
                    val certificate=anchor.certificate()
                    check(row["certificate"]==null || row["certificate"]==JsonPrimitive(certificate))
                    Choice(proof,id,stored.scope,enrollment,current,certificate)
                }
                if(result!=null && (expected!=null || attempt {
                    withTimeoutOrNull(10_000) { authorized(result);true }
                }==true)) return result
            }
        }
        return null
    }
    private suspend fun authorized(item:Choice) {
        val status=channel(item.source).status(item.enrollment)
        check(status.confirms(item.enrollment) && status["state"]?.jsonPrimitive?.content in
            setOf("scanning","syncing","waiting","upToDate","paused") && grant(item.source)==item.grant) { "sync_foreign_root" }
    }
    private fun JsonObject.confirms(enrollment:JsonObject) =
        this["location"] is JsonObject && syncMembers(enrollment)?.singleOrNull() == enrollment["enrollmentId"] &&
            enrollment["enrollmentId"] != null

    override suspend fun directories(path:String,page:Int,requestPermission:Boolean):JsonObject {
        val listing=local.reviewedDirectories(path,page,requestPermission) { row,_ -> ownMember(row) }
        if(!choosingRoot) return listing
        choice=null
        if(listing["rootConflict"]!=JsonPrimitive("blocked")) return listing
        val candidate=withContext(Dispatchers.IO) { source(path) } ?: return listing
        validate()
        val token=newOperationId().replace("-","")
        choice=token to candidate
        return JsonObject((listing-"rootConflict")+buildJsonObject {put("canSelect",true);put("sharedTicket",token)})
    }

    private fun receipt(id:String)=File(runtime.storage.accountRoot(scope),"sync/mobile-$id.json")
    override suspend fun configureShared(ticket:String,request:JsonObject,wire:AccessWire):JsonObject = withContext(Dispatchers.IO) {
        val item=choice?.takeIf { it.first==ticket }?.second ?: error("sync_foreign_root")
        val path=item.root.text("path")
        val key=registry.key(item.id)
        val current=grant(scope)
        val journal=receipt(item.id)
        val intent=buildJsonObject {
            put("grant",current);put("source",item.source.member(item.grant));put("certificate",item.certificate)
            put("marker",item.root.getValue("marker"));put("identity",item.root.getValue("identity"))
            put("path",path);put("enrollment",item.enrollment.getValue("enrollmentId"))
            put("configure",request)
        }
        val old=openAtomicReadOrNull(journal)?.bufferedReader()?.use { Json.parseToJsonElement(it.readText()).jsonObject }
        val previous=old?.takeIf { it-"configure"==intent-"configure" &&
            it.getValue("configure").jsonObject["location"]==request["location"] }
        // Only an already registered folder needs the previous receipt. A new review
        // of a reusable root has a fresh proof tied to the current operation ID.
        val prior=previous?.getValue("configure")?.jsonObject
        val review=wire.call("sync.reviewRoot",buildJsonObject {
            put("operationId",request.getValue("operationId"));put("location",request.getValue("location"))
        },false)
        val params=when(review.text("kind")) {
            "registered" -> {
                check(prior!=null && review["folderId"]==JsonPrimitive(item.id)) { "sync_location_overlap" }
                prior
            }
            "fresh","existingFiles" -> {
                check("reuseProof" !in request) { "sync_foreign_root" }
                prior?.takeIf { "reuseProof" !in it } ?: request
            }
            "reusable" -> {
                check("reuseProof" in request && review["proof"]==request["reuseProof"]) { "sync_foreign_root" }
                request
            }
            else -> error("sync_location_overlap")
        }
        check(source(path,item)==item)
        authorized(item)
        validate()
        local.select(item.id)
        check(local.saved()==null && !local.rootBinding.baseFile.exists() && local.legacyFolder!=item.id) { "sync_location_already_bound" }
        check(journal.parentFile!!.isDirectory || journal.parentFile!!.mkdirs())
        if(params!=prior) atomicWrite(journal,intent.toString())
        val result=try {
            wire.call("sync.configure",buildJsonObject { put("mobileFolderId",item.id);put("configure",params) },true)
        } catch(error:SyncRevisionConflict) {
            atomicWrite(journal,"{}")
            throw error
        }
        check(result["folderId"]==JsonPrimitive(item.id) && result["location"] is JsonObject &&
            result["available"]==JsonPrimitive(true) && result["state"]?.jsonPrimitive?.content !in
            setOf("rootUnavailable","engineUnavailable","error")) { "sync_space_unavailable" }
        authorized(item)
        validate()
        check(grant(scope)==current && source(path,item)==item)
        val source=engine(item.source)
        source.select(item.id)
        val priorMembers = (item.root["members"] as? JsonObject).orEmpty()
        val sourceKey = source.locations.key(item.id)
        val sourceMember = JsonObject(priorMembers[sourceKey]?.jsonObject.orEmpty() + item.source.member(item.grant))
        val members = JsonObject(priorMembers + mapOf(sourceKey to sourceMember, key to scope.member(current)))
        source.locations.share(item.id,source.rootBinding.baseFile,item.root,key,members,item.certificate)
        choice=null
        result
    }

    private data class Active(val row:JsonObject, val peers:Map<AccountScope,SyncEngineConfiguration.Member>)
    private val applied=mutableMapOf<String,Active>()
    private val unavailable=mutableSetOf<String>()

    private suspend fun <T> preservingSelection(block:suspend ()->T):T = withContext(Dispatchers.IO) {
        try { block() } finally { withContext(NonCancellable) { local.select(selected) } }
    }
    private suspend fun permitted(row:JsonObject, account:AccountScope, state:JsonObject):Boolean {
        val key=engine(account).locations.key(row.text("folderId"))
        val member=row.members()[key]?.jsonObject ?: return false
        return member.account()==account && (state["sharedGrant"] ?: member["grant"])==JsonPrimitive(grant(account))
    }
    override suspend fun saved():JsonObject? = withContext(Dispatchers.IO) {
        val state=local.saved() ?: return@withContext null
        val row=group() ?: return@withContext state
        if(attempt { permitted(row,scope,state) }==true) state else null
    }
    override suspend fun save(value:JsonObject) = withContext(Dispatchers.IO) {
        val shared=group()!=null && ("enrollment" in value || "pending" in value)
        if(shared) {
            validate()
            local.save(JsonObject(value+("sharedGrant" to JsonPrimitive(grant(scope)))))
        } else local.save(value)
        sampleAt=null
    }
    private suspend fun intent(row:JsonObject, account:AccountScope):JsonObject? {
        val id=row.text("folderId")
        if(!File(runtime.storage.accountRoot(account),"sync").isDirectory) return null
        val peer=engine(account)
        peer.select(id)
        val state=peer.saved() ?: return null
        val enrollment=state["enrollment"] as? JsonObject ?: return null
        if(enrollment["folderId"]!=JsonPrimitive(id) || state["paused"]==JsonPrimitive(true) ||
            "pendingRevoke" in state || "leaving" in state || !permitted(row,account,state)) return null
        return enrollment
    }
    override suspend fun hasSharedWork():Boolean = preservingSelection {
        registry.groups().any { row -> row.members().values.any { attempt { intent(row,it.jsonObject.account()) }!=null } }
    }
    private suspend fun verifiedOwner(row:JsonObject):AndroidSyncNative {
        val anchor=owner(row)
        val id=row.text("folderId")
        check(anchor.locations.key(id)==row.text("anchor") && anchor.certificate()==row.text("certificate"))
        val verified=anchor.locations.verifiedRoot(id,row.text("path"),anchor.rootBinding.baseFile)
        check(verified["marker"]==row["marker"] && verified["members"]==row["members"])
        return anchor
    }
    private suspend fun verifyBinding(row: JsonObject, account: AccountScope) {
        val id = row.text("folderId")
        val peer = engine(account)
        peer.select(id)
        val verified = peer.locations.verifiedRoot(id,row.text("path"),peer.rootBinding.baseFile)
        check(verified["marker"] == row["marker"] && verified["members"] == row["members"])
    }

    private suspend fun install(row:JsonObject, peers:Map<AccountScope,SyncEngineConfiguration.Member>) {
        val key=row.text("anchor")
        val id=row.text("folderId")
        applied.remove(key)
        try {
            // Recheck all survivors, including during a local pause/logout. The other
            // NAS may have disconnected or changed credentials since its last sample.
            val current = peers.filter { (account, member) ->
                attempt {
                    channels.getValue(account).validate()
                    if (intent(row,account) != member.enrollment) return@attempt false
                    verifyBinding(row,account)
                    true
                } == true
            }
            val anchor=if(current.isEmpty()) owner(row) else verifiedOwner(row)
            if(current.isNotEmpty()) validate()
            anchor.replaceShared(id,current.values.toList(),row.text("certificate"))
            if(current.isNotEmpty()) applied[key]=Active(row,current)
            unavailable.remove(key)
        } catch(error:Exception) {
            unavailable.add(key)
            withContext(NonCancellable) {
                (row.anchor()?.let { engines[it] } ?: retainedEngines[row.text("certificate")])?.let { anchor ->
                    try { anchor.select(id);anchor.stop() } catch(_:Exception) { anchor.shutdown() }
                }
            }
            throw error
        }
    }
    private suspend fun trimChannels() {
        val keep=applied.values.flatMap { it.peers.keys }.toSet()
        for(account in channels.keys.toList()) if(account !in keep) channels.remove(account)?.close()
    }
    override suspend fun prepareRefresh(force: Boolean): SharedRefresh = preservingSelection {
        if (!force && sampleAt?.let { SystemClock.elapsedRealtime() - it < 15_000 } == true)
            return@preservingSelection Refresh(null, emptyList(), emptyMap())
        val rows = registry.groups()
        val expected = mutableListOf<Wanted>()
        val probes = mutableMapOf<Wanted, SyncMemberChannel>()
        for (row in rows) for (member in row.members().values) {
            val account = member.jsonObject.account()
            val enrollment = attempt { intent(row,account) } ?: continue
            val item = Wanted(row, account, enrollment)
            expected += item
            attempt {
                verifyBinding(row,account)
                channel(account)
            }?.let { probes[item] = it }
        }
        Refresh(rows, expected, probes)
    }

    private suspend fun probe(transport: SyncMemberChannel, enrollment: JsonObject) = attempt {
        withTimeoutOrNull(10_000) {
            transport.status(enrollment).takeIf { it.confirms(enrollment) && it["state"] != JsonPrimitive("paused") }
        }
    }

    private inner class Refresh(
        val rows: List<JsonObject>?,
        val expected: List<Wanted>,
        val probes: Map<Wanted, SyncMemberChannel>,
    ) : SharedRefresh {
        private var observations = emptyMap<Wanted, JsonObject>()
        private var invalidated = false

        override suspend fun read() {
            // One sequential stream per account. No engine, registry, selected root
            // or channel-map access while another NAS may be taking its full timeout.
            observations = coroutineScope {
                probes.entries.groupBy { it.value }.map { (transport, entries) ->
                    async(Dispatchers.IO) {
                        entries.mapNotNull { (item, _) ->
                            probe(transport, item.enrollment)?.let { item to it }
                        }
                    }
                }.awaitAll().flatten().toMap()
            }
        }

        override suspend fun install(): Boolean = preservingSelection {
            if (rows == null) return@preservingSelection wanted.isNotEmpty()
            validate()
            val current = registry.groups()
            for (active in applied.values.toList()) {
                if (active.row !in current) attempt { install(active.row, emptyMap()) }
            }
            if (current != rows) {
                invalidated = true
                sampleAt = null
                trimChannels()
                return@preservingSelection true
            }
            for (row in rows) {
                val peers = mutableMapOf<AccountScope, SyncEngineConfiguration.Member>()
                for (item in observations.keys) {
                    if (item.row != row) continue
                    val transport = probes.getValue(item)
                    if (channels[item.account] !== transport) continue
                    attempt {
                        transport.validate()
                        SyncEngineConfiguration.Member(item.enrollment, transport.address())
                    }?.let { peers[item.account] = it }
                }
                // A failed or incompatible member read removes only its live
                // connection. A complete folder observation owns durable revocation.
                attempt { install(row, peers) }
            }
            trimChannels()
            wanted = expected
            sampleAt = SystemClock.elapsedRealtime()
            wanted.isNotEmpty()
        }

        override suspend fun additionalSamples(current: Set<JsonElement>): List<SyncSample> = preservingSelection {
            val missing = SyncSample(buildJsonObject { put("state","waiting") }, buildJsonObject {})
            if (invalidated) return@preservingSelection listOf(missing)
            wanted.mapNotNull { item ->
                val member = applied[item.row.text("anchor")]?.peers?.get(item.account)
                if (member?.enrollment != item.enrollment) return@mapNotNull missing
                if (item.account == scope) return@mapNotNull if (item.row["folderId"] in current) null else missing
                val transport = channels[item.account] ?: return@mapNotNull missing
                val localState = attempt {
                    transport.validate()
                    val anchor = verifiedOwner(item.row)
                    anchor.memberStatus(member.enrollment, false, transport.owner, member.bridge, includePath = false)
                } ?: return@mapNotNull missing
                val observed = observations[item]
                SyncSample(localState, member.enrollment, MemberObservation(item.account, transport.participant) {
                    transport.validate()
                    // Reuse this refresh's response only, never the previous interval's.
                    observed ?: probe(transport, member.enrollment)
                })
            }
        }
    }

    // Drop trust immediately, without waiting for another NAS to answer a status request.
    private suspend fun detach(row:JsonObject,account:AccountScope) {
        val previous=applied[row.text("anchor")]?.peers.orEmpty()
        install(row,previous-account)
        sampleAt=null
    }
    private fun draining(row: JsonObject): Boolean {
        val anchor = row.anchor()
        return if (anchor != null) runtime.removingSyncMember(anchor)
        else row.members().values.all { runtime.removingSyncMember(it.jsonObject.account()) }
    }

    override suspend fun invalidateMember(scope:AccountScope) = preservingSelection {
        choice=null
        if (runtime.removingSyncMember(scope)) {
            // Do not re-install the surviving peers onto an engine about to move.
            // The next refresh re-reads the registry and validates their own grants.
            val rows = registry.groups().filter(::draining)
            val certificates = rows.map { it.text("certificate") }.toSet()
            engines[scope]?.shutdown()
            if (scope != this@AndroidSharedSync.scope) engines.remove(scope)
            for (cert in certificates) retainedEngines.remove(cert)?.shutdown()
            applied.entries.removeAll { it.value.row.text("certificate") in certificates }
            wanted = wanted.filterNot { it.account == scope || it.row.text("certificate") in certificates }
        }
        for(active in applied.values.toList()) if(scope in active.peers || active.row.anchor()==scope) {
            attempt { detach(active.row,scope) }
        }
        channels.remove(scope)?.close()
        sampleAt=null
    }
    override suspend fun start():String = withContext(Dispatchers.IO) {
        val row=group() ?: return@withContext local.start()
        validate()
        local.ensureFiles()
        val anchor=verifiedOwner(row)
        anchor.start().also { check(anchor.certificate()==row.text("certificate")) { "sync_identity_changed" } }
    }
    override suspend fun apply(enrollment:JsonObject,paused:Boolean) {
        if(!shared(selected)) return local.apply(enrollment,paused)
        check(enrollment["folderId"]==JsonPrimitive(selected))
        if(paused) stop() else refreshShared(true)
    }
    override suspend fun status() = progress(includePath = true)
    override suspend fun summaryStatus() = progress(includePath = false)

    private suspend fun progress(includePath: Boolean): JsonObject = withContext(Dispatchers.IO) {
        val row=group() ?: return@withContext if (includePath) local.status() else local.summaryStatus()
        val key=row.text("anchor")
        val validRoot = attempt {
            local.locations.verifiedRoot(row.text("folderId"),row.text("path"),local.rootBinding.baseFile)
            verifiedOwner(row)
        }
        if(validRoot==null) {
            attempt { detach(row,scope) }
            return@withContext buildJsonObject {
                put("state","rootUnavailable")
                put("connectionPath","disconnected")
            }
        }
        val active=applied[key]?.peers?.get(scope)
        val transport=channels[scope]
        if(active!=null && transport!=null) {
            if (attempt { transport.validate(); true } == true) {
                // The local REST sampler can miss a tick without revoking a valid
                // member. Never carry its previous completion across the failure.
                return@withContext attempt {
                    validRoot.memberStatus(active.enrollment,false,transport.owner,active.bridge,includePath)
                } ?: buildJsonObject { put("state","waiting") }
            }
            attempt { detach(row,scope) }
        }
        buildJsonObject {
            put("state",if(key in unavailable) "rootUnavailable" else "waiting")
            put("connectionPath","disconnected")
        }
    }
    override suspend fun scan() = withContext(Dispatchers.IO) {
        val row=group() ?: return@withContext local.scan()
        check(applied[row.text("anchor")]?.peers?.containsKey(scope)==true) { "sync_not_joined" }
        verifiedOwner(row).scanShared(row.text("folderId"))
    }
    override suspend fun stop() = preservingSelection {
        val row=group() ?: return@preservingSelection local.stop()
        detach(row,scope)
        trimChannels()
    }
    override suspend fun shutdown() = withContext(NonCancellable+Dispatchers.IO) {
        for(engine in engines.values + retainedEngines.values) try { engine.shutdown() } catch (_:Exception) { log.warn("sync.engine_shutdown_failed",emptyMap()) }
        retainedEngines.clear()
        engines.keys.retainAll(setOf(scope))
        applied.clear()
        for(channel in channels.values) try { channel.close() } catch (_:Exception) { log.warn("sync.channel_close_failed",emptyMap()) }
        channels.clear()
        sampleAt=null
        wanted=emptyList()
        choice=null
    }
}
