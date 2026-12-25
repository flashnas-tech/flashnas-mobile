package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class ClientRpcFailureTest {
    @Test fun explicitUploadDenialsUseOnlyTheNasReason() {
        val readOnly = """{"code":"PERMISSION_DENIED","reason":"ENTITLEMENT_REQUIRED"}"""
        fun denial(text: String) = uploadEntitlementFailure(403, "application/json; charset=utf-8") { text.encodeToByteArray() }
        assertEquals("entitlement_required", denial(readOnly))
        assertEquals("entitlement_verification_required", denial(readOnly.replace("_REQUIRED", "_VERIFICATION_REQUIRED")))
        assertNull(denial(readOnly.replace("PERMISSION_DENIED", "CONFLICT")))
        assertNull(denial(readOnly.replace("reason", "message")))
        assertNull(denial(readOnly.replace("_REQUIRED", "_UNKNOWN")))
        assertNull(denial(readOnly.padEnd(4097)))
        assertNull(denial("invalid"))
        assertNull(uploadEntitlementFailure(403, "text/html") { error("must not read") })
        assertNull(uploadEntitlementFailure(401, "application/json") { error("must not read") })
    }

    @Test fun commercialDenialsKeepStableReasonAndDoNotBecomeAuthenticationErrors() {
        assertEquals("entitlement_required", clientRpcFailure("1002", "ENTITLEMENT_REQUIRED").code)
        assertEquals("entitlement_verification_required", clientRpcFailure("1002", "ENTITLEMENT_VERIFICATION_REQUIRED").code)
        assertEquals("permission_denied", clientRpcFailure("1002", "unknown user text").code)
        assertEquals("unauthenticated", clientRpcFailure("1001", "ENTITLEMENT_REQUIRED").code)
        assertEquals("1002", clientRpcFailure("1002", "ENTITLEMENT_REQUIRED").detail)
    }

    @Test fun mappedRejectionsContinueButLostResponseStopsBeforeNextItem() = runTest {
        val invoked = mutableListOf<String>()
        val result = FileBatchOperations.execute(listOf("a", "b", "c", "d", "e"), { true }, skipConflicts = true) {
            invoked += it
            when (it) {
                "a" -> throw clientRpcFailure("1002")
                "b" -> throw clientRpcFailure("1004")
                "d" -> throw ClientException("operation_uncertain")
                else -> "destination/$it"
            }
        }
        assertEquals(listOf("a", "b", "c", "d"), invoked)
        assertEquals(listOf("failed", "skipped", "success", "uncertain", "pending"), result.items.map { it.status })
        assertEquals("destination/c", result.items[2].result)
    }

    @Test fun wireRejectionsMatchBatchPolicyWithoutUsingMessages() {
        for ((raw, code) in mapOf("-32602" to "invalid_params", "1002" to "permission_denied",
            "1003" to "not_found", "1004" to "already_exists", "1006" to "unsupported")) {
            val failure = clientRpcFailure(raw)
            assertEquals(code, failure.code)
            assertEquals(raw, failure.detail)
            assertTrue(FileBatchOperations.isDefiniteFailure(failure.code))
        }
        // Conflict alone does not prove the operation's outcome; authentication must stop it.
        for (raw in listOf("1001", "1005", "1012", "-32603", "", "permission_denied")) {
            val failure = clientRpcFailure(raw)
            assertEquals(raw, failure.detail)
            assertFalse(FileBatchOperations.isDefiniteFailure(failure.code))
        }
        assertEquals("unauthenticated", clientRpcFailure("1001").code)
        assertEquals("rpc_failed", clientRpcFailure("1012").code)
    }
}
