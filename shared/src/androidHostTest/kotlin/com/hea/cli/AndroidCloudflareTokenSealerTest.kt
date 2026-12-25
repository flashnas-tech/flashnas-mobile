package com.hea.cli

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.client.fields
import com.hea.cli.mobile.miniapp.AndroidCloudflareTokenSealer
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlin.io.encoding.Base64
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class AndroidCloudflareTokenSealerTest {
    private val sealer = AndroidCloudflareTokenSealer(AccountScope(ServerIdentity("nas"), "user01"))
    private val id = "00000000-0000-4000-8000-000000000001"

    @Test fun freshNativeEnvelopesOnlyExposePublicFields() = runTest {
        val publicKey = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair().public.encoded.takeLast(65).toByteArray()
        val challenge = fields("challengeId" to id, "publicKey" to Base64.encode(publicKey))
        val sample = "synthetic-test-input"
        val first = sealer.seal(challenge, sample, false)
        val next = sealer.seal(challenge, sample, false)
        assertEquals(setOf("challengeId", "clientKey", "nonce", "sealed"), first.keys)
        assertEquals(id, first.getValue("challengeId").jsonPrimitive.content)
        for ((key, length) in mapOf("clientKey" to 65, "nonce" to 12, "sealed" to sample.length + 16)) {
            assertEquals(length, Base64.decode(first.getValue(key).jsonPrimitive.content).size)
            assertNotEquals(first[key], next[key])
        }
        assertFalse(first.toString().contains(sample))
    }

    @Test fun incompleteKeyAndInvalidChallengeNeverProduceARequest() = runTest {
        for (params in listOf(fields(), fields("challengeId" to id, "publicKey" to "AA=="),
            fields("challengeId" to id, "publicKey" to Base64.encode(ByteArray(65))),
            fields("challengeId" to "wrong", "publicKey" to "AA=="))) {
            assertFails { sealer.seal(params, "synthetic-test-input", true) }
        }
    }
}
