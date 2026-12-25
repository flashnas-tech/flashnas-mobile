package com.hea.cli.mobile.client

import java.util.zip.Inflater

internal actual fun inflateConnectionCard(input: ByteArray, limit: Int): ByteArray {
    val inflater = Inflater()
    try {
        inflater.setInput(input)
        // One spare byte lets zlib consume its trailer when the output exactly fills the limit.
        val output = ByteArray(limit + 1)
        var size = 0
        while (!inflater.finished()) {
            val count = inflater.inflate(output, size, output.size - size)
            require(count > 0 || inflater.finished())
            size += count
            require(size <= limit)
        }
        require(inflater.remaining == 0)
        return output.copyOf(size)
    } finally {
        inflater.end()
    }
}
