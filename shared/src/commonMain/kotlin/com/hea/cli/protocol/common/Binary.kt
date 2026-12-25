package com.hea.cli.protocol.common

/** A bounded stream reader. Implementations must never materialize the whole file. */
interface BinaryReader {
    /** Returns at most maxBytes, or null at EOF; implementations must not buffer the whole source. */
    @Throws(Exception::class)
    suspend fun read(maxBytes: Int): ByteArray?
    @Throws(Exception::class)
    suspend fun close()
}

/** Random access is needed by resumed upload/download paths; offset is a byte position. */
interface BinarySource {
    val sizeBytes: Long
    @Throws(Exception::class)
    suspend fun open(offset: Long = 0): BinaryReader
}

interface BinarySink {
    /** Writes one bounded chunk at the exact checkpoint offset. */
    @Throws(Exception::class)
    suspend fun write(offset: Long, bytes: ByteArray)
}
