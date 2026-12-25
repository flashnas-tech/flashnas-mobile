package com.hea.cli.mobile.client

/** Platform streams, consumed by the network owner only; no UI or process API. */
internal interface TailcatByteClient {
    suspend fun dial(timeoutMillis: Long): TailcatByteStream
    /** Only the sync port captured from protected NAS material, never caller input. */
    suspend fun dialSync(timeoutMillis: Long): TailcatByteStream = throw TailcatTransportFailure("sync_transport_unavailable")
    /** Platforms without a native discovery probe must not guess the path. */
    suspend fun probePath(timeoutMillis: Long): TailcatPath = TailcatPath.UNKNOWN
    suspend fun close()
}
internal interface TailcatByteStream {
    /** Empty only at EOF. Bounded chunks; no bound on total file size. */
    suspend fun read(timeoutMillis: Long): ByteArray
    suspend fun write(bytes: ByteArray, timeoutMillis: Long)
    suspend fun closeWrite(timeoutMillis: Long)
    suspend fun close()
}
internal class TailcatTransportFailure(val kind: String, val transferred: Long = 0) : Exception(kind)
