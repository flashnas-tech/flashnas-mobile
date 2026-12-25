package com.hea.cli.mobile.miniapp

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.AuthorizationStatus
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

class SyncRevisionConflict : Exception("sync_revision_changed")

/** Durable account storage. Engine-private paths and secrets stay inside the platform. */
interface SyncNative {
    val available: Boolean
    suspend fun select(folderId: String?) {}
    suspend fun folders(): List<String> = emptyList()
    suspend fun shutdown() = stop()
    suspend fun location():JsonObject = buildJsonObject{}
    suspend fun directories(path:String,page:Int,requestPermission:Boolean):JsonObject = error("sync_location_unavailable")
    suspend fun creationParent(path:String,page:Int,requestPermission:Boolean):JsonObject = error("sync_location_unavailable")
    suspend fun createDirectory(path:String,name:String):JsonObject = error("sync_location_unavailable")
    suspend fun setLocation(path:String,acceptExisting:Boolean, previousMarker:String?=null):JsonObject = error("sync_location_unavailable")
    suspend fun saved(): JsonObject?
    suspend fun save(value: JsonObject)
    suspend fun start(): String
    suspend fun apply(enrollment: JsonObject, paused: Boolean)
    suspend fun status(): JsonObject
    suspend fun pause(paused: Boolean)
    suspend fun scan()
    suspend fun stop()
    fun newOperationId(): String
    val mobileId: String? get() = null
    val deviceName: String
    suspend fun files(path: String, page: Int): JsonObject
    suspend fun importFile(): JsonObject
    suspend fun exportFile(path: String): JsonObject
    suspend fun removeFile(path: String): JsonObject
}

/** The service needs counters, never a route classification probe. */
internal interface SyncSummaryNative {
    suspend fun summaryStatus(): JsonObject
}

internal data class SyncParticipant(val grant: AuthorizationStatus, val device: String?, val account: String)

internal class MemberObservation(val scope: AccountScope, val participant: SyncParticipant? = null,
    val read: suspend () -> JsonObject?)

/** Private to the execution window. Never expose participating accounts through the mini-app JSON. */
internal data class SyncWindowSummary(
    val status: JsonObject,
    val local: Boolean = false,
    val members: List<SyncParticipant> = emptyList(),
) {
    fun participants(current: SyncParticipant): List<SyncParticipant> = buildList {
        if (local) add(current)
        addAll(members.filter { it.grant.scope != current.grant.scope }.distinctBy { it.grant.scope }
            .sortedWith(compareBy({ it.grant.scope.server.deviceId }, { it.grant.scope.userId })))
    }
}

internal data class SyncSample(
    val local: JsonObject,
    val enrollment: JsonObject,
    // A different account may contribute its own registered folder only. Its
    // dedicated channel never receives an ordinary list or a mutation.
    val member: MemberObservation? = null,
)

internal interface SharedRefresh {
    // Only this read runs without the folder lock. Capture immutable channel and
    // enrollment references during preparation, then validate again on install.
    suspend fun read()
    suspend fun install(): Boolean
    suspend fun additionalSamples(current: Set<JsonElement>): List<SyncSample> = emptyList()
}

/** Android provides disk identity, member-specific transports and the single engine owner. */
internal interface SharedSyncNative {
    suspend fun configureShared(ticket: String, request: JsonObject, wire: AccessWire): JsonObject
    suspend fun prepareRefresh(force: Boolean): SharedRefresh
    suspend fun refreshShared(force: Boolean): Boolean = prepareRefresh(force).run {
        read()
        install()
    }
    suspend fun hasSharedWork(): Boolean
    suspend fun shared(id: String?): Boolean
    suspend fun invalidateMember(scope: com.hea.cli.common.scope.AccountScope)
}

/** One instance per AccountScope, retained by the account runtime across WebViews. */
class SyncCoordinator(private val wire: AccessWire, private val native: SyncNative,
    private val checkSession: suspend () -> Unit) : SyncDevice {
    private val gate = Mutex()
    private val sampling = Mutex()
    // Native selection is mutable. Network confirmation uses an immutable observation
    // and may finish after a pause, a leave/rejoin of the same folder, or a shutdown.
    private var progressEpoch = Any()
    private fun changed() { progressEpoch = Any() }
    private val sharing get() = native as? SharedSyncNative
    override val supportsSharedFolder get() = sharing != null
    override suspend fun directories(path: String, page: Int, requestPermission: Boolean) = inFolder(null) {
        check(sharing != null)
        native.directories(path, page, requestPermission).also { checkSession() }
    }
    override suspend fun configureShared(ticket: String, request: JsonObject) = gate.withLock {
        checkSession()
        changed()
        val reply = requireNotNull(sharing).configureShared(ticket, request, wire)
        checkSession()
        val id = reply.getValue("folderId").jsonPrimitive.content
        native.select(id)
        // Once the root is registered, a failed enrollment belongs to its detail page.
        // Never turn an uncertain enrollment into another configure operation.
        try {
            joinLocked(id, confirmedShared = true)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            checkSession()
            return@withLock JsonObject(reply + ("joinPending" to JsonPrimitive(true)))
        }
        checkSession()
        reply
    }
    internal suspend fun invalidateMember(scope: com.hea.cli.common.scope.AccountScope) = gate.withLock {
        changed()
        sharing?.invalidateMember(scope)
    }
    internal suspend fun refreshSharedOnly() = gate.withLock {
        checkSession()
        changed()
        (sharing?.refreshShared(true) == true).also { checkSession() }
    }
    private suspend fun <T> inFolder(folderId: String?, block: suspend () -> T): T = gate.withLock {
        checkSession(); native.select(folderId); block()
    }
    override fun folder(folderId: String): SyncDevice {
        require(folderId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "invalid_sync_folder" }
        return object : SyncDevice {
            override suspend fun directories(path:String,page:Int,requestPermission:Boolean)=inFolder(folderId){native.directories(path,page,requestPermission).also{checkSession()}}
            override suspend fun creationParent(path:String,page:Int,requestPermission:Boolean)=inFolder(folderId){native.creationParent(path,page,requestPermission).also{checkSession()}}
            override suspend fun createDirectory(path:String,name:String)=inFolder(folderId){native.createDirectory(path,name).also{checkSession()}}
            override suspend fun setLocation(path:String,acceptExisting:Boolean, previousMarker:String?)=inFolder(folderId){changed();native.setLocation(path,acceptExisting,previousMarker).also{checkSession()}}
            override suspend fun reviewPhone(path: String) = reviewPhoneFolder(folderId, path)
            override suspend fun status() = inFolder(folderId) { localStatusLocked() }
            override suspend fun observedStatus(server: JsonObject): JsonObject {
                check(server["folderId"] == JsonPrimitive(folderId)) { "sync_state_invalid" }
                return observeProgress(folderId, server)
            }
            override suspend fun observeServer(status: JsonObject) = inFolder(folderId) { observeServerLocked(status); Unit }
            override suspend fun join() = inFolder(folderId) { joinLocked(folderId) }
            override suspend fun joinShared() = inFolder(folderId) { joinLocked(folderId, confirmedShared = true) }
            override suspend fun pause(paused: Boolean) = inFolder(folderId) { pauseLocked(paused) }
            override suspend fun scan() = inFolder(folderId) { scanLocked() }
            override suspend fun leave() = inFolder(folderId) { leaveLocked(folderId) }
            override suspend fun files(path: String, page: Int) = inFolder(folderId) { native.files(path,page) }
            override suspend fun importFile() = inFolder(folderId) { changed(); native.importFile().also { checkSession() } }
            override suspend fun exportFile(path: String) = inFolder(folderId) { native.exportFile(path).also { checkSession() } }
            override suspend fun removeFile(path: String) = inFolder(folderId) { changed(); native.removeFile(path).also { checkSession() } }
        }
    }
    override suspend fun status() = inFolder(null) { localStatusLocked() }
    override suspend fun observedStatus(server: JsonObject) = observeProgress(null, server)
    override suspend fun observeServer(status:JsonObject) = inFolder(null) { observeServerLocked(status); Unit }
    override suspend fun join() = inFolder(null) { joinLocked(null) }
    override suspend fun pause(paused:Boolean) = inFolder(null) { pauseLocked(paused) }
    override suspend fun scan() = inFolder(null) { scanLocked() }
    override suspend fun leave() = inFolder(null) { leaveLocked(null) }

    // Keep the highest revision that proved this exact registration alive. Revision
    // numbers describe membership, not transfer progress. Absence at the very same
    // revision is contradictory, and cannot invalidate a confirmed registration.
    private data class Registration(val member: AccountScope?, val folder: JsonElement, val enrollment: JsonElement)
    private val observedRevisions = mutableMapOf<Registration, Long>()

    private fun membershipLocked(status: JsonObject, enrollment: JsonObject, member: AccountScope? = null): Boolean? {
        val ids = status.syncMembers(enrollment) ?: return null
        val id = enrollment.getValue("enrollmentId").jsonPrimitive
        val key = Registration(member, enrollment.getValue("folderId"), id)
        val revision = status.syncRevision() ?: return null
        val previous = observedRevisions[key] ?: enrollment.syncRevision()
        if (previous != null && revision < previous) return null
        if (id !in ids) return if (revision == previous) null else false
        observedRevisions[key] = revision
        return true
    }

    private fun minimumRevision(candidate: PhoneCandidate): Long {
        val row = candidate.enrollment ?: return 0
        val key = Registration(null, row.getValue("folderId"), row.getValue("enrollmentId"))
        return maxOf(observedRevisions[key] ?: 0, row.syncRevision() ?: 0)
    }

    // A picker is not a status poll. In particular, do not let a filtered list
    // invalidate an enrollment or start/identify a phone while reviewing it.
    private suspend fun reviewPhoneFolder(id: String, path: String): SyncPhoneReview {
        val candidate = inFolder(id) { native.phoneCandidate(id, path) }
        val directory = wire.readPhoneFolder(id, inFolder(id) { minimumRevision(candidate) })
        checkSession()
        if (candidate.pending != null) check(directory["location"] == candidate.saved["phoneLocation"]) {
            "sync_state_invalid"
        }
        val original = candidate.enrollment
        val member = if (original != null) {
            try { wire.readPhoneMember(directory, original) }
            catch (_: SyncSessionMemberMissing) {
                // The directory itself might have been withdrawn between the reads.
                val current = wire.readPhoneFolder(id, directory.getValue("revision").jsonPrimitive.long)
                check(current["revision"] == directory["revision"] && current["location"] == directory["location"]) {
                    "sync_state_invalid"
                }
                null
            }
        } else null
        return inFolder(id) {
            check(native.phoneCandidate(id, path) == candidate &&
                directory.getValue("revision").jsonPrimitive.long >= minimumRevision(candidate)) { "sync_state_invalid" }
            if (member != null && candidate.proof.consentCurrent) {
                check(membershipLocked(member, requireNotNull(original)) == true) { "sync_state_invalid" }
                return@inFolder SyncPhoneReview(phoneReply(directory, candidate.saved, member))
            }
            // No session membership was proven. Offer a separate, explicit grant
            // only after an authenticated, usable directory read and local proof.
            val ticket = native.newOperationId()
            val local = JsonObject(native.location() + buildJsonObject {
                put("available", true); put("joined", false); put("state", "disabled")
            })
            checkSession()
            val reply = buildJsonObject {
                put("server", directory); put("local", local)
                put("recoveryTicket", ticket)
                put("recovery", when (candidate.record) {
                    PhoneRecord.MEMBER -> "authorize"
                    PhoneRecord.RETAINED -> "start"
                    PhoneRecord.RECEIPT -> "receipt"
                })
            }
            SyncPhoneReview(reply, ticket) {
                inFolder(id) { confirmPhoneLocked(candidate, directory) }
            }
        }
    }

    private suspend fun phoneReply(directory: JsonObject, saved: JsonObject, member: JsonObject): JsonObject {
        val local = statusLocked(saved)
        return buildJsonObject {
            put("server", directory)
            put("local", confirmedProgress(local, member, saved.getValue("enrollment").jsonObject))
        }
    }

    private suspend fun confirmPhoneLocked(candidate: PhoneCandidate, reviewed: JsonObject): JsonObject {
        val id = candidate.id
        suspend fun recheck() {
            checkSession()
            check(native.phoneCandidate(id, candidate.path) == candidate) { "sync_foreign_root" }
        }
        recheck()
        val directory = wire.readPhoneFolder(id, minimumRevision(candidate))
        check(directory["location"] == reviewed["location"] && directory["revision"] == reviewed["revision"]) { "sync_state_invalid" }
        val original = candidate.enrollment
        if (original != null) {
            val member = try { wire.readPhoneMember(directory, original) } catch (_: SyncSessionMemberMissing) { null }
            if (member != null) {
                recheck()
                if (!candidate.proof.consentCurrent) {
                    // The member is live, but this shared directory has no current
                    // local grant. Only this explicit consent renews our own entry.
                    check(candidate.shared) { "sync_foreign_root" }
                    changed()
                    native.save(candidate.saved)
                    checkSession()
                    if (!candidate.keepPaused) native.apply(original, false)
                }
                return phoneReply(directory, candidate.saved, member)
            }
        }
        recheck()
        changed()
        try {
            val engine = native.start()
            recheck()
            val request = candidate.pending ?: buildJsonObject {
                put("operationId", native.newOperationId()); put("expectedRevision", directory.getValue("revision"))
                put("folderId", id); put("deviceId", engine); put("deviceName", native.deviceName)
                if (directory["supportsMobileIdentity"] == JsonPrimitive(true)) native.mobileId?.let { put("mobileId", it) }
            }
            check(request["deviceId"] == JsonPrimitive(engine) &&
                ("mobileId" !in request || request["mobileId"] == native.mobileId?.let { JsonPrimitive(it) })) { "sync_identity_changed" }
            val previous = original ?: candidate.saved["phonePrevious"] as? JsonObject
            val pending = buildJsonObject {
                put("pending", request); put("paused", candidate.keepPaused)
                put("phoneSession", candidate.proof.session); put("phoneCertificate", candidate.proof.certificate)
                put("phoneLocation", directory.getValue("location"))
                previous?.let { put("phonePrevious", it) }
            }
            if (candidate.pending == null) native.save(pending)
            checkSession()
            val enrolled = candidate.saved["phoneReceipt"] as? JsonObject ?: try {
                wire.call("sync.enroll", request, true).also { row ->
                    checkSession()
                    row.checkEnrollment(id, previous, request)
                    native.save(JsonObject(pending + ("phoneReceipt" to row)))
                }
            } catch (conflict: SyncRevisionConflict) {
                // Drop only the rejected request. Keep the original member for
                // the next authenticated check, without restarting a stale grant.
                checkSession()
                native.save(buildJsonObject {
                    previous?.let { put("enrollment", it) }
                    put("paused", true)
                })
                throw conflict
            }
            enrolled.checkEnrollment(id, previous, request)
            val refreshed = wire.readPhoneFolder(id, requireNotNull(enrolled.syncRevision()))
            check(refreshed["location"] == directory["location"]) { "sync_state_invalid" }
            val member = wire.readPhoneMember(refreshed, enrolled)
            checkSession()
            val after = native.phoneCandidate(id, candidate.path)
            check(after.proof == candidate.proof.copy(consentCurrent = true) && after.pending == request && after.saved["phoneReceipt"] == enrolled) { "sync_foreign_root" }
            val saved = buildJsonObject {
                put("enrollment", enrolled); put("paused", candidate.keepPaused)
                request["mobileId"]?.let { put("identifiedMobile", it) }
            }
            native.save(saved)
            if (candidate.keepPaused) native.stop() else native.apply(enrolled, false)
            checkSession()
            return phoneReply(refreshed, saved, member)
        } catch (error: Exception) { stopAfterFailure(error) }
    }

    private suspend fun observeServerLocked(status:JsonObject): JsonObject? {
        checkSession()
        val saved=native.saved() ?: return null
        val enrolled=saved["enrollment"] as? JsonObject ?: return saved
        val present = membershipLocked(status, enrolled) ?: return saved
        val folderId = enrolled.getValue("folderId")
        val enrolledId = enrolled.getValue("enrollmentId")
        if(!present) {
            changed()
            native.stop()
            val cleared = buildJsonObject { put("paused", true) }
            native.save(cleared)
            return cleared
        }
        val mobile = native.mobileId ?: return saved
        if (status["supportsMobileIdentity"] != JsonPrimitive(true) ||
            saved["identifiedMobile"]?.jsonPrimitive?.content == mobile || saved["leaving"] != null ||
            saved["pendingRevoke"] != null) return saved
        val params = buildJsonObject {
            put("folderId", folderId)
            put("enrollmentId", enrolledId)
            put("mobileId", mobile)
        }
        try {
            val reply = wire.call("sync.identifyMobile",params,true)
            checkSession()
            if (reply["registered"] == JsonPrimitive(true)) {
                val identified = JsonObject(saved + ("identifiedMobile" to JsonPrimitive(mobile)))
                native.save(identified)
                return identified
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Retry next observation. Metadata registration does not interrupt active transfers.
            checkSession()
        }
        return saved
    }
    private suspend fun observeProgress(folderId: String?, server: JsonObject): JsonObject {
        val (sample, epoch) = inFolder(folderId) {
            val saved = observeServerLocked(server)
            val local = statusLocked(saved)
            val enrollment = saved?.get("enrollment") as? JsonObject ?: JsonObject(emptyMap())
            SyncSample(local, enrollment) to progressEpoch
        }
        val result = confirm(sample, server, epoch)
        gate.withLock {
            checkSession()
            check(epoch === progressEpoch) { "sync_state_invalid" }
        }
        return result
    }

    private suspend fun currentObservation(server: JsonObject?, enrollment: JsonObject, epoch: Any,
                                           member: AccountScope? = null): JsonObject? {
        if (server == null) return null
        return gate.withLock {
            checkSession()
            if (epoch !== progressEpoch) return@withLock null
            val key = Registration(member, enrollment["folderId"] ?: return@withLock null,
                enrollment["enrollmentId"] ?: return@withLock null)
            val previous = observedRevisions[key]
            if (previous != null && (server.syncRevision() ?: -1L) < previous) return@withLock null
            // Remember only positive evidence. This path must never stop or save.
            membershipLocked(server, enrollment, member)
            server
        }
    }

    private suspend fun confirm(sample: SyncSample, observation: JsonObject?, epoch: Any): JsonObject {
        val (local, enrollment) = sample
        val server = currentObservation(observation, enrollment, epoch) ?: return confirmedProgress(local, null, enrollment)
        val params = memberConfirmation(local, server, enrollment)
            ?: return confirmedProgress(local, server, enrollment)
        checkSession()
        val member = try {
            wire.call("sync.status", params, false)
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        checkSession()
        // This read is evidence only. Older servers can reject the request or return
        // a directory-wide result. Neither response may revoke a saved enrollment.
        val scoped = member?.takeIf {
            (it["devices"] as? JsonArray)?.size == 1 &&
                (it.syncRevision() ?: return@takeIf false) >= (server.syncRevision() ?: return@takeIf false)
        }
        return confirmedProgress(local, currentObservation(scoped, enrollment, epoch), enrollment)
    }

    private suspend fun localStatusLocked(): JsonObject {
        val saved = native.saved()
        return confirmedProgress(statusLocked(saved), null, JsonObject(emptyMap()))
    }

    // A mutation acknowledges a local action. Only an observed NAS status can
    // confirm completion, even if the engine still reports its previous idle sample.
    private suspend fun mutationStatus(): JsonObject {
        val status = native.status()
        checkSession()
        return confirmedProgress(status, null, JsonObject(emptyMap()))
    }

    private suspend fun statusLocked(saved: JsonObject?, includeLocation: Boolean = true): JsonObject {
        checkSession()
        val enrollment = saved?.get("enrollment") as? JsonObject
        if (!native.available || enrollment == null) return buildJsonObject {
            put("available", native.available); put("joined", false)
            if (includeLocation) native.location().forEach{(k,v)->put(k,v)}
            put("state", if (native.available) "disabled" else "engineUnavailable")
        }.also { checkSession() }
        val state = when {
            !saved.shouldResume() -> buildJsonObject { put("state","paused"); put("connectionPath","disconnected") }
            !includeLocation && native is SyncSummaryNative -> native.summaryStatus()
            else -> native.status()
        }
        checkSession()
        val location = if (includeLocation) native.location() else emptyMap()
        checkSession()
        return JsonObject(state + location + mapOf("available" to JsonPrimitive(true), "joined" to JsonPrimitive(true)))
    }
    private suspend fun joinLocked(folderId: String?, confirmedShared: Boolean = false): JsonObject {
        changed()
        require((sharing?.shared(folderId) == true) == confirmedShared) { "sync_confirmation_required" }
        checkSession(); check(native.available) { "sync_engine_unavailable" }
        val old = native.saved()
        check(old?.get("phoneSession") == null) { "sync_confirmation_required" }
        check(old?.get("pendingRevoke") == null && old?.get("leaving") == null) { "sync_revocation_pending" }
        try {
        if (old?.get("enrollment") is JsonObject) {
            if (!old.shouldResume()) return buildJsonObject { put("state", "paused") }
            applyBound(old.getValue("enrollment").jsonObject)
            return mutationStatus()
        }
        val id = native.start()
        val status = wire.call("sync.status",buildJsonObject {folderId?.let {put("folderId",it)}},false)
        if (confirmedShared) require(folderId != null && status["folderId"] == JsonPrimitive(folderId)) { "sync_folder_mismatch" }
        require(status["location"] is JsonObject && status["available"]?.jsonPrimitive?.boolean == true) { "sync_space_unavailable" }
        // Persist the request before sending. A lost response retries the same operation,
        // rather than creating an unrelated enrollment under a new certificate.
        val request = old?.get("pending")?.jsonObject ?: buildJsonObject {
            put("operationId",native.newOperationId());put("expectedRevision",status.getValue("revision"))
            if (status["supportsMobileIdentity"]?.jsonPrimitive?.booleanOrNull == true) {
                native.mobileId?.let { put("mobileId", it) }
            }
            put("deviceId",id);put("deviceName",native.deviceName);folderId?.let{put("folderId",it)}
        }
        require(request["deviceId"]?.jsonPrimitive?.content == id) { "sync_identity_changed" }
        native.save(buildJsonObject {put("pending",request)})
            val enrolled = try { wire.call("sync.enroll",request,true) }
            catch (error: SyncRevisionConflict) {
                // Explicit rejection means this request did not commit (or its old
                // enrollment was revoked). Require another user Join, never auto-rejoin.
                native.save(buildJsonObject {put("paused",true)})
                throw error
            }
            checkSession()
            require(folderId==null || enrolled["folderId"]?.jsonPrimitive?.content==folderId) {"sync_folder_mismatch"}
            native.save(buildJsonObject {
                put("enrollment",enrolled)
                put("paused",false)
                request["mobileId"]?.let {put("identifiedMobile",it)}
            })
            native.apply(enrolled,false)
            return mutationStatus()
        } catch (error: Exception) { stopAfterFailure(error) }
    }
    private suspend fun pauseLocked(paused: Boolean): JsonObject {
        changed()
        checkSession()
        val old=native.saved() ?: error("sync_not_joined")
        require(old["enrollment"] is JsonObject) { "sync_not_joined" }
        check(old["pendingRevoke"]==null && old["leaving"]==null) { "sync_revocation_pending" }
        // Persist user intent before applying; auto-resume cannot override a pause.
        native.save(JsonObject(old+("paused" to JsonPrimitive(paused))))
        if (!paused) startBound(old.getValue("enrollment").jsonObject)
        else native.stop()
        return if(paused) buildJsonObject { put("state","paused") } else mutationStatus()
    }
    private suspend fun scanLocked(): JsonObject {
        changed()
        checkSession()
        val saved = native.saved() ?: error("sync_not_joined")
        check(saved.shouldResume()) { "sync_paused" }
        val enrollment = saved.getValue("enrollment").jsonObject
        startBound(enrollment)
        native.scan()
        return mutationStatus()
    }
    private suspend fun leaveLocked(folderId: String?): JsonObject {
        changed()
        checkSession();native.stop()
        val old=native.saved() ?: return buildJsonObject {put("joined",false)}
        val enrollment=old["enrollment"] as? JsonObject
        if(enrollment!=null) {
            // Local stop is durable even when the first NAS request cannot connect.
            native.save(JsonObject(old+mapOf("leaving" to JsonPrimitive(true),"paused" to JsonPrimitive(true))))
            val status=wire.call("sync.status",buildJsonObject {folderId?.let {put("folderId",it)}},false)
            checkSession()
            if (membershipLocked(status, enrollment) == false) {
                native.save(buildJsonObject {put("paused",true)})
                return buildJsonObject {put("joined",false);put("state","disabled")}
            }
            val request=old["pendingRevoke"] as? JsonObject ?: buildJsonObject {
                put("operationId",native.newOperationId());put("expectedRevision",status.getValue("revision"));put("enrollmentId",enrollment.getValue("enrollmentId"));folderId?.let{put("folderId",it)}
            }
            native.save(JsonObject(old+mapOf("pendingRevoke" to request,"paused" to JsonPrimitive(true))))
            try { wire.call("sync.revoke",request,true) }
            catch (error: SyncRevisionConflict) {
                // Keep stopped; the next explicit retry reads the new revision.
                native.save(JsonObject(old.filterKeys {it!="pendingRevoke"}+mapOf("leaving" to JsonPrimitive(true),"paused" to JsonPrimitive(true))))
                throw error
            }
            checkSession()
        }
        native.save(buildJsonObject {put("paused",true)})
        return buildJsonObject {put("joined",false);put("state","disabled")}
    }
    /** Called by native lifecycle, not by miniapp open/close. */
    suspend fun resume() = gate.withLock {
        checkSession()
        changed()
        val ids = native.folders()
        val sharedWork = sharing?.refreshShared(true) == true
        for (id in if(ids.isEmpty()) listOf(null) else ids) {
            if (sharing?.shared(id) == true) continue
            val old: JsonObject
            val enrollment: JsonObject
            try {
                native.select(id)
                old = native.saved() ?: continue
                if (!old.shouldResume()) continue
                enrollment = old["enrollment"] as? JsonObject ?: continue
                startBound(enrollment)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                // An unavailable ordinary directory must not end another group's window.
                if (!sharedWork) throw error
                checkSession()
                continue
            }
            val mobile = native.mobileId ?: continue
            if (old["identifiedMobile"]?.jsonPrimitive?.content == mobile) continue
            try {
                val status = wire.call("sync.status", buildJsonObject {
                    enrollment["folderId"]?.let { put("folderId", it) }
                }, false)
                observeServerLocked(status)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                checkSession()
            }
        }
    }
    private fun JsonObject.shouldResume() = this["enrollment"] is JsonObject &&
        this["paused"]?.jsonPrimitive?.booleanOrNull != true && this["pendingRevoke"] == null && this["leaving"] == null

    /** Scheduling depends on saved user intent, even before a local engine can answer status. */
    suspend fun hasEnabledFolders(): Boolean = gate.withLock {
        checkSession()
        val ids = native.folders()
        sharing?.hasSharedWork() == true || (if (ids.isEmpty()) listOf(null) else ids).any { id ->
            native.select(id)
            native.saved()?.shouldResume() == true
        }
    }
    override suspend fun localFolders(): JsonArray = gate.withLock {
        checkSession()
        val folders = native.folders()
        buildJsonArray {
            for (id in folders.ifEmpty { listOf(null) }) {
                native.select(id)
                val saved = native.saved() ?: continue
                val enrollment = saved["enrollment"] as? JsonObject ?: continue
                val folder = enrollment["folderId"] ?: continue
                val location = native.location()
                val status = try {
                    when {
                        !saved.shouldResume() -> buildJsonObject { put("state", "paused") }
                        !native.available -> buildJsonObject { put("state", "engineUnavailable") }
                        else -> native.status()
                    }
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: Exception) { buildJsonObject { put("state", "unknown") } }
                checkSession()
                val offline = confirmedProgress(status, null, enrollment)
                add(buildJsonObject {
                    put("folderId", folder)
                    for (key in listOf("state", "localPath", "localPathLabel", "privateLocation", "receiveItems", "sendItems")) offline[key]?.let { put(key, it) }
                    location.forEach { (k,v) -> if (k in setOf("localPath", "localPathLabel", "privateLocation")) put(k,v) }
                })
            }
            checkSession()
        }
    }
    private data class Summary(val samples: List<SyncSample>, val sharedWork: Boolean, val epoch: Any,
        val local: Boolean, val members: List<SyncParticipant>)

    private suspend fun summaryLocked(refresh: SharedRefresh?): Summary {
        checkSession()
        val sharedWork = refresh?.install() == true
        val samples = mutableListOf<SyncSample>()
        val ids = native.folders()
        for (id in if (ids.isEmpty()) listOf(null) else ids) {
            try {
                native.select(id)
                val saved = native.saved() ?: continue
                val enrollment = saved["enrollment"] as? JsonObject ?: continue
                samples += SyncSample(statusLocked(saved, includeLocation = false), enrollment)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                checkSession()
                // A missed local REST sample is not a pause and cannot confirm completion.
                samples += SyncSample(buildJsonObject { put("state", "waiting") }, JsonObject(emptyMap()))
            }
        }
        // Unavailable peers can contribute an anonymous waiting sample. Neither that
        // placeholder nor a paused local folder identifies the selected login as a participant.
        val local = samples.any { it.enrollment.isNotEmpty() && it.local["state"] != JsonPrimitive("paused") }
        val members = mutableListOf<SyncParticipant>()
        if (sharedWork) {
            val current = samples.filter { it.local["state"] != JsonPrimitive("paused") }
                .mapNotNull { it.enrollment["folderId"] }.toSet()
            val additional = refresh.additionalSamples(current)
            additional.mapNotNullTo(members) { sample ->
                sample.member?.let { member -> member.participant?.takeIf { it.grant.scope == member.scope } }
            }
            samples += additional
        }
        checkSession()
        return Summary(samples, sharedWork, progressEpoch, local, members)
    }

    // A slow NAS cannot hold the selected folder lock while a pause or leave waits.
    suspend fun summary(): JsonObject = windowSummary().status

    internal suspend fun windowSummary(): SyncWindowSummary = sampling.withLock {
        val (refresh, before) = gate.withLock {
            checkSession()
            sharing?.prepareRefresh(false) to progressEpoch
        }
        refresh?.read()
        currentCoroutineContext().ensureActive()
        val snapshot = gate.withLock {
            checkSession()
            if (before === progressEpoch) summaryLocked(refresh) else null
        } ?: return@withLock SyncWindowSummary(buildJsonObject { put("joined",true); put("state","waiting") })
        val (samples, sharedWork, epoch) = snapshot
        val priority = listOf("error","rootUnavailable","engineUnavailable","syncing","scanning","applying","waiting","upToDate","paused")
        val states = samples.map { (it.local["state"] as? JsonPrimitive)?.contentOrNull?.takeIf(priority::contains) ?: "waiting" }
        val state = priority.firstOrNull { it in states }
        val visible = when {
            sharedWork && state !in setOf("syncing", "scanning", "upToDate") -> "waiting"
            state == "upToDate" -> confirmSummary(samples.filter { it.local["state"] == JsonPrimitive("upToDate") }, epoch)
            else -> state ?: "disabled"
        }
        gate.withLock {
            checkSession()
            val stable = epoch === progressEpoch
            val status = buildJsonObject {
                put("joined", sharedWork || samples.isNotEmpty())
                if (!stable) {
                    put("state", "waiting")
                    return@buildJsonObject
                }
                if (!sharedWork && visible == state) {
                    val pending = totalPending(samples)
                    if (pending != null && (pending > 0 || visible == "upToDate")) put("pendingFiles", pending)
                }
                put("state", visible)
            }
            if (stable) SyncWindowSummary(status, snapshot.local, snapshot.members) else SyncWindowSummary(status)
        }
    }

    private fun totalPending(samples: List<SyncSample>): Long? {
        var total = 0L
        for (sample in samples) {
            val count = (sample.local["pendingFiles"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
            if (count < 0 || count > Long.MAX_VALUE - total) return null
            total += count
        }
        return total.takeIf { samples.isNotEmpty() }
    }

    // Request a fresh folder list only when the local summary would announce completion.
    private suspend fun confirmSummary(settled: List<SyncSample>, epoch: Any): String {
        if (settled.isEmpty()) return "waiting"
        checkSession()
        val folders = if (settled.none { it.member == null }) emptyMap() else try {
            wire.call("sync.list", buildJsonObject {}, false).syncFolders() ?: return "waiting"
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return "waiting"
        }
        checkSession()
        val states = settled.map { sample ->
            if (!gate.withLock { checkSession(); epoch === progressEpoch }) return "waiting"
            val observation = sample.member
            val progress = if (observation == null) {
                val server = (sample.enrollment["folderId"] as? JsonPrimitive)?.let { folders[it.content] }
                confirm(sample, server, epoch)
            } else {
                val member = try {
                    observation.read()?.takeIf { (it["devices"] as? JsonArray)?.size == 1 }
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    null
                }
                checkSession()
                val current = currentObservation(member, sample.enrollment, epoch, observation.scope)
                confirmedProgress(sample.local, current, sample.enrollment)
            }
            progress["state"]?.jsonPrimitive?.content
        }
        return when {
            "syncing" in states -> "syncing"
            "scanning" in states -> "scanning"
            states.all { it == "upToDate" } -> "upToDate"
            else -> "waiting"
        }
    }
    private suspend fun applyBound(enrollment: JsonObject) {
        native.start()
        checkSession()
        native.apply(enrollment, false)
        checkSession()
    }
    private suspend fun startBound(enrollment: JsonObject) {
        try { applyBound(enrollment) }
        catch (error: Exception) { stopAfterFailure(error) }
    }
    private suspend fun stopAfterFailure(error: Exception): Nothing {
        // A failed rollback must not replace the first failure (including cancellation).
        try { withContext(NonCancellable) { native.stop() } }
        catch (cleanup: Exception) { if (cleanup !== error) error.addSuppressed(cleanup) }
        throw error
    }
    suspend fun suspendEngine() = gate.withLock { changed(); native.shutdown() }
    override suspend fun files(path:String,page:Int):JsonObject=inFolder(null){checkSession();native.files(path,page)}
    override suspend fun importFile():JsonObject=inFolder(null){changed();native.importFile().also{checkSession()}}
    override suspend fun exportFile(path:String):JsonObject=inFolder(null){checkSession();native.exportFile(path).also{checkSession()}}
    override suspend fun removeFile(path:String):JsonObject=inFolder(null){changed();native.removeFile(path).also{checkSession()}}
}
