package com.hea.cli.protocol.common

/** Contract-level outcomes contain no HTTP status or JSON-RPC envelope. */
sealed interface Outcome<out T> {
    data class Success<T>(val value: T) : Outcome<T>
    data class Failure(val reason: ProtocolFailure) : Outcome<Nothing>
}

sealed interface ProtocolFailure {
    data object Unauthenticated : ProtocolFailure
    data object PermissionDenied : ProtocolFailure
    data object NotFound : ProtocolFailure
    data object Conflict : ProtocolFailure
    data object InvalidInput : ProtocolFailure
    data object Unavailable : ProtocolFailure
    data object Timeout : ProtocolFailure
    data object Cancelled : ProtocolFailure
    data class Remote(val code: String, val details: Map<String, String> = emptyMap()) : ProtocolFailure
    data class InvalidResponse(val reason: String) : ProtocolFailure
    data class Unknown(val diagnosticCode: String? = null) : ProtocolFailure
}

data class OperationReceipt(val accepted: Boolean = true, val operationId: String? = null)
