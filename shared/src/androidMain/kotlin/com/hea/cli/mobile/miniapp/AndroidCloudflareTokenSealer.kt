package com.hea.cli.mobile.miniapp

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.client.checkedBase64
import com.hea.cli.mobile.client.fields
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

/** One ephemeral key per explicit configuration. No reusable key or token in this object. */
internal class AndroidCloudflareTokenSealer(private val scope: AccountScope) : CloudflareTokenSealer {
    override suspend fun seal(challenge: JsonObject, token: String, autoStart: Boolean): JsonObject =
        withContext(Dispatchers.Default) {
            fun string(key: String) = (challenge[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: error("invalid_response")
            val id = string("challengeId")
            require(id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")))
            val serverKey = checkedBase64(string("publicKey"), 65)
            require(serverKey[0] == 4.toByte())
            val local = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair()
            val publicKey = local.public as ECPublicKey
            val peer = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(
                ECPoint(BigInteger(1, serverKey.copyOfRange(1, 33)), BigInteger(1, serverKey.copyOfRange(33, 65))),
                publicKey.params))
            val context = listOf("flashnas-cloudflare-v1", scope.server.deviceId, scope.userId, id, autoStart.toString())
            require(context.none { '\n' in it || '\r' in it })
            val aad = context.joinToString("\n").encodeToByteArray()
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(local.private)
                doPhase(peer, true)
                generateSecret()
            }
            val key = ByteArray(32)
            val plaintext = token.encodeToByteArray()
            try {
                require(shared.size == 32)
                HKDFBytesGenerator(SHA256Digest()).apply {
                    init(HKDFParameters(shared, serverKey, aad))
                    generateBytes(key, 0, key.size)
                }
                val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
                val sealed = Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                    updateAAD(aad)
                    doFinal(plaintext)
                }
                val clientKey = byteArrayOf(4) + coordinate(publicKey.w.affineX) + coordinate(publicKey.w.affineY)
                fields("challengeId" to id, "clientKey" to Base64.encode(clientKey),
                    "nonce" to Base64.encode(nonce), "sealed" to Base64.encode(sealed))
            } finally {
                shared.fill(0)
                key.fill(0)
                plaintext.fill(0)
            }
        }

    private fun coordinate(value: BigInteger): ByteArray {
        val bytes = value.toByteArray()
        val start = (bytes.size - 32).coerceAtLeast(0)
        return bytes.copyInto(ByteArray(32), 32 - (bytes.size - start), start)
    }
}
