@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.client.AppleSyncDirectoryGrants.Lease
import com.hea.cli.mobile.client.AppleSyncDirectoryGrants.Member
import com.hea.cli.mobile.miniapp.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*

/** The coordinator serializes selection, registry commits and engine handoffs. The system
 * picker issues one short-lived choice. Paths alone never establish membership. */
internal class AppleSharedSync(
    private val account: AccountScope,
    private val local: AppleSyncNative,
    private val durable: String,
    private val interaction: AppleSyncInteraction,
    private val validate: () -> Unit,
    private val accounts: suspend () -> List<StoredAccount>,
    private val native: (AccountScope) -> AppleSyncNative,
    private val connect: suspend (StoredAccount) -> AppleSyncMember,
) : SyncNative by local, SharedSyncNative, PhoneRecoveryNative {
    private val owner = account.appleKey()
    private val registry = local.grants
    private var selected: String? = null
    private data class Choice(val ticket: String, val url: NSURL, val member: Member,
        val enrollment: JsonObject, val keys: Set<String>, val target: String)
    private var choice: Choice? = null
    private var generation = 0
    fun resetPicker() { generation++; choice = null; local.resetPicker() }
    private val channels = mutableMapOf<String, Pair<String, AppleSyncMember>>()
    private var running: String? = null
    private var cursor = 0
    private val retained = mutableMapOf<String, Lease>()
    private val applied = mutableSetOf<String>()
    private val id get() = selected ?: error("invalid_sync_folder")

    override suspend fun select(folderId: String?) {
        local.select(folderId)
        selected = folderId
    }

    private fun StoredAccount.grant(): String {
        check(session.permits(nowMillis())) { "authentication_required" }
        return sha256(requireNotNull(session.credential).value.encodeToByteArray())
    }
    private suspend fun directory() = accounts().associateBy { it.scope.appleKey() }
    private suspend fun grant() = directory().getValue(owner).grant()
    private suspend fun channel(saved: StoredAccount): AppleSyncMember {
        val key = saved.scope.appleKey()
        val token = saved.grant()
        channels[key]?.let { (previous, member) ->
            if (token == previous) return member
            channels.remove(key)
            member.close()
        }
        return connect(saved).also { channels[key] = token to it }
    }
    private fun engineRoot(group: String) = registry.engineRoot(group)
    private suspend fun certificate(group: String): String {
        val root = engineRoot(group)
        val file = "$root/config/cert.pem"
        check(AppleIO.regular(file) && AppleIO.regular("$root/config/key.pem") &&
            AppleIO.size(file) in 1..65536L) { "sync_identity_changed" }
        return sha256File(file)
    }
    private fun marker(root: String, folder: String): String {
        val journal = "$root/folders/$folder/root-binding.plist"
        check(AppleIO.regular(journal)) { "sync_root_missing" }
        val row = AppleIO.readPlist(journal) ?: error("sync_root_missing")
        check(row.bool("initialized")) { "sync_root_changed" }
        return row.text("marker")
    }

    private suspend fun proof(saved: StoredAccount, source: AppleSyncNative, folder: String,
                              path: String, identity: String): Member {
        val key = saved.scope.appleKey()
        val bound = source.grants.member(folder)
        val group = bound?.group ?: key
        val result = Member(key, folder, group, identity, path,
            bound?.marker ?: marker(source.root, folder), certificate(group), saved.grant())
        check(bound == null || bound == result) { "sync_foreign_root" }
        check(source.grants.boundPath(folder) == path) { "sync_root_changed" }
        val lease = source.grants.restore(folder)
        try {
            check(lease.path == path && source.grants.inspect(lease).first == identity) { "sync_root_changed" }
            AppleSyncRoot.verifyMarker(path, result.marker)
        } finally { lease.close() }
        return result
    }

    override suspend fun directories(path: String, page: Int, requestPermission: Boolean): JsonObject {
        if (selected != null) return local.directories(path, page, requestPermission)
        require(page == 1 && path.isEmpty() && requestPermission) { "invalid_request" }
        resetPicker()
        val epoch = generation
        validate()
        val url = interaction.directory() ?: return buildJsonObject { put("cancelled", true) }
        validate()
        check(epoch == generation) { "session_closed" }
        val lease = registry.selected(url)
        try {
            val (identity, keys) = registry.inspect(lease)
            fun reply(extra: JsonObjectBuilder.() -> Unit) = buildJsonObject {
                put("native", true); put("path", lease.path); put("pathLabel", url.lastPathComponent.orEmpty())
                put("canSelect", true); extra()
            }
            val saved = directory()
            val target = saved.getValue(owner).grant()
            for (folder in local.folders() + registry.members().filter { it.owner == owner }.map { it.folder }) {
                if (!registry.owns(folder, keys)) continue
                val bound = registry.member(folder)
                val mark = bound?.marker ?: marker(local.root, folder)
                AppleSyncRoot.verifyMarker(lease.path, mark)
                check(registry.boundPath(folder) == lease.path) { "sync_root_changed" }
                val existing = native(account).also { it.select(folder) }.saved()
                val review = existing?.phoneRecord(folder) != null
                check(review || bound != null) { "sync_foreign_root" }
                return reply { put("registeredFolderId", folder); put("reviewPhone", review) }
            }
            if (keys.isEmpty()) {
                val previous = AppleSyncRoot.previousMarker(lease.path)
                check(epoch == generation) { "session_closed" }
                if (previous != null) local.rememberMarker(url, identity, previous)
                return reply { previous?.let { put("previousMarker", it) } }
            }
            val bindings = registry.members().filter { it.identity == identity }
            check(bindings.none { saved[it.owner]?.scope?.server == account.server }) { "sync_location_overlap" }
            for ((_, entry) in saved) {
                if (entry.scope.server == account.server || !entry.session.permits(nowMillis())) continue
                val source = native(entry.scope)
                for (folder in source.folders()) {
                    if (!source.grants.owns(folder, keys)) continue
                    source.select(folder)
                    val state = source.saved() ?: continue
                    if (state.phoneRecord(folder) != PhoneRecord.MEMBER) continue
                    val original = state.getValue("enrollment").jsonObject
                    val member = proof(entry, source, folder, lease.path, identity)
                    channel(entry).confirm(original)
                    validate()
                    val ticket = newOperationId().replace("-", "").lowercase()
                    check(epoch == generation) { "session_closed" }
                    choice = Choice(ticket, url, member, original, keys, target)
                    return reply { put("sharedTicket", ticket) }
                }
            }
            error("sync_foreign_root")
        } finally { lease.close() }
    }


    private suspend fun confirm(item: Choice, lease: Lease) {
        validate()
        val m = item.member
        val saved = directory()
        val entry = saved.getValue(m.owner)
        val source = native(entry.scope)
        source.select(m.folder)
        val state = source.saved() ?: error("sync_foreign_root")
        check(state.phoneRecord(m.folder) == PhoneRecord.MEMBER && state["enrollment"] == item.enrollment &&
            proof(entry, source, m.folder, m.path, m.identity) == m && saved.getValue(owner).grant() == item.target &&
            registry.inspect(lease) == (m.identity to item.keys)) { "sync_foreign_root" }
        channel(entry).confirm(item.enrollment)
        validate()
        check(grant() == item.target && directory().getValue(m.owner).grant() == m.grant && choice === item) { "session_closed" }
    }

    override suspend fun configureShared(ticket: String, request: JsonObject, wire: AccessWire): JsonObject {
        val item = choice?.takeIf { it.ticket == ticket } ?: error("sync_foreign_root")
        val m = item.member
        val lease = registry.selected(item.url)
        try {
            confirm(item, lease)
            val target = native(account)
            target.select(m.folder)
            check(target.saved() == null && registry.boundPath(m.folder) == null &&
                !AppleIO.fm.fileExistsAtPath("${local.root}/folders/${m.folder}/root-binding.plist")) { "sync_location_already_bound" }
            val journal = "${local.root}/mobile-${m.folder}.plist"
            val location = request["location"] as? JsonObject
            val identity = sha256(AppleIO.json(listOf(m.identity, m.owner, m.certificate, m.marker, m.grant,
                item.target, item.enrollment.getValue("enrollmentId").toString(),
                location?.get("spaceId").toString(), location?.get("path").toString())).bytesArray())
            val prior = AppleIO.readPlist(journal)?.takeIf { it.text("identity") == identity }?.let {
                Json.parseToJsonElement(it.text("request")).jsonObject
            }
            val review = wire.call("sync.reviewRoot", JsonObject(request.filterKeys { it == "operationId" || it == "location" }), false)
            val params = when (review["kind"]?.jsonPrimitive?.content) {
                "registered" -> {
                    check(prior != null && review["folderId"] == JsonPrimitive(m.folder)) { "sync_location_overlap" }
                    prior
                }
                "fresh", "existingFiles" -> {
                    check("reuseProof" !in request) { "sync_foreign_root" }
                    prior?.takeIf { "reuseProof" !in it } ?: request
                }
                "reusable" -> {
                    check("reuseProof" in request && request["reuseProof"] == review["proof"]) { "sync_foreign_root" }
                    request
                }
                else -> error("sync_location_overlap")
            }
            confirm(item, lease)
            AppleIO.mkdir(local.root)
            check(NSURL.fileURLWithPath(local.root).setResourceValue(true, NSURLIsExcludedFromBackupKey, null))
            AppleIO.writePlist(journal, mapOf("identity" to identity, "request" to params.toString()))
            val result = try {
                wire.call("sync.configure", buildJsonObject { put("mobileFolderId", m.folder); put("configure", params) }, true)
            } catch (conflict: SyncRevisionConflict) { AppleIO.remove(journal); throw conflict }
            check(result["folderId"] == JsonPrimitive(m.folder) && result["available"] == JsonPrimitive(true) &&
                result["location"] is JsonObject && result["state"]?.jsonPrimitive?.content !in
                setOf("error", "rootUnavailable", "engineUnavailable")) { "sync_space_unavailable" }
            confirm(item, lease)
            registry.share(lease, m, item.target, item.keys)
            return result
        } finally { lease.close(); choice = null }
    }

    private fun binding() = selected?.let(registry::member)
    override suspend fun shared(id: String?) = id?.let(registry::member) != null
    override suspend fun location(): JsonObject {
        val result = local.location()
        return if (binding() == null) result else JsonObject(result + ("sharedBinding" to JsonPrimitive(true)))
    }

    override suspend fun saved(): JsonObject? {
        val row = local.saved() ?: return null
        val registered = binding() ?: return row
        return if (registered.grant == grant()) row else null
    }
    override suspend fun phoneState() = local.saved()
    override suspend fun phoneProof(id: String, path: String): PhoneProof {
        check(selected == id && registry.boundPath(id) == path) { "sync_foreign_root" }
        val lease = registry.restore(id)
        try {
            val bound = registry.member(id)
            val marker = bound?.marker ?: marker(local.root, id)
            val (identity, _) = registry.inspect(lease)
            check(lease.path == path) { "sync_root_changed" }
            AppleSyncRoot.verifyMarker(path, marker)
            val cert = certificate(bound?.group ?: owner)
            check(bound == null || bound.certificate == cert && bound.identity == identity)
            val current = grant()
            return PhoneProof(buildJsonObject { put("identity", identity); put("marker", marker) },
                cert, current, bound == null || bound.grant == current)
        } finally { lease.close() }
    }

    override suspend fun save(value: JsonObject) {
        val bound = binding()
        if (bound != null) {
            val current = grant()
            if (current != bound.grant) {
                // Only the reviewed recovery flow can renew an old member.
                check(value == local.saved() && value["enrollment"] is JsonObject ||
                    value["phoneSession"] == JsonPrimitive(current)) { "sync_confirmation_required" }
                registry.renew(bound, current)
            }
        }
        local.save(value)
    }

    private suspend fun guardFiles() {
        if (binding() == null) return
        val state = saved() ?: error("sync_confirmation_required")
        check(state.phoneRecord(id) == PhoneRecord.MEMBER) { "sync_confirmation_required" }
        channel(directory().getValue(owner)).confirm(state.getValue("enrollment").jsonObject)
        validate()
    }
    override suspend fun files(path: String, page: Int): JsonObject { guardFiles(); return local.files(path, page) }
    override suspend fun importFile(): JsonObject { guardFiles(); return local.importFile() }
    override suspend fun exportFile(path: String): JsonObject { guardFiles(); return local.exportFile(path) }
    override suspend fun removeFile(path: String): JsonObject { guardFiles(); return local.removeFile(path) }

    private suspend fun closeEngine() {
        local.closeEngine()
        retained.values.forEach { it.close() }
        retained.clear()
        applied.clear()
        running = null
    }

    private suspend fun activate(group: String) {
        if (running != null && running != group) closeEngine()
        validate()
        running = group
    }
    override suspend fun start(): String {
        val bound = binding()
        if (bound == null) {
            activate(owner)
            return local.start()
        }
        // Starting a paused, trust-free engine only obtains its identity for
        // explicit phone recovery. Applying peers still requires current grants.
        check(certificate(bound.group) == bound.certificate) { "sync_identity_changed" }
        activate(bound.group)
        local.checkedRoot()
        return local.openEngine(engineRoot(bound.group))
    }

    private suspend fun eligible(member: Member, saved: StoredAccount): JsonObject? {
        if (!saved.session.permits(nowMillis()) || member.grant != saved.grant()) return null
        val source = native(saved.scope)
        source.select(member.folder)
        val row = source.saved() ?: return null
        if (row.phoneRecord(member.folder) != PhoneRecord.MEMBER || row["paused"] == JsonPrimitive(true)) return null
        return row.getValue("enrollment").jsonObject
    }

    private suspend fun <T> availableOrNull(action: suspend () -> T): T? = try {
        action()
    } catch (cancel: CancellationException) { throw cancel }
    catch (_: Exception) { validate(); null }

    /** Rebuild the peer list from current, independently confirmed registrations. */
    private suspend fun project(folder: String, group: String, excluding: String? = null): Boolean {
        val rows = registry.members().filter { it.folder == folder && it.group == group }
        val first = rows.firstOrNull() ?: return false
        val saved = directory()
        val members = mutableListOf<SyncEngineConfiguration.Member>()
        var current: JsonObject? = null
        try {
            check(rows.all { it.path == first.path && it.identity == first.identity &&
                it.marker == first.marker && it.certificate == first.certificate })
            check(certificate(group) == first.certificate) { "sync_identity_changed" }
            for (row in rows) {
                if (row.owner == excluding) continue
                val entry = saved[row.owner] ?: continue
                val peer = availableOrNull {
                    val enrollment = eligible(row, entry) ?: return@availableOrNull null
                    val connection = channel(entry)
                    val valid = withTimeoutOrNull(6000) { connection.confirm(enrollment, allowPaused = false) } ?: false
                    if (!valid) return@availableOrNull null
                    val latest = directory().getValue(row.owner)
                    check(enrollment == eligible(row, latest) && registry.members().contains(row))
                    val grants = native(latest.scope).grants
                    val lease = grants.restore(folder)
                    try {
                        check(lease.path == row.path && grants.inspect(lease).first == row.identity)
                        AppleSyncRoot.verifyMarker(row.path, row.marker)
                        val address = connection.address()
                        if (retained[folder] == null) retained[folder] = lease
                        SyncEngineConfiguration.Member(enrollment, address)
                    } finally { if (retained[folder] !== lease) lease.close() }
                } ?: continue
                if (row.owner == owner) current = peer.enrollment
                members.add(peer)
            }
            validate()
            if (members.isNotEmpty()) {
                check(group == running)
                AppleSyncRoot.verifyMarker(first.path, first.marker)
                local.openEngine(engineRoot(group))
                local.project(folder, first.path, members, current)
                applied.add(folder)
            } else if (applied.remove(folder)) local.project(folder, first.path, emptyList(), null)
            return current != null
        } catch (error: Throwable) {
            withContext(NonCancellable) { closeEngine() }
            throw error
        }
    }

    override suspend fun apply(enrollment: JsonObject, paused: Boolean) {
        val bound = binding() ?: return local.apply(enrollment, paused)
        check(enrollment["folderId"] == JsonPrimitive(id) && saved()?.get("enrollment") == enrollment)
        activate(bound.group)
        check(project(id, bound.group, if (paused) owner else null) || paused) { "sync_space_unavailable" }
    }
    override suspend fun stop() {
        val bound = binding()
        if (bound != null) {
            if (running == bound.group && id in applied) project(id, bound.group, owner)
        } else if (running == owner) local.stop()
    }
    override suspend fun status(): JsonObject {
        val group = binding()?.group ?: owner
        if (group != running) return buildJsonObject { put("state", "waiting"); put("connectionPath", "disconnected") }
        return local.status()
    }
    override suspend fun invalidateMember(scope: AccountScope) {
        closeEngine()
        channels.remove(scope.appleKey())?.second?.close()
        resetPicker()
    }
    override suspend fun hasSharedWork(): Boolean {
        val saved = directory()
        return registry.members().any { row -> saved[row.owner]?.let { eligible(row, it) } != null }
    }
    override suspend fun prepareRefresh(force: Boolean) = object : SharedRefresh {
        override suspend fun read() = Unit
        override suspend fun install() = refreshWindow()
    }

    /** The iOS embedded engine owns process-global paths. Never open two identities.
     * Existing ordinary registrations keep their own execution window and certificate. */
    private suspend fun refreshWindow(): Boolean {
        val rows = registry.members()
        if (rows.isEmpty()) {
            if (applied.isNotEmpty()) closeEngine()
            return false
        }
        val previous = selected
        try {
            val active = directory()
            val groups = rows.filter { row -> active[row.owner]?.let { eligible(row, it) } != null }
                .map { it.group }.distinct().toMutableList()
            val ordinary = local.folders().filter { folder ->
                if (registry.member(folder) != null) false else {
                    local.select(folder)
                    val state = local.saved()
                    state?.get("enrollment") != null && state["paused"] != JsonPrimitive(true) &&
                        state["pendingRevoke"] == null && state["leaving"] == null
                }
            }
            if (ordinary.isNotEmpty() && owner !in groups) groups.add(owner)
            if (groups.isEmpty()) { closeEngine(); return false }
            val group = groups[cursor % groups.size]
            cursor = (cursor + 1) % groups.size
            val switching = running != group
            activate(group)
            val folders = rows.filter { it.group == group }.map { it.folder }.distinct()
            for (folder in folders) project(folder, group)
            if (switching && group == owner) for (folder in ordinary) {
                local.select(folder)
                val enrollment = local.saved()?.get("enrollment") as? JsonObject ?: continue
                local.start()
                local.apply(enrollment, false)
            }
            return true
        } finally { select(previous) }
    }

    override suspend fun shutdown() = withContext(NonCancellable) {
        resetPicker()
        closeEngine()
        local.shutdown()
        channels.values.forEach { it.second.close() }
        channels.clear()
    }
}
