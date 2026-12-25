package com.hea.cli.mobile.client

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.fs.FsNode
import kotlinx.serialization.json.*

enum class ClientSearchScope(val wire: String) {
    FILES("files"), DOCUMENTS("documents"), ALBUMS("albums"), MEDIA("media"),
    FAVORITES("favorites"), WATCHED_DIRECTORIES("watchedDirectories"), OPERATIONS("operations"), TRANSFERS("transfers");
    companion object {
        val content = listOf(FILES, DOCUMENTS, ALBUMS, MEDIA)
        fun parse(value: String) = entries.firstOrNull { it.wire == value } ?: fail("invalid_request")
    }
}
data class ClientSearchHit(val kind: String, val file: FsNode? = null, val album: ClientAlbum? = null,
    val excerpt: String? = null, val record: JsonObject? = null, val directory: String? = null)
data class ClientSearchPage(val items: List<ClientSearchHit>, val page: Int, val hasMore: Boolean)

/** One bounded page per business domain. "All" is composed as independent groups by the caller. */
class ServerSearch(private val transport: ServerAccountTransport, private val refreshTransport: ServerAccountTransport,
    private val local: LocalContentSearch? = null, private val offline: suspend () -> Boolean = { false }) {
    constructor(transport: ServerAccountTransport) : this(transport, transport)
    suspend fun query(text: String, scope: ClientSearchScope, page: Int = 1, perPage: Int = 30,
        directory: String? = null, albumId: String? = null, refresh: Boolean = false): ClientSearchPage {
        val term = text.trim()
        if (term.isEmpty() || term.encodeToByteArray().size > 512 || page < 1 || perPage !in 1..1000 ||
            directory != null && scope != ClientSearchScope.FILES || albumId != null && scope != ClientSearchScope.MEDIA)
            fail("invalid_request")
        val result = try { (if(refresh) refreshTransport else transport).call(ServerContract.SEARCH, buildJsonObject {
            put("text", term); put("scope", scope.wire); put("pagination", ServerContract.page(page, perPage))
            directory?.let { put("directory", ServerContract.target(it)) }
            albumId?.let { put("albumId", it) }
        }, ReplaySafety.READ_ONLY) } catch (error: ClientException) {
            if(!refresh && error.code == "not_cached" && directory == null && albumId == null && local != null && offline())
                return local.query(term, scope, page, perPage)
            throw error
        }
        return ClientSearchPage(result.rows("items").map { hit ->
            when (val kind = hit.text("kind")) {
                "file", "document" -> ClientSearchHit(kind, file = decodeServerNode(hit),
                    excerpt = if (kind == "document") hit.text("excerpt") else null)
                "album" -> hit.obj("album").let { album -> ClientSearchHit(kind, album = decodeClientAlbum(album)) }
                "operation" -> ClientSearchHit(kind, record = hit.obj("operation"))
                "transfer" -> ClientSearchHit(kind, record = hit.obj("transfer"))
                "watchedDirectory" -> ClientSearchHit(kind, directory = ServerContract.path(hit.obj("directory")))
                else -> fail("invalid_response")
            }
        }, page, ServerContract.more(result))
    }
}
