package com.hea.cli.mobile.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.protocol.common.*
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keystore keys are per account; ciphertext lives in the same no-backup account folder. */
class AndroidCredentials(private val context: Context, private val storage: AndroidPlatformStorage) {
    private val lock = Any()
    private val prefix = context.packageName + ".hea.credentials."
    private fun alias(scope: AccountScope) = prefix + storageKey(scope.server.deviceId + "\u0000" + scope.userId)
    private fun key(keyAlias: String): SecretKey = synchronized(lock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    private fun blob(scope: AccountScope, reference: CredentialRef): File {
        require(reference.value.startsWith("grant-"))
        require(java.util.UUID.fromString(reference.value.removePrefix("grant-")).toString() == reference.value.removePrefix("grant-"))
        return File(storage.accountRoot(scope), "metadata/credentials/${reference.value}.json")
    }
    private fun aad(scope: AccountScope, reference: CredentialRef) =
        com.hea.cli.mobile.client.fields("deviceId" to scope.server.deviceId, "userId" to scope.userId, "ref" to reference.value)
            .toString().toByteArray(Charsets.UTF_8)

    /** Fresh ciphertext per grant: a failed index commit must never overwrite the old token. */
    suspend fun save(scope: AccountScope, secret: String): Outcome<CredentialRef> = credentialOutcome {
        val ref = CredentialRef("grant-" + java.util.UUID.randomUUID())
        putSecret(scope, ref, secret)
        ref
    }
    internal suspend fun putSecret(scope: AccountScope, reference: CredentialRef, secret: String) =
        putBlob(blob(scope, reference), alias(scope), aad(scope, reference), secret)
    private suspend fun putBlob(file: File, keyAlias: String, associated: ByteArray, secret: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        require(secret.isNotBlank() && secret.toByteArray(Charsets.UTF_8).size <= MAX_TOKEN_BYTES)
        synchronized(lock) {
            require(!file.exists())
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(keyAlias)); cipher.updateAAD(associated)
            val encrypted = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
            file.parentFile!!.mkdirs()
            atomicWrite(file, JSONObject().put("version", 1).put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .put("value", Base64.encodeToString(encrypted, Base64.NO_WRAP)).toString())
        }
    }
    suspend fun read(scope: AccountScope, reference: CredentialRef): Outcome<String?> = credentialOutcome { readSecret(scope, reference) }
    internal suspend fun readSecret(scope: AccountScope, reference: CredentialRef): String? =
        readBlob(blob(scope, reference), alias(scope), aad(scope, reference))
    private suspend fun readBlob(file: File, keyAlias: String, associated: ByteArray): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        synchronized(lock) {
            val raw = openAtomicReadOrNull(file)?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_CREDENTIAL_BYTES) throw CorruptCredentialException()
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            } ?: return@synchronized null
            try {
                val json = JSONObject(raw)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val existing = store.getKey(keyAlias, null) as? SecretKey ?: return@synchronized null
                cipher.init(Cipher.DECRYPT_MODE, existing, GCMParameterSpec(128, Base64.decode(json.getString("iv"), Base64.NO_WRAP)))
                if (json.getInt("version") != 1) throw CorruptCredentialException()
                cipher.updateAAD(associated)
                cipher.doFinal(Base64.decode(json.getString("value"), Base64.NO_WRAP)).toString(Charsets.UTF_8)
            } catch (_: javax.crypto.AEADBadTagException) { throw CorruptCredentialException() }
            catch (_: org.json.JSONException) { throw CorruptCredentialException() }
            catch (_: IllegalArgumentException) { throw CorruptCredentialException() }
            catch (_: android.security.keystore.KeyPermanentlyInvalidatedException) { throw CorruptCredentialException() }
            // Other Keystore/system failures are temporary, not evidence that the token is bad.
        }
    }
    internal suspend fun removeSecret(scope: AccountScope, reference: CredentialRef) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        synchronized(lock) {
            val file = blob(scope, reference)
            AtomicFile(file).delete()
            if (file.exists()) throw java.io.IOException("credential_delete_failed")
            // Shared account key also decrypts other live references; never delete it here.
        }
    }
    private fun serverAlias(server: ServerIdentity) = prefix + "p2p." + storageKey(server.deviceId)
    private fun serverBlob(server: ServerIdentity, reference: CredentialRef): File {
        require(reference.value.startsWith("grant-"))
        require(java.util.UUID.fromString(reference.value.removePrefix("grant-")).toString() == reference.value.removePrefix("grant-"))
        return File(context.noBackupFilesDir, "mobile-client/app/p2p/${storageKey(server.deviceId)}/${reference.value}.json")
    }
    private fun serverAad(server: ServerIdentity, reference: CredentialRef) =
        com.hea.cli.mobile.client.fields("purpose" to "server-p2p-v1", "deviceId" to server.deviceId, "ref" to reference.value).toString().toByteArray(Charsets.UTF_8)
    internal suspend fun putServerSecret(server: ServerIdentity, reference: CredentialRef, secret: String) =
        putBlob(serverBlob(server, reference), serverAlias(server), serverAad(server, reference), secret)
    internal suspend fun readServerSecret(server: ServerIdentity, reference: CredentialRef): String? =
        readBlob(serverBlob(server, reference), serverAlias(server), serverAad(server, reference))
    internal suspend fun removeServerSecret(server: ServerIdentity, reference: CredentialRef) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        synchronized(lock) {
            val file = serverBlob(server, reference)
            AtomicFile(file).delete()
            if (file.exists()) throw java.io.IOException("credential_delete_failed")
        }
    }
    internal suspend fun removeServer(server: ServerIdentity) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        synchronized(lock) {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(serverAlias(server)) }
            erasePrivateTree(File(context.noBackupFilesDir, "mobile-client/app/p2p/${storageKey(server.deviceId)}"))
        }
    }
    suspend fun remove(scope: AccountScope): Outcome<Unit> = credentialOutcome {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { synchronized(lock) {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias(scope)) }
            val directory = File(storage.accountRoot(scope), "metadata/credentials")
            erasePrivateTree(directory)
        } }
    }
    private class CorruptCredentialException : java.io.IOException("credential_corrupt")
    private suspend fun <T> credentialOutcome(block: suspend () -> T): Outcome<T> = try { Outcome.Success(block()) }
    catch (error: kotlinx.coroutines.CancellationException) { throw error }
    catch (_: CorruptCredentialException) { Outcome.Failure(ProtocolFailure.Unauthenticated) }
    catch (_: java.security.GeneralSecurityException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: java.io.IOException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: android.security.KeyStoreException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: SecurityException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: IllegalArgumentException) { Outcome.Failure(ProtocolFailure.InvalidInput) }
    private companion object { const val MAX_CREDENTIAL_BYTES = 64 * 1024; const val MAX_TOKEN_BYTES = 16 * 1024 }

}

internal fun atomicWrite(file: File, value: String) = atomicWrite(file, value.toByteArray(Charsets.UTF_8))

internal fun atomicWrite(file: File, value: ByteArray) {
    atomicWrite(file) { it.write(value) }
}

/** The writer must finish/flush encoding without closing the stream owned by AtomicFile. */
internal fun atomicWrite(file: File, write: (java.io.FileOutputStream) -> Unit) {
    val atomic = AtomicFile(file); val output = atomic.startWrite()
    try { write(output); atomic.finishWrite(output) }
    catch (error: Exception) { atomic.failWrite(output); throw error }
}

/** FileNotFoundException also represents EACCES on Android. Only ENOENT means absence. */
internal fun openAtomicReadOrNull(file: File): java.io.FileInputStream? = try {
    AtomicFile(file).openRead()
} catch (error: java.io.FileNotFoundException) {
    fun missing(path: File): Boolean = try {
        android.system.Os.stat(path.path)
        false
    } catch (stat: android.system.ErrnoException) {
        if (stat.errno == android.system.OsConstants.ENOENT) true
        else throw java.io.IOException("session_storage_unavailable", stat)
    }
    // AtomicFile can recover its own interrupted write; an unreadable backup is not absence.
    if (missing(file) && missing(File(file.path + ".bak"))) null else throw error
}
