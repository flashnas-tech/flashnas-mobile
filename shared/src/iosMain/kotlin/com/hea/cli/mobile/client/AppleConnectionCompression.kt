@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.cinterop.*
import platform.zlib.Z_OK
import platform.zlib.uncompress2

internal actual fun inflateConnectionCard(input: ByteArray, limit: Int): ByteArray = memScoped {
    require(input.isNotEmpty())
    val output = ByteArray(limit + 1)
    val inputLength = alloc<ULongVar>().apply { value = input.size.toULong() }
    val outputLength = alloc<ULongVar>().apply { value = output.size.toULong() }
    val status = output.usePinned { destination ->
        input.usePinned { source ->
            uncompress2(destination.addressOf(0).reinterpret(), outputLength.ptr,
                source.addressOf(0).reinterpret(), inputLength.ptr)
        }
    }
    require(status == Z_OK && inputLength.value == input.size.toULong() && outputLength.value <= limit.toULong())
    output.copyOf(outputLength.value.toInt())
}
