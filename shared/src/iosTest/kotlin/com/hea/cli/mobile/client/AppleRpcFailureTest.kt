package com.hea.cli.mobile.client

import kotlinx.serialization.json.*
import kotlin.test.*

class AppleRpcFailureTest {
    @Test fun preservesExplicitLicenseRejectionOnPermissionFailure() {
        val error = buildJsonObject {
            put("code", 1002)
            putJsonObject("data") { put("reason", "ENTITLEMENT_REQUIRED") }
        }
        assertEquals("entitlement_required", appleRpcFailure(error).code)
    }
    @Test fun explicitRejectionsStayDistinctFromUncertainTransportFailures() {
        // contracts/common/error.rs rpc_code values, independent of human message/data.
        for ((wire, expected) in mapOf(-32602 to "invalid_params", 1002 to "permission_denied",
            1003 to "not_found", 1004 to "already_exists", 1005 to "conflict", 1006 to "unsupported")) {
            val error = appleRpcFailure(buildJsonObject { put("code", wire); put("message", "ignored localized message") })
            assertEquals(expected, error.code)
            assertEquals(wire.toString(), error.detail)
        }
    }
    @Test fun unknownAndMissingCodesCannotBecomeConfirmedRejection() {
        for (value in listOf(buildJsonObject { put("code", -32603); put("message", "unsupported") },
            buildJsonObject { put("message", "permission_denied") })) {
            assertEquals("rpc_failed", appleRpcFailure(value).code)
        }
    }
    @Test fun existingAccountGateInputsArePreserved() {
        assertEquals("unauthenticated", appleRpcFailure(buildJsonObject { put("code", 1001) }).code)
        val restricted = appleRpcFailure(buildJsonObject { put("code", 1012) })
        assertEquals("rpc_failed", restricted.code)
        assertEquals("1012", restricted.detail)
    }
}
