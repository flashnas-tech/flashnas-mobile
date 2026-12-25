package com.hea.cli.mobile.client

import java.math.BigInteger
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

internal actual fun encryptSmbCredential(publicKey: ByteArray, payload: ByteArray): ByteArray {
    var position = 0
    fun length(): Int {
        val b = publicKey[position++].toInt() and 255
        if (b < 128) return b
        require(b in 129..132)
        var size = 0
        repeat(b and 127) { size = (size shl 8) or (publicKey[position++].toInt() and 255) }
        return size
    }
    fun integer(): BigInteger {
        require(publicKey[position++].toInt() == 2)
        val n = length(); require(n > 0 && n <= publicKey.size - position)
        return BigInteger(1, publicKey.copyOfRange(position, position + n)).also { position += n }
    }
    require(publicKey[position++].toInt() == 0x30)
    val size = length(); require(size == publicKey.size - position)
    val modulus = integer(); val exponent = integer(); require(position == publicKey.size)
    val key = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
    val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
    return cipher.doFinal(payload)
}
