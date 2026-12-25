package com.hea.cli.mobile.client

import kotlinx.serialization.json.*

internal const val NAS_LINK = "flashnas://connect/"
internal const val NAS_WEB_LINK = "https://flashnas.tech/connect/#"
fun isNasConnectionLink(raw: String) = raw.startsWith(NAS_LINK) || raw.startsWith(NAS_WEB_LINK)

internal fun parseConnectionLink(raw: String): JsonObject {
    if (!isNasConnectionLink(raw) || raw.length > 32_768) fail("invalid_qr")
    return try {
        val prefix = if (raw.startsWith(NAS_LINK)) NAS_LINK else NAS_WEB_LINK
        CompactConnectionCard.decode(raw.substring(prefix.length))
    } catch (_: Exception) { fail("invalid_qr") }
}

internal fun cardEndpoints(card: JsonObject, expected: String, normalize: (String, Boolean) -> String): List<ClientEndpoint> {
    if (card.number("schemaVersion") != 1L || card.text("deviceId") != expected) fail("identity_mismatch")
    return card.rows("endpoints").map { row ->
        if (row.text("source").isBlank()) fail("invalid_response")
        val lan = when (row.text("networkScope")) { "lan" -> true; "public" -> false; else -> fail("invalid_response") }
        val path = when (row.text("routeKind")) {
            "direct" -> com.hea.cli.protocol.common.ConnectionPath.DIRECT
            "unknown" -> com.hea.cli.protocol.common.ConnectionPath.UNKNOWN
            "relay" -> com.hea.cli.protocol.common.ConnectionPath.RELAY
            else -> fail("invalid_response")
        }
        ClientEndpoint(normalize(row.text("url"), lan), lan, expected, path)
    }.distinct()
}

internal fun importedServer(raw: String, normalize: (String, Boolean) -> String, attempt: String): DiscoveredServer {
    val card = parseConnectionLink(raw)
    val id = card.text("deviceId")
    val native = card["tailcat"]?.jsonObject?.let { DiscoveredTailcatConnection(id, false, decodeTailcatMaterial(it), fromImportedCard = true) }
    return DiscoveredServer(id, cardEndpoints(card, id, normalize), native, attempt)
}

/** One complete explicit export. The private link is never part of diagnostic rendering. */
class NasSharePreview internal constructor(
    val serverName: String, val addresses: List<String>, val hasTailcat: Boolean,
    val observedAt: Long, private val link: String,
) {
    fun linkForExport(): String = if (link.startsWith(NAS_LINK)) NAS_WEB_LINK + link.removePrefix(NAS_LINK) else link
    override fun toString(): String = "NasSharePreview([redacted])"
}

internal class NasConnectionShare {
    private var owner: String? = null
    private var snapshot: NasSharePreview? = null
    private val mutex = kotlinx.coroutines.sync.Mutex()
    fun clear() { owner = null; snapshot = null }
    fun previous(session: String): NasSharePreview? = snapshot.takeIf { owner == session }

    suspend fun refresh(session: String, expected: String, fetch: suspend () -> String,
        normalize: (String, Boolean) -> String, now: () -> Long, checkCurrent: suspend () -> Unit,
        rememberPublic: suspend (JsonObject) -> JsonObject = { it }): NasSharePreview {
        mutex.lock()
        try {
            checkCurrent()
            val link = fetch()
            val card = parseConnectionLink(link)
            val endpoints = cardEndpoints(card, expected, normalize)
            val native = card["tailcat"]?.let { decodeTailcatMaterial(it.jsonObject) }
            if (endpoints.isEmpty() && native == null) fail("no_candidates")
            val saved = rememberPublic(card)
            if (saved.number("revision") != card.number("revision")) fail("stale_connection_card")
            val savedEndpoints = cardEndpoints(saved, expected, normalize)
            val result = NasSharePreview(saved.text("name"), savedEndpoints.map { it.address }, native != null, now(), link)
            checkCurrent()
            owner = session
            snapshot = result
            return result
        } catch (e: ClientException) {
            if (owner == session && e.code in setOf("identity_mismatch", "authentication_required",
                    "unauthenticated", "permission_denied", "session_closed", "http_401", "http_403")) clear()
            throw e
        } finally { mutex.unlock() }
    }
}

class NasShareResult(val preview: NasSharePreview, val stale: Boolean)

/** Keeps the unmodified link out of the editable server-name field and saved UI state. */
class NasConnectionImport internal constructor(val deviceId: String, val name: String, internal val raw: String) {
    override fun toString() = "NasConnectionImport([redacted])"
}
/** All FlashNAS import surfaces accept only a complete, locally decoded connection card. */
object NasConnectionLinks {
    @Throws(Exception::class)
    fun parse(text: String): ClientAccessFields {
        if (text.length > 32_768) fail("invalid_qr")
        return readImportedFields(text.trim())
    }
}

internal fun readImportedFields(raw: String): ClientAccessFields {
    val card = parseConnectionLink(raw)
    if (card.rows("endpoints").isEmpty() && card["tailcat"] == null) fail("invalid_qr")
    val name = card.text("name").ifBlank { fail("invalid_qr") }
    return ClientAccessFields(name, "", "", "", "", NasConnectionImport(card.text("deviceId"), name, raw))
}
internal fun FeedbackPlatform.usesLocalNasDiscovery(): Boolean =
    material().takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it).jsonObject.text("product") } == "flashnas"

class NasAddresses(
    val urls: List<String>, val manual: List<String>, val revision: Long,
    val lanUrls: List<String>, val publicUrls: List<String>,
)

internal fun manualAddresses(card: JsonObject): List<String> =
    card["manualAddresses"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

/** Saved addresses are independent of the active route and of how an entry was added. */
internal fun addressDetails(card: JsonObject): NasAddresses {
    val scopes = linkedMapOf<String, String>()
    for (entry in card.rows("endpoints")) {
        val url = entry.text("url").ifBlank { fail("invalid_response") }
        val scope = entry.text("networkScope")
        if (scope != "lan" && scope != "public") fail("invalid_response")
        if (scopes.put(url, scope)?.let { it != scope } == true) fail("invalid_response")
    }
    return NasAddresses(
        scopes.keys.toList(),
        manualAddresses(card),
        card.number("revision") ?: fail("invalid_response"),
        scopes.filterValues { it == "lan" }.keys.toList(),
        scopes.filterValues { it == "public" }.keys.toList(),
    )
}
