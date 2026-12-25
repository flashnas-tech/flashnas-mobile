package com.hea.cli.mobile.network

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.CredentialRef
import java.util.concurrent.atomic.AtomicBoolean

internal class NativeAccountLease(val account: AndroidTailcatAccount, private val releaseLast: () -> Boolean = { true }) {
    private val released = AtomicBoolean()
    fun release(): AndroidTailcatAccount? =
        if (released.compareAndSet(false, true) && releaseLast()) account.also { it.stop() } else null
}

internal class AndroidNativeAccounts {
    private data class Key(val scope: AccountScope, val login: CredentialRef, val material: CredentialRef)
    private class Entry(val account: AndroidTailcatAccount, var users: Int = 0)
    private val entries = mutableMapOf<Key, Entry>()

    fun acquire(scope: AccountScope, login: CredentialRef, material: CredentialRef, create: () -> AndroidTailcatAccount): NativeAccountLease {
        val key = Key(scope, login, material)
        val entry = synchronized(entries) { entries.getOrPut(key) { Entry(create()) }.also { it.users++ } }
        return NativeAccountLease(entry.account) {
            synchronized(entries) {
                entry.users--
                if (entry.users == 0) entries.remove(key)
                entry.users == 0
            }
        }
    }
}
