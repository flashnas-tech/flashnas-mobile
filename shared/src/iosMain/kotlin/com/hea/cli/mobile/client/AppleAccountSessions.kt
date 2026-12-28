@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.session.CredentialRef
import com.hea.cli.mobile.app.IosPlatformStorage
import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Security.*

/** Private, non-backed-up metadata only. This file never contains a token. */
internal class AppleSessionIndex(private val storage: IosPlatformStorage) : SessionIndexFile {
    private val directory get() = "${storage.durable}/session-registry"
    private val path get() = "$directory/accounts-v2.json"
    override suspend fun read(): String? = withContext(Dispatchers.Default) {
        if (!AppleIO.fm.fileExistsAtPath(path)) return@withContext null
        if (AppleIO.size(path) > 1_048_576) fail("session_index_corrupt")
        val data = NSData.dataWithContentsOfFile(path) ?: fail("storage_unavailable")
        data.bytesArray().decodeToString(throwOnInvalidSequence = true)
    }
    override suspend fun replace(value: String) = withContext(Dispatchers.Default) {
        AppleIO.mkdir(directory)
        if (!NSURL.fileURLWithPath(directory).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)) fail("storage_write_failed")
        // The protection option applies to the new file before its atomic rename.
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            if (!value.encodeToByteArray().data().writeToFile(path,
                    NSDataWritingAtomic or NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication, error.ptr))
                fail("storage_write_failed")
        }
    }
}

/** No enumeration, no synchronizable items, no access group override and no secret logging. */
internal class AppleCredentialStore(serviceSuffix: String = ".sessions.v1") : CredentialStore {
    private val service = (NSBundle.mainBundle.bundleIdentifier ?: "com.hea.cli.mobile") + serviceSuffix
    // Security requires CFBoolean constants, not Kotlin/NSNumber bridge wrappers.
    // This dictionary does not retain values; all dynamic values live through the call.
    private inline fun <T> query(subject: String, reference: CredentialRef, block: (CFMutableDictionaryRef) -> T): T {
        val dictionary = CFDictionaryCreateMutable(null, 0, null, null) ?: fail("credential_unavailable")
        val serviceValue = CFBridgingRetain(service)
        val accountValue = CFBridgingRetain(sha256(subject.encodeToByteArray()))
        try {
            CFDictionarySetValue(dictionary, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(dictionary, kSecAttrService, serviceValue)
            CFDictionarySetValue(dictionary, kSecAttrAccount, accountValue)
            CFDictionarySetValue(dictionary, kSecAttrSynchronizable, kCFBooleanFalse)
            return block(dictionary)
        } finally {
            CFRelease(dictionary)
            serviceValue?.let { CFRelease(it) }; accountValue?.let { CFRelease(it) }
        }
    }
    private fun accountSubject(scope: AccountScope, ref: CredentialRef) = fields("deviceId" to scope.server.deviceId, "userId" to scope.userId, "ref" to ref.value).toString()
    private fun serverSubject(server: ServerIdentity, ref: CredentialRef) = fields("purpose" to "server-p2p-v1", "deviceId" to server.deviceId, "ref" to ref.value).toString()
    override suspend fun put(scope: AccountScope, reference: CredentialRef, token: String) = put(accountSubject(scope, reference), reference, token)
    override suspend fun read(scope: AccountScope, reference: CredentialRef) = read(accountSubject(scope, reference), reference)
    override suspend fun remove(scope: AccountScope, reference: CredentialRef) = remove(accountSubject(scope, reference), reference)
    override suspend fun putServer(server: ServerIdentity, reference: CredentialRef, material: String) = put(serverSubject(server, reference), reference, material)
    override suspend fun readServer(server: ServerIdentity, reference: CredentialRef) = read(serverSubject(server, reference), reference)
    override suspend fun removeServer(server: ServerIdentity, reference: CredentialRef) = remove(serverSubject(server, reference), reference)
    private fun check(status: Int) {
        if (status == errSecSuccess) return
        if (status == errSecInteractionNotAllowed || status == errSecNotAvailable) fail("credential_unavailable")
        throw ClientException("credential_storage_failed", status.toString())
    }
    private suspend fun put(subject: String, reference: CredentialRef, token: String) = withContext(Dispatchers.Default) {
        val data = CFBridgingRetain(token.encodeToByteArray().data()) ?: fail("credential_storage_failed")
        try { query(subject, reference) {
            CFDictionarySetValue(it, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            CFDictionarySetValue(it, kSecValueData, data)
            check(SecItemAdd(it, null))
        } } finally { CFRelease(data) }
    }
    private suspend fun read(subject: String, reference: CredentialRef): String? = withContext(Dispatchers.Default) {
        query(subject, reference) { query -> memScoped {
            CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
            val result = alloc<CFTypeRefVar>(); result.value = null
            val status = SecItemCopyMatching(query, result.ptr)
            if (status == errSecItemNotFound) return@memScoped null
            check(status)
            val data = result.value?.let { CFBridgingRelease(it) as? NSData } ?: fail("credential_storage_failed")
            data.bytesArray().decodeToString(throwOnInvalidSequence = true)
        } }
    }
    private suspend fun remove(subject: String, reference: CredentialRef) = withContext(Dispatchers.Default) {
        query(subject, reference) {
            val status = SecItemDelete(it)
            if (status != errSecItemNotFound) check(status)
        }
    }
}
