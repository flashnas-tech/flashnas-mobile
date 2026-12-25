package com.hea.cli.mobile.client

import kotlinx.serialization.json.JsonObject

/** Password enrollment only. This does not implement an SMB client. */
internal fun smbCredential(challenge: JsonObject, password: String, verifier: String, hash: (String) -> String): String? {
    val key = challenge.text("smbPublicKey").takeIf { it.isNotEmpty() } ?: return null
    val passwordBytes = ByteArray(password.length * 2) { i -> (password[i / 2].code ushr ((i % 2) * 8)).toByte() }
    val nt = ntHash(passwordBytes)
    val payload = nt + hexBytes(hash(verifier)) + hexBytes(hash(challenge.text("preAuthId")))
    try { return encryptSmbCredential(hexBytes(key), payload).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } }
    finally { passwordBytes.fill(0); nt.fill(0); payload.fill(0) }
}
internal expect fun encryptSmbCredential(publicKey: ByteArray, payload: ByteArray): ByteArray
internal fun hexBytes(s: String): ByteArray {
    require(s.length % 2 == 0)
    return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

// RFC 1320 MD4, solely for the NTLM protocol's UTF-16LE password hash.
internal fun ntHash(input: ByteArray): ByteArray {
    val padded = ByteArray(((input.size + 8) / 64 + 1) * 64)
    input.copyInto(padded); padded[input.size] = 0x80.toByte()
    val bits = input.size.toLong() * 8
    repeat(8) { padded[padded.size - 8 + it] = (bits ushr (8 * it)).toByte() }
    val state = intArrayOf(0x67452301, 0xefcdab89.toInt(), 0x98badcfe.toInt(), 0x10325476)
    val words = IntArray(16)
    fun rotate(x: Int, n: Int) = (x shl n) or (x ushr (32 - n))
    for (offset in padded.indices step 64) {
        repeat(16) { j -> words[j] = (0..3).fold(0) { a, k -> a or ((padded[offset + j * 4 + k].toInt() and 255) shl (8 * k)) } }
        val v = state.copyOf()
        repeat(48) { n ->
            val i = (4 - n % 4) % 4
            val b = v[(i + 1) % 4]; val c = v[(i + 2) % 4]; val d = v[(i + 3) % 4]
            val round = n / 16; val j = n % 16
            val index = when (round) { 0 -> j; 1 -> (j % 4) * 4 + j / 4; else -> intArrayOf(0,8,4,12,2,10,6,14,1,9,5,13,3,11,7,15)[j] }
            val f = when (round) { 0 -> (b and c) or (b.inv() and d); 1 -> (b and c) or (b and d) or (c and d); else -> b xor c xor d }
            val shift = when (round) { 0 -> intArrayOf(3,7,11,19); 1 -> intArrayOf(3,5,9,13); else -> intArrayOf(3,9,11,15) }[j % 4]
            val constant = when (round) { 0 -> 0; 1 -> 0x5a827999; else -> 0x6ed9eba1 }
            v[i] = rotate(v[i] + f + words[index] + constant, shift)
        }
        repeat(4) { state[it] += v[it] }; v.fill(0)
    }
    val result = ByteArray(16) { (state[it / 4] ushr ((it % 4) * 8)).toByte() }
    padded.fill(0); words.fill(0); state.fill(0)
    return result
}
