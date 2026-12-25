package com.hea.cli.protocol.common

enum class TrafficClass { INTERACTIVE, BACKGROUND, BACKUP }

/** Limits are enforced by the shared transfer engine, independently of the HTTP client. */
data class TransferLimits(
    val maxBytesPerSecond: Long? = null,
    val maxBytesPerJob: Long? = null,
    val maxConcurrentJobs: Int = 1,
    val allowMeteredNetwork: Boolean = false,
    val trafficClass: TrafficClass = TrafficClass.BACKGROUND,
) {
    init {
        require(maxBytesPerSecond == null || maxBytesPerSecond > 0)
        require(maxBytesPerJob == null || maxBytesPerJob > 0)
        require(maxConcurrentJobs > 0)
    }
}

data class TransferProgress(
    val completedBytes: Long,
    val totalBytes: Long? = null,
    val bytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
    val throttled: Boolean = false,
) {
    init { require(completedBytes >= 0) }
}

enum class TransferFailureKind { NETWORK_CHANGED, CONNECTION_LOST, RATE_LIMITED, AUTHENTICATION_REQUIRED, REMOTE_REJECTED, CHECKSUM_MISMATCH }

data class TransferFailure(
    val kind: TransferFailureKind,
    val retryable: Boolean,
    val mayHaveReachedServer: Boolean = false,
    val diagnosticCode: String? = null,
)
