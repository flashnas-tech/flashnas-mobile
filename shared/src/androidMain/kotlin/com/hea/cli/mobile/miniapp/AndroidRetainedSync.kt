package com.hea.cli.mobile.miniapp

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.storage.erasePrivateTree
import com.hea.cli.mobile.storage.storageKey
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import kotlinx.serialization.json.*

internal fun syncLocationKey(root: String, folder: String) = storageKey(root + "\u0000" + folder)

internal fun retainedSyncRoot(base: File, certificate: String): File {
    check(certificate.matches(Regex("[a-f0-9]{64}")))
    return File(base.canonicalFile, "sync-retained/$certificate").also { check(it.canonicalFile == it) }
}

internal fun guestMobileId(id: String, anchor: AccountScope): String =
    storageKey(listOf("FlashNAS.sync.guest.v1", id, anchor.server.deviceId, anchor.userId).joinToString("\u0000"))

/**
 * One Syncthing identity and index serve all folders of the original account. When that
 * account leaves, transfer only the engine and the binding proofs needed by survivors.
 * Neither the review nor the transfer opens any path on the user's external volume.
 */
internal class AndroidRetainedSync(
    private val base: File,
    private val source: File,
    private val scope: AccountScope,
    private val mobileId: (AccountScope) -> String?,
) {
    private val proofs = mutableMapOf<String, ByteArray>()
    private var destination: File? = null

    private fun File.regular(): File = also {
        check(it.canonicalFile == it && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) &&
            it.length() in 1L..65536L) { "sync_identity_changed" }
    }

    private fun File.directory(): Boolean {
        check(canonicalFile == this)
        if (Files.notExists(toPath(), NOFOLLOW_LINKS)) return false
        check(Files.isDirectory(toPath(), NOFOLLOW_LINKS))
        return true
    }

    private fun File.requireIdentity(certificate: String) {
        val cert = File(this, "config/cert.pem").regular()
        File(this, "config/key.pem").regular()
        check(MessageDigest.getInstance("SHA-256").digest(cert.readBytes()).toHexString() == certificate) {
            "sync_identity_changed"
        }
    }

    fun retain(row: JsonObject, survivors: JsonObject): Pair<String, JsonObject> {
        val id = row.getValue("folderId").jsonPrimitive.content
        check(id.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        val certificate = row.getValue("certificate").jsonPrimitive.content
        val target = retainedSyncRoot(base, certificate)
        check(destination == null || destination == target)
        destination = target
        source.requireIdentity(certificate)
        // A process may have stopped between the single index rename and registry publication.
        val moved = File(target, "database").directory()
        check(File(source, "database").directory() xor moved)
        if (moved) {
            target.requireIdentity(certificate)
            check(File(target, "config/key.pem").regular().readBytes()
                .contentEquals(File(source, "config/key.pem").regular().readBytes()))
        }
        val normal = File(source, "folders/$id/root-binding.json")
        val binding = if (Files.notExists(normal.toPath(), NOFOLLOW_LINKS)) File(source, "root-binding.json") else normal
        val proof = Json.parseToJsonElement(binding.regular().readText()).jsonObject
        check(proof["initialized"] == JsonPrimitive(true) && proof.getValue("marker") == row.getValue("marker"))
        check(proof.getValue("identity") == row.getValue("identity"))
        proofs[id] = JsonObject(proof.filterKeys { it in setOf("identity", "marker", "initialized") }).toString().encodeToByteArray()
        val key = syncLocationKey(target.path, id)
        val members = survivors.mapValues { (_, value) ->
            val member = value.jsonObject
            val account = AccountScope(ServerIdentity(member.getValue("device").jsonPrimitive.content),
                member.getValue("user").jsonPrimitive.content)
            // Preserve the already registered guest identity without retaining the former login.
            val guest = mobileId(account)?.let { guestMobileId(it, scope) }
            if (guest == null) member else JsonObject(member + ("mobileId" to JsonPrimitive(guest)))
        }
        return key to JsonObject(row + mapOf("anchor" to JsonPrimitive(key), "retained" to JsonPrimitive(true),
            "members" to JsonObject(members)))
    }

    private fun putOnce(file: File, bytes: ByteArray) {
        check(file.canonicalFile == file)
        if (!Files.notExists(file.toPath(), NOFOLLOW_LINKS)) {
            check(file.regular().readBytes().contentEquals(bytes))
            return
        }
        val parent = checkNotNull(file.parentFile)
        check(parent.mkdirs() || parent.directory())
        val tmp = File.createTempFile(".transfer-", ".tmp", parent)
        try {
            tmp.outputStream().use { it.write(bytes); it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE)
        } finally { tmp.delete() }
    }

    private fun locked(root: File, action: () -> Unit) {
        check(root.directory())
        val lock = File(root, "engine.lock")
        check(lock.canonicalFile == lock)
        RandomAccessFile(lock, "rw").use { handle ->
            checkNotNull(handle.channel.tryLock()) { "sync_engine_in_use" }.use { action() }
        }
    }

    private fun transfer(target: File, canRollBack: () -> Boolean, commit: () -> Unit) = locked(source) {
        val created = target.mkdirs()
        check(created || target.directory())
        locked(target) {
            val from = File(source, "database")
            val to = File(target, "database")
            check(from.directory() xor to.directory())
            var publishing = false
            try {
                source.requireIdentity(target.name)
                for (part in listOf("cert.pem", "key.pem")) {
                    putOnce(File(target, "config/$part"), File(source, "config/$part").regular().readBytes())
                }
                for ((id, proof) in proofs) putOnce(File(target, "folders/$id/root-binding.json"), proof)
                target.requireIdentity(target.name)
                if (from.directory()) Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
                publishing = true
                commit()
            } catch (error: Exception) {
                // If a read-back failed after publication, do not pull a live index away.
                if (!publishing || canRollBack()) {
                    if (publishing && !from.directory() && to.directory())
                        Files.move(to.toPath(), from.toPath(), ATOMIC_MOVE)
                    if (created && from.directory() && !to.directory()) erasePrivateTree(target)
                }
                throw error
            }
        }
    }

    fun publish(
        previous: JsonObject, next: JsonObject,
        canRollBack: () -> Boolean = { true }, write: (JsonObject) -> Unit,
    ) {
        fun retained(rows: JsonObject) = rows.values.mapNotNull {
            val row = it.jsonObject
            if (row["retained"] == JsonPrimitive(true)) row.getValue("certificate").jsonPrimitive.content else null
        }.toSet()
        val retired = (retained(previous) - retained(next)).sorted().map { retainedSyncRoot(base, it) }
        // Check and lock every retiring engine before dropping the last reference.
        fun publishLocked(index: Int) {
            if (index == retired.size) {
                val target = destination
                if (target == null) write(next) else transfer(target, canRollBack) { write(next) }
                return
            }
            val directory = retired[index]
            locked(directory) {
                directory.requireIdentity(directory.name)
                publishLocked(index + 1)
                erasePrivateTree(directory)
            }
        }
        publishLocked(0)
    }
}
