package com.hea.cli.common.routing

import kotlin.time.Instant

/** Only an adapter with verified provider evidence may supply a signal. Never infer from a URL. */
enum class RemoteProviderSignal { QUOTA_EXHAUSTED, CONFIGURATION_INVALID, ACCESS_BLOCKED }
enum class RemoteFailureKind {
    TEMPORARY, RATE_LIMITED, QUOTA_EXHAUSTED, CONFIGURATION_INVALID,
    ACCESS_BLOCKED, REQUEST_TOO_LARGE, HTTP_REJECTED,
}

/** Contains no body, URL or credentials. NAS protocol rejections are handled by the account gate. */
data class RemoteAccessFailure(val kind: RemoteFailureKind, val retryAfterMillis: Long? = null)

/** Only for operations expecting JSON, never for user HTML files. */
fun isHtmlResponse(contentType: String?): Boolean = contentType?.substringBefore(';')?.trim()?.lowercase() in
    setOf("text/html", "application/xhtml+xml")

fun remoteHttpFailure(
    status: Int,
    retryAfter: String? = null,
    nowEpochMillis: Long,
    signal: RemoteProviderSignal? = null,
    expectedJsonButReceivedHtml: Boolean = false,
): RemoteAccessFailure? {
    val kind = when {
        signal == RemoteProviderSignal.QUOTA_EXHAUSTED -> RemoteFailureKind.QUOTA_EXHAUSTED
        signal == RemoteProviderSignal.CONFIGURATION_INVALID -> RemoteFailureKind.CONFIGURATION_INVALID
        signal == RemoteProviderSignal.ACCESS_BLOCKED -> RemoteFailureKind.ACCESS_BLOCKED
        status == 429 -> RemoteFailureKind.RATE_LIMITED
        status == 413 -> RemoteFailureKind.REQUEST_TOO_LARGE
        status in setOf(408, 500, 502, 503, 504, 520, 521, 522, 523, 524) -> RemoteFailureKind.TEMPORARY
        expectedJsonButReceivedHtml -> RemoteFailureKind.ACCESS_BLOCKED
        status !in 200..299 -> RemoteFailureKind.HTTP_REJECTED
        else -> return null
    }
    return RemoteAccessFailure(kind, retryAfterMillis(retryAfter, nowEpochMillis))
}

/** RFC 9110 delay-seconds / preferred IMF-fixdate. Invalid input falls back to caller policy. */
fun retryAfterMillis(value: String?, nowEpochMillis: Long): Long? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 } ?: return null
    if (text.all { it in '0'..'9' }) {
        val seconds = text.toLongOrNull() ?: return Long.MAX_VALUE
        return if (seconds > Long.MAX_VALUE / 1000) Long.MAX_VALUE else seconds * 1000
    }
    val match = httpDate.matchEntire(text) ?: return null
    val (_, day, month, year, time) = match.destructured
    val monthIndex = months.indexOf(month).takeIf { it >= 0 } ?: return null
    val date = "$year-${(monthIndex + 1).toString().padStart(2, '0')}-$day" + "T${time}Z"
    val deadline = runCatching { Instant.parse(date).toEpochMilliseconds() }.getOrNull() ?: return null
    if (deadline <= nowEpochMillis) return 0
    return if (nowEpochMillis < 0 && deadline > Long.MAX_VALUE + nowEpochMillis) Long.MAX_VALUE
        else deadline - nowEpochMillis
}

private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
private val httpDate = Regex("(Mon|Tue|Wed|Thu|Fri|Sat|Sun), ([0-9]{2}) ([A-Za-z]{3}) ([0-9]{4}) ([0-9]{2}:[0-9]{2}:[0-9]{2}) GMT")

sealed interface RemoteRecovery {
    data class RetryAfter(val delayMillis: Long) : RemoteRecovery
    data object TryVerifiedAlternative : RemoteRecovery
    data object ReconcileBeforeRetry : RemoteRecovery
    data object Stop : RemoteRecovery
}

/** Plans an action, never dispatches or replays IO. Callers supply the existing bounded policy. */
fun remoteRecovery(
    failure: RemoteAccessFailure,
    replaySafety: ReplaySafety,
    mayHaveReachedServer: Boolean,
    retriesRemaining: Int,
    fallbackDelayMillis: Long,
    hasVerifiedAlternative: Boolean,
): RemoteRecovery {
    require(retriesRemaining >= 0 && fallbackDelayMillis >= 0)
    if (replaySafety == ReplaySafety.NON_REPLAYABLE && mayHaveReachedServer)
        return RemoteRecovery.ReconcileBeforeRetry
    if (retriesRemaining == 0) return RemoteRecovery.Stop
    return when (failure.kind) {
        RemoteFailureKind.RATE_LIMITED -> RemoteRecovery.RetryAfter(failure.retryAfterMillis ?: fallbackDelayMillis)
        RemoteFailureKind.TEMPORARY -> when {
            failure.retryAfterMillis != null -> RemoteRecovery.RetryAfter(failure.retryAfterMillis)
            hasVerifiedAlternative -> RemoteRecovery.TryVerifiedAlternative
            else -> RemoteRecovery.RetryAfter(fallbackDelayMillis)
        }
        RemoteFailureKind.QUOTA_EXHAUSTED, RemoteFailureKind.CONFIGURATION_INVALID,
        RemoteFailureKind.ACCESS_BLOCKED -> if (hasVerifiedAlternative) RemoteRecovery.TryVerifiedAlternative else RemoteRecovery.Stop
        // An arbitrary 4xx/oversized request is not evidence that another address will fix it.
        RemoteFailureKind.REQUEST_TOO_LARGE, RemoteFailureKind.HTTP_REJECTED -> RemoteRecovery.Stop
    }
}
