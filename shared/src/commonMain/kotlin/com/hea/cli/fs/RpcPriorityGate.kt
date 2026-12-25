package com.hea.cli.fs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Equal-priority RPCs; bulk readers wait at chunk boundaries. No bandwidth tiers. */
class RpcPriorityGate {
    private val requests = MutableStateFlow(0)
    val pending: Int get() = requests.value

    fun beginRpc(): RpcLease {
        requests.update { it + 1 }
        return RpcLease { requests.update { count -> check(count > 0); count - 1 } }
    }

    @Throws(Exception::class)
    suspend fun awaitTransfer() { requests.first { it == 0 } }
}

class RpcLease internal constructor(private val release: () -> Unit) {
    private val closed = MutableStateFlow(false)
    fun close() { if (closed.compareAndSet(false, true)) release() }
}
