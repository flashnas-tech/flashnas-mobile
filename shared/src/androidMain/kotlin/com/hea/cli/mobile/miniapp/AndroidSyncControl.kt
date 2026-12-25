package com.hea.cli.mobile.miniapp

import com.hea.cli.common.logging.Logger
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Captured after checking the directory, its binding and its marker. A private root has no shared ID. */
internal class AndroidSyncRoot(val path: String, val sharedId: String?) {
    // Android presents synthetic mode bits on shared storage. Syncing them can turn an
    // unchanged download into a local edit, racing a subsequent delete from the NAS.
    fun project(config: JsonObject): JsonObject {
        val id = sharedId ?: return config
        val folders = config.getValue("folders").jsonArray
        val index = folders.indices.singleOrNull { folders[it].jsonObject["id"] == JsonPrimitive(id) }
            ?: error("sync_folder_mismatch")
        val target = folders[index].jsonObject
        check(target["path"] == JsonPrimitive(path)) { "sync_folder_mismatch" }
        if (target["ignorePerms"] == JsonPrimitive(true)) return config
        val updated = folders.toMutableList()
        updated[index] = JsonObject(target + ("ignorePerms" to JsonPrimitive(true)))
        return JsonObject(config + ("folders" to JsonArray(updated)))
    }

    fun verify(folder: JsonObject) {
        check(sharedId != null && folder["id"] == JsonPrimitive(sharedId) && folder["path"] == JsonPrimitive(path) &&
            folder["ignorePerms"] == JsonPrimitive(true)) { "sync_folder_mismatch" }
    }
}

/** One local control transaction at a time, under the coordinator's existing engine lock. */
internal class AndroidSyncControl(
    private val log: Logger,
    private val request: suspend (String, String, JsonObject?) -> JsonObject,
    private val checkSession: suspend () -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private enum class Stage(val event: String) {
        READ("sync.config_read"), PROJECT("sync.config_project"), WRITE("sync.config_write"),
        VERIFY("sync.config_verify"), PAUSE_READ("sync.config_pause_read"), PAUSE_WRITE("sync.config_pause_write")
    }

    // Only fixed event names, bounded categories and monotonic durations may leave the adapter.
    private suspend fun <T> timed(stage: Stage, action: suspend () -> T): T {
        val start = nanoTime()
        fun fields(code: String) = mapOf(
            "code" to code, "elapsedMs" to TimeUnit.NANOSECONDS.toMillis(nanoTime() - start).coerceAtLeast(0).toString()
        )
        val result = try {
            action()
        } catch (error: Exception) {
            val code = when (error) {
                is CancellationException -> "cancelled"
                is InterruptedIOException -> "interrupted_io"
                is IOException -> "io"
                else -> "rejected"
            }
            log.warn(stage.event, fields(code))
            throw error
        }
        log.info(stage.event, fields("ok"))
        return result
    }

    suspend fun update(root: AndroidSyncRoot? = null, project: suspend (JsonObject) -> JsonObject) {
        checkSession()
        val current = timed(Stage.READ) { request("GET", "config", null) }
        val next = timed(Stage.PROJECT) {
            val config = project(current)
            root?.project(config) ?: config
        }
        checkSession()
        val changed = next != current
        if (changed) timed(Stage.WRITE) { request("PUT", "config", next) }
        timed(Stage.VERIFY) {
            check(request("GET", "config/restart-required", null)["requiresRestart"] == JsonPrimitive(false)) {
                "sync_restart_required"
            }
            // On an unchanged projection the initial GET already proved the exact policy.
            if (changed && root?.sharedId != null) {
                root.verify(request("GET", "config/folders/${root.sharedId}", null))
            }
        }
        checkSession()
        if (root?.sharedId != null) log.info("sync.config_shared_verified")
    }

    // Revocation and rollback must still run after the account session has closed.
    suspend fun pause(folderId: String, identity: String) {
        val current = timed(Stage.PAUSE_READ) { request("GET", "config", null) }
        val next = SyncEngineConfiguration.pause(current, folderId, identity)
        // A prior PUT may have timed out before its result was visible to the reader.
        timed(Stage.PAUSE_WRITE) { request("PUT", "config", next) }
    }
}

/**
 * Syncthing resolves every dynamic address before dialing even a known LAN address.
 * Defer only that lookup for the first attempt. Keep the signed-in enrollment intact.
 */
internal class AndroidSyncDirect private constructor(
    private val server: JsonPrimitive,
    private val addresses: JsonArray,
    private val nanoTime: () -> Long,
) {
    private var disconnectedAt: Long? = null
    private var discoveryRestored = false

    fun project(enrollment: JsonObject): JsonObject {
        check(enrollment["serverDeviceId"] == server && enrollment["addresses"] == addresses) { "sync_identity_mismatch" }
        if (discoveryRestored) return enrollment
        return JsonObject(enrollment + ("addresses" to JsonArray(addresses.filterNot { it == dynamic })))
    }

    // Driven by genuine system/connections samples, never a timer that can outlive the session.
    suspend fun observe(connected: Boolean, restore: suspend () -> Unit) {
        if (discoveryRestored) return
        if (connected) {
            disconnectedAt = null
            return
        }
        val now = nanoTime()
        val since = disconnectedAt ?: now.also { disconnectedAt = it }
        if (now - since < TimeUnit.SECONDS.toNanos(8)) return
        restore()
        discoveryRestored = true
    }

    companion object {
        private val dynamic = JsonPrimitive("dynamic")
        private val tcp = Regex("""tcp://([0-9]{1,3}(?:\.[0-9]{1,3}){3}):([1-9][0-9]{0,4})""")

        private fun isPrivateTcp(address: JsonElement): Boolean {
            if (address !is JsonPrimitive || !address.isString) return false
            val match = tcp.matchEntire(address.content) ?: return false
            if (match.groupValues[2].toInt() > 65535) return false
            val ip = match.groupValues[1].split('.').map {
                if (it.length > 1 && it.startsWith('0')) return false
                val octet = it.toInt()
                if (octet > 255) return false
                octet
            }
            return ip[0] == 10 || ip[0] == 172 && ip[1] in 16..31 || ip[0] == 192 && ip[1] == 168
        }

        fun from(enrollment: JsonObject, previous: AndroidSyncDirect? = null,
                 nanoTime: () -> Long = System::nanoTime): AndroidSyncDirect? {
            val server = enrollment["serverDeviceId"] as? JsonPrimitive ?: return null
            val addresses = enrollment["addresses"] as? JsonArray ?: return null
            if (!server.isString || dynamic !in addresses || addresses.none(::isPrivateTcp)) return null
            return previous?.takeIf { it.server == server && it.addresses == addresses }
                ?: AndroidSyncDirect(server, addresses, nanoTime)
        }
    }
}
