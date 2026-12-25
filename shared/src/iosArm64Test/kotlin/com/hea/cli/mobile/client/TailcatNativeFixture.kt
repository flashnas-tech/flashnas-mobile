@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.native.tailcat.*
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

internal class TailcatHttpNativeFixture(val server: NativeHandle, val listener: NativeHandle, val connection: TailcatConnection) {
        suspend fun accept(): AppleTailcatStream {
            val raw = TailcatNativeCalls.call(15_000, discard = { TailcatNativeCalls.close(it) }) { token ->
                TailcatNativeCalls.handle { tc_listener_accept(listener.get(), token, it, null) }
            }
            return NativeStream(NativeHandle(raw))
        }
        suspend fun close() { listener.close(); server.close() }
    }
internal suspend fun tailcatNativeFixture(scope: AccountScope): TailcatHttpNativeFixture {
        val region = NSData.dataWithContentsOfFile("/var/mobile/tailcat-region.json")
            ?.bytesArray()?.decodeToString()?.let { Json.parseToJsonElement(it) } ?: error("explicit_relay_fixture_required")
        val raw = TailcatNativeCalls.call(15_000, discard = { TailcatNativeCalls.close(it) }) {
            memScoped { TailcatNativeCalls.handle { tc_server_new(fields("region" to region).toString().cstr.ptr, it, null) } }
        }
        val server = NativeHandle(raw)
        try {
            val listener = TailcatNativeCalls.call(15_000, discard = { TailcatNativeCalls.close(it) }) { token ->
                TailcatNativeCalls.handle { tc_server_listen(raw, token, 38999u, TC_TCP.toInt(), it, null) }
            }
            val address = TailcatNativeCalls.call(15_000) { token -> memScoped {
                val out = alloc<CPointerVar<ByteVar>>(); out.value = null
                TailcatNativeCalls.check(tc_info(raw, token, out.ptr, null))
                try { Json.parseToJsonElement(out.value!!.toKString()).jsonObject["address"]!!.jsonPrimitive.content }
                finally { tc_free(out.value) }
            } }
            return TailcatHttpNativeFixture(server, NativeHandle(listener), TailcatConnection(scope, 38999, address))
        } catch (e: Exception) { server.close(); throw e }
    }
