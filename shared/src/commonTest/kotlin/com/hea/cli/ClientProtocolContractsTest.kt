package com.hea.cli

import com.hea.cli.mobile.client.*
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class ClientProtocolContractsTest {
    private class Wire(val response: (String, JsonObject) -> JsonObject) : ClientWire {
        val methods = mutableListOf<String>()

        override suspend fun rpc(
            endpoint: String,
            method: String,
            params: JsonObject,
            token: String?,
        ): JsonObject {
            methods += method
            return response(method, params)
        }

        override fun origin(address: String, local: Boolean): String {
            if (!address.startsWith("https://") && !(local && address.startsWith("http://")))
                throw ClientException("invalid_address")
            return address.trimEnd('/')
        }

        override fun hash(value: String) = "hash($value)"

        override fun uuid() = "generation"
    }

    @Test
    fun identityMismatchStopsBeforeSendingCredentials() = runTest {
        val wire = Wire { _, _ -> fields("deviceId" to "another-device") }
        val failure =
            assertFailsWith<ClientException> {
                ClientProtocol(wire)
                    .login(
                        ClientEndpoint("https://server", false, "expected-device"),
                        "alice",
                        "secret",
                        emptyMap(),
                    )
            }
        assertEquals("identity_mismatch", failure.code)
        assertEquals(listOf("sysc:status"), wire.methods)
    }

    @Test
    fun challengeProofNeverSendsPlaintextPasswordAndFailureIsNotReplayed() = runTest {
        val wire = Wire { method, params ->
            when (method) {
                "sysc:status" -> fields("deviceId" to "server")
                "uc:pre_auth" ->
                    fields("salt" to "salt", "challenge" to "nonce", "preAuthId" to "challenge-id")
                "uc:login" -> {
                    assertEquals("", params.text("password"))
                    assertEquals("hash(noncehash(saltsecret))", params.text("clientProof"))
                    assertEquals("challenge-id", params.text("preAuthId"))
                    throw IllegalStateException("connection lost after sending request")
                }
                else -> error("unexpected RPC")
            }
        }
        assertFailsWith<IllegalStateException> {
            ClientProtocol(wire)
                .login(
                    ClientEndpoint("https://server", false, "server"),
                    "alice",
                    "secret",
                    emptyMap(),
                )
        }
        assertEquals(listOf("sysc:status", "uc:pre_auth", "uc:login"), wire.methods)
    }

    @Test
    fun fileInfoAndMediaMetadataPreserveRemotePaths() {
        val node =
            decodeNode(
                Json.parseToJsonElement(
                        """{
            "fileInfo": {"id":"image-1","name":"中文.jpg","accessPath":"/fc/files/alice/a%20b.jpg",
              "size":456,"modifiedTimestamp":"revision","mediaProfile":{"metadata":{"isMotionPhoto":true,"takenAt":"date"}}},
            "mimeType":"image/jpeg"
        }"""
                    )
                    .jsonObject
            )
        assertEquals("/fc/files/alice/a%20b.jpg", node.path.value)
        assertEquals("image/jpeg", node.mimeType)
        assertEquals(456L, node.sizeBytes)
        assertTrue(node.motionPhoto)
        assertEquals("date", node.takenAt)
    }

    @Test
    fun inviteParsingRejectsDuplicatesAndDoesNotTreatLoginAsAnInvite() {
        assertFailsWith<ClientException> {
            accessFields(listOf("d" to "a", "d" to "b"), "https://server") { it }
        }
        val login =
            accessFields(
                listOf("d" to "name", "action" to "login", "user" to "ignored", "pwd" to "ignored"),
                "https://server",
            ) {
                error("must not decode")
            }
        assertEquals("", login.userName)
        assertEquals("", login.password)
        assertEquals("", login.directURL)
    }

    @Test
    fun cancellationIsNeverReportedAsAnFsFailure() = runTest {
        assertFailsWith<CancellationException> {
            fsAttempt<Unit> { throw CancellationException("closed") }
        }
    }
}
