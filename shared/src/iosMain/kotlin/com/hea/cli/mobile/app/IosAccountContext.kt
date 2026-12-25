package com.hea.cli.mobile.app

import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.protocol.common.UserIdentity

/** Shared identity contract for the iOS foreground test client. Tokens remain private in the Kotlin iOS client. */
class IosAccountContext {
    private var account: AccountRecord? = null

    fun activate(deviceId: String, userId: String, userName: String): Boolean {
        if (deviceId.isBlank() || userId.isBlank() || userName.isBlank() ||
            userName.any { it == '/' || it == '\\' || it.code < 32 } || userName in setOf(".", "..")) return false
        account = AccountRecord(AccountScope(ServerIdentity(deviceId), userId), UserIdentity(userId, userName))
        return true
    }

    fun close() { account = null }

    /** Logical paths are encoded once by the native wire adapter; reject traversal before encoding. */
    fun acceptsPath(path: String): Boolean {
        if (account == null || path.isBlank() || '\\' in path || path.any { it.code < 32 }) return false
        return try {
            com.hea.cli.mobile.client.ServerContract.target(path)
            true
        } catch (_: com.hea.cli.mobile.client.ClientException) { false }
    }
}
