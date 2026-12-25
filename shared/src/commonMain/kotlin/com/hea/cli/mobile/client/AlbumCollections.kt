package com.hea.cli.mobile.client

import com.hea.cli.fs.FsNode
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

data class ClientCollectionRef(val id: String, val name: String)
data class ClientCollectionCover(val spaceId: String, val itemId: String)
data class ClientCollection(
    val id: String,
    val name: String,
    val revision: Long,
    val albumIds: List<String>,
    val iconOnly: Boolean = false,
    val cover: ClientCollectionCover? = null,
    val covers: List<FsNode> = emptyList(),
) {
    fun edit() = CollectionDraft(id, revision, name, albumIds, iconOnly, cover)
}

data class ClientLibrary(
    val collections: List<ClientCollection>,
    val items: List<ClientAlbum>,
    val page: Int,
    val hasMore: Boolean,
    val supported: Boolean = true,
)

/** Keep one UUID for a new draft. Updates are full ordered replacements guarded by revision. */
data class CollectionDraft(
    val id: String, val revision: Long, val name: String, val albumIds: List<String>,
    val iconOnly: Boolean, val cover: ClientCollectionCover?,
) {
    fun renamed(value: String) = copy(name = value)
    fun toggle(albumId: String): CollectionDraft {
        val selected = albumId in albumIds
        return copy(albumIds = if (selected) albumIds - albumId else albumIds + albumId)
    }
    fun move(albumId: String, delta: Int): CollectionDraft {
        val from = albumIds.indexOf(albumId)
        val to = from + delta
        if (from < 0 || to !in albumIds.indices) return this
        return copy(albumIds = albumIds.toMutableList().apply { add(to, removeAt(from)) })
    }
    fun automatic() = copy(iconOnly = false, cover = null)
    fun icon() = copy(iconOnly = true, cover = null)
    fun select(file: FsNode) = selectReference(file.path.value, file.id)
    fun selectReference(path: String, itemId: String) = copy(iconOnly = false, cover = ClientCollectionCover(
        ServerContract.target(path).text("spaceId"), itemId))
    fun ordered(albums: List<ClientAlbum>): List<ClientAlbum> {
        val byId = albums.associateBy { it.id }
        val selected = albumIds.toSet()
        return albumIds.mapNotNull { byId[it] } + albums.filterNot { it.id in selected }
    }
    internal fun parameters() = fields(
        "collectionId" to id, "revision" to revision, "name" to name.trim().also { if (it.isEmpty()) fail("invalid_params") },
        "albumIds" to JsonArray(albumIds.map(::JsonPrimitive)), "iconOnly" to iconOnly,
        "cover" to cover?.let { fields("spaceId" to it.spaceId, "itemId" to it.itemId) })
}

object AlbumCollections {
    fun create(): CollectionDraft = CollectionDraft(Uuid.random().toString(), 0, "", emptyList(), false, null)
}

internal fun decodeCollection(row: JsonObject): ClientCollection {
    val ids = (row["albumIds"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: fail("invalid_response")
    val id = row.text("collectionId")
    val name = row.text("name")
    val revision = row.number("revision") ?: fail("invalid_response")
    if (id.isBlank() || name.isBlank() || revision <= 0 || ids.any { it.isBlank() } || ids.toSet().size != ids.size)
        fail("invalid_response")
    val cover = (row["cover"] as? JsonObject)?.let { ClientCollectionCover(it.text("spaceId"), it.text("itemId")) }
    val files = if ("coverFiles" in row) row.rows("coverFiles").map(::decodeServerNode).distinctBy { it.id }.take(4) else emptyList()
    return ClientCollection(id, name, revision, ids, row.flag("iconOnly"), cover, files)
}

internal fun decodeLibrary(row: JsonObject, page: Int): ClientLibrary {
    val albums = row.rows("albums").map(::decodeClientAlbum)
    val more = ServerContract.more(row)
    if (albums.any { it.id.isBlank() } || (more && albums.isEmpty())) fail("invalid_response")
    return ClientLibrary(row.rows("collections").map(::decodeCollection), albums, page, more)
}
