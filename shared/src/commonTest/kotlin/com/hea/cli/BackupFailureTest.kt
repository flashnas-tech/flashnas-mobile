package com.hea.cli

import com.hea.cli.common.routing.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.ProtocolFailure
import kotlin.test.*

class BackupFailureTest {
    private val offline = NetworkState("offline", NetworkTransport.NONE, false, false, false)
    @Test fun explicitEntitlementRejectionDoesNotTriggerAutomaticRetries() {
        for (code in listOf("entitlement_required", "entitlement_verification_required")) {
            assertEquals(TaskExecutionResult.Failed(code, false), backupRootFailure(ProtocolFailure.Remote(code), offline))
        }
        assertEquals(TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "backup_root_permission_denied"),
            backupRootFailure(ProtocolFailure.Remote("http_403"), offline))
    }
    @Test fun knownOutageWaitsButLanWithoutInternetRemainsUsable() {
        assertTrue(offline.hasNoNetwork())
        val lan = NetworkState("lan", NetworkTransport.WIFI, false, false, true)
        assertFalse(lan.hasNoNetwork())
        assertEquals(TaskExecutionResult.Blocked(TaskState.WAITING_NETWORK, "network_unavailable"), backupRootFailure(ProtocolFailure.Timeout, offline))
        assertEquals(TaskExecutionResult.Failed("backup_root_timeout", true), backupRootFailure(ProtocolFailure.Timeout, lan))
    }
    @Test fun outageDoesNotHidePermissionOrMissingFolder() {
        assertEquals(TaskExecutionResult.Blocked(TaskState.WAITING_PERMISSION, "backup_root_permission_denied"), backupRootFailure(ProtocolFailure.PermissionDenied, offline))
        assertEquals(TaskExecutionResult.Failed("backup_root_not_found", false), backupRootFailure(ProtocolFailure.NotFound, offline))
    }
}
