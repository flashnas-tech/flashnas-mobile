package com.hea.cli.mobile.client

import kotlin.io.encoding.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Wire format in docs/nas-connection-card.md. No network or account writes during decoding. */
internal object CompactConnectionCard {
    private const val VERSION = 2
    private const val DEFLATED = 1
    private const val HEX_DEVICE = 2
    private const val MAX_PUBLIC = 24 * 1024
    private val sources = listOf("lan", "manual", "zeronews", "ngrok", "cloudflare", "custom")
    private val routes = listOf("direct", "relay", "unknown")
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun decode(payload: String): JsonObject {
        require(payload.length in 1..32_700)
        val frame = base64.decode(payload)
        require(frame.size > 5 && base64.encode(frame) == payload)
        val end = frame.size - 4
        require(checksumMatches(frame, end))
        val input = Reader(frame, end)
        val flags = input.octet()
        require(flags ushr 4 == VERSION)
        val tailcat = when (val mode = (flags ushr 2) and 3) {
            0 -> null
            1, 2 -> input.channel(binary = mode == 2)
            else -> fail("invalid_qr")
        }
        val public = if (flags and DEFLATED != 0) {
            Reader(inflateConnectionCard(input.remaining(), MAX_PUBLIC))
        } else {
            require(input.left <= MAX_PUBLIC)
            input
        }
        val revision = public.positive().also { require(it > 0) }
        val id = if (flags and HEX_DEVICE != 0) public.bytes(16).toHexString() else public.text()
        requireIdentifier(id)
        val name = public.text().also { require(it.isNotBlank()) }
        val deviceName = public.text()
        val entries = buildList { while (public.left > 0) add(public.endpoint()) }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("deviceId", id)
            put("revision", revision)
            put("name", name)
            if (deviceName.isNotEmpty()) put("deviceName", deviceName)
            put("endpoints", JsonArray(entries))
            if (tailcat != null) put("tailcat", tailcat)
        }
    }

    // CRC only detects damaged transfers. The existing NAS identity check is still required.
    private fun checksumMatches(frame: ByteArray, end: Int): Boolean {
        var crc = -1
        for (index in 0 until end) {
            crc = crc xor (frame[index].toInt() and 255)
            repeat(8) { crc = (crc ushr 1) xor if (crc and 1 == 0) 0 else 0xedb88320.toInt() }
        }
        var stored = 0
        for (index in end until frame.size) stored = (stored shl 8) or (frame[index].toInt() and 255)
        return crc.inv() == stored
    }

    private class Reader(private val data: ByteArray, private val end: Int = data.size) {
        private var cursor = 0
        val left: Int get() = end - cursor

        fun octet(): Int {
            require(left > 0)
            return data[cursor++].toInt() and 255
        }

        private fun readPort() = (octet() shl 8) or octet()

        // At most 63 bits. Overlong encodings and integer wraparound are rejected.
        fun positive(): Long {
            var result = 0L
            for (shift in 0..56 step 7) {
                val b = octet()
                result = result or ((b and 127).toLong() shl shift)
                if (b < 128) {
                    require(shift == 0 || b != 0)
                    return result
                }
            }
            fail("invalid_qr")
        }

        fun bytes(count: Int): ByteArray {
            require(count in 0..left)
            val start = cursor
            cursor += count
            return data.copyOfRange(start, cursor)
        }

        fun remaining() = bytes(left)

        private fun blob(max: Int): ByteArray {
            val size = positive()
            require(size <= max && size <= left)
            return bytes(size.toInt())
        }

        fun text() = blob(MAX_PUBLIC).decodeToString(throwOnInvalidSequence = true)

        fun channel(binary: Boolean): JsonObject {
            val port = readPort()
            val sync = readPort()
            val material = blob(4096)
            require(material.isNotEmpty())
            val capability = if (binary) "tc" + base64.encode(material)
                else material.decodeToString(throwOnInvalidSequence = true)
            val result = buildJsonObject {
                put("schemaVersion", 1)
                put("provider", "tailcat")
                put("port", port)
                if (sync != 0) put("syncPort", sync)
                put("capability", capability)
            }
            decodeTailcatMaterial(result)
            return result
        }

        fun endpoint(): JsonObject {
            val marker = octet()
            val source = when (val code = marker and 7) {
                7 -> text().also { require(it.isNotBlank()) }
                else -> sources.getOrNull(code) ?: fail("invalid_qr")
            }
            val route = routes.getOrNull((marker ushr 3) and 3) ?: fail("invalid_qr")
            val scope = if (marker and 32 == 0) "lan" else "public"
            val address = when (marker ushr 6) {
                0 -> text()
                1 -> "https://${text()}/"
                2 -> {
                    val ip = "${octet()}.${octet()}.${octet()}.${octet()}"
                    val port = readPort().also { require(it > 0) }
                    "http://$ip:$port/"
                }
                else -> "http://${text()}/"
            }
            require(address.isNotBlank())
            return fields("url" to address, "networkScope" to scope, "routeKind" to route, "source" to source)
        }
    }
}

/** Decode one zlib stream into a fixed-size destination, rejecting trailing bytes. */
internal expect fun inflateConnectionCard(input: ByteArray, limit: Int): ByteArray
