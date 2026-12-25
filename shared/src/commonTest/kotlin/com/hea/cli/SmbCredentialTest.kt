package com.hea.cli

import com.hea.cli.mobile.client.ntHash
import kotlin.test.Test
import kotlin.test.assertEquals

class SmbCredentialTest {
    @Test fun rfc1320AndNtlmVectors() {
        fun hash(bytes: ByteArray) = ntHash(bytes).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", hash(byteArrayOf()))
        assertEquals("a448017aaf21d8525fc10ae87aa6729d", hash("abc".encodeToByteArray()))
        val password = "Password"
        val utf16 = ByteArray(password.length * 2) { i -> (password[i / 2].code ushr ((i % 2) * 8)).toByte() }
        assertEquals("a4f49c406510bdcab6824ee7c30fd852", hash(utf16))
    }
}
