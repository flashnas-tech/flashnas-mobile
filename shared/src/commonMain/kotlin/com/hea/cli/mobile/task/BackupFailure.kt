package com.hea.cli.mobile.task

import com.hea.cli.common.routing.NetworkState
import com.hea.cli.common.routing.hasNoNetwork
import com.hea.cli.protocol.common.ProtocolFailure
import com.hea.cli.common.logging.businessFailureCode

/** Preserve actionable rejection reasons; a known outage is a condition, not an exhausted attempt. */
fun backupRootFailure(reason: ProtocolFailure, network: NetworkState): TaskExecutionResult = when (reason) {
    ProtocolFailure.Unauthenticated -> TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, "authentication_required")
    ProtocolFailure.PermissionDenied -> TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "backup_root_permission_denied")
    ProtocolFailure.NotFound -> TaskExecutionResult.Failed("backup_root_not_found", false)
    ProtocolFailure.Conflict, ProtocolFailure.InvalidInput -> TaskExecutionResult.Failed("backup_root_changed", false)
    is ProtocolFailure.Remote -> when (reason.code) {
        "entitlement_required", "entitlement_verification_required" -> TaskExecutionResult.Failed(reason.code, false)
        "1001", "http_401" -> TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, "authentication_required")
        "1012" -> TaskExecutionResult.Blocked(TaskState.WAITING_AUTHENTICATION, "password_change_required")
        "1002", "http_403" -> TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "backup_root_permission_denied")
        "http_404" -> TaskExecutionResult.Failed("backup_root_not_found", false)
        else -> if (network.hasNoNetwork()) TaskExecutionResult.Blocked(TaskState.WAITING_NETWORK, "network_unavailable")
            else TaskExecutionResult.Failed("backup_root_${businessFailureCode(reason)}", true)
    }
    else -> if (network.hasNoNetwork()) TaskExecutionResult.Blocked(TaskState.WAITING_NETWORK, "network_unavailable")
        else TaskExecutionResult.Failed("backup_root_${businessFailureCode(reason)}", true)
}
