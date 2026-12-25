package com.hea.cli.mobile.client

/** A bound on the rebuildable local envelope, not on valid server responses. */
internal object SpaceCatalogBytes {
    const val MAX_BYTES = 4 * 1024 * 1024

    fun encode(text: String): ByteArray = text.encodeToByteArray(throwOnInvalidSequence = true).also {
        if (it.size > MAX_BYTES) fail("storage_write_failed")
    }

    /** Read at most the limit plus one byte, even if the file grows after it is opened. */
    fun read(readChunk: (Int) -> ByteArray): String {
        val chunks = mutableListOf<ByteArray>()
        var total = 0
        while (true) {
            val chunk = readChunk(minOf(65536, MAX_BYTES + 1 - total))
            if (chunk.isEmpty()) break
            if (chunk.size > MAX_BYTES - total) fail("storage_read_failed")
            chunks += chunk
            total += chunk.size
        }
        val bytes = ByteArray(total)
        var offset = 0
        for (chunk in chunks) { chunk.copyInto(bytes, offset); offset += chunk.size }
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }
}
