package com.hea.cli.mobile.miniapp

import com.hea.cli.mobile.client.uniqueObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.io.encoding.Base64

/** Supplied only by a native host implementing the NAS single-use envelope. */
fun interface CloudflareTokenSealer {
    suspend fun seal(challenge: JsonObject, token: String, autoStart: Boolean): JsonObject
}

internal object ManagedCloudflare {
    private val originPattern = Regex("http://127[.]0[.]0[.]1:([1-9][0-9]{0,4})")
    private val label = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
    private val account = Regex("[a-zA-Z0-9]+")
    private val uuid = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

    fun validOrigin(value: String): Boolean =
        (originPattern.matchEntire(value)?.groupValues?.get(1)?.toInt() ?: 0) in 1..65535

    fun validPublicUrl(value: String): Boolean {
        if (!value.startsWith("https://")) return false
        val host = value.removePrefix("https://").removeSuffix("/")
        return host.length <= 253 && '.' in host && host.split('.').all(label::matches) &&
            host.substringAfterLast('.').any { it.isLetter() }
    }

    // Parse in memory only. Decoder and parser exceptions may include input, so
    // never propagate them to the mini-app or include their messages in diagnostics.
    fun validToken(token: String): Boolean {
        if (token.length !in 1..16384 || token.length % 4 != 0 || token.any { it.isWhitespace() }) return false
        return try {
            val bytes = Base64.decode(token)
            val row = try {
                if (Base64.encode(bytes) != token) return false
                uniqueObject(bytes.decodeToString(throwOnInvalidSequence = true))
            } finally { bytes.fill(0) }
            if (!row.keys.all { it in setOf("a", "t", "s", "e") }) return false
            fun string(key: String) = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (!account.matches(string("a") ?: return false) || ("e" in row && string("e") != "")) return false
            val id = string("t") ?: return false
            if (!uuid.matches(id) || id == "00000000-0000-0000-0000-000000000000") return false
            val secret = string("s") ?: return false
            val decoded = Base64.decode(secret)
            try { decoded.isNotEmpty() && Base64.encode(decoded) == secret } finally { decoded.fill(0) }
        } catch (_: Exception) { false }
    }
}
