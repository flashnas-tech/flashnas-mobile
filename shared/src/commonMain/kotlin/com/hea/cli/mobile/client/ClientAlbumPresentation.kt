package com.hea.cli.mobile.client

/** Grid density and date granularity change together, one step per pinch. */
object PhotoGridZoom {
    val month = -1
    val compact = 0
    val photos = 1
    val day = 2

    // Old saved grids used -2 for the discontinued year density.
    fun restored(level: Int): Int = level.coerceIn(month, day)

    fun afterPinch(level: Int, scale: Double): Int {
        val current = restored(level)
        return when {
            !scale.isFinite() || scale <= 0 -> current
            scale <= 0.8 -> (current - 1).coerceAtLeast(month)
            scale >= 1.25 -> (current + 1).coerceAtMost(day)
            else -> current
        }
    }

    /** Width is the grid's available dp on Android or points on iOS. */
    fun columns(level: Int, width: Int): Int = when (restored(level)) {
        month -> (width / 29).coerceIn(1, 48)
        compact -> if (width < 600) 7 else width / 56
        day -> if (width < 600) 2 else width / 200
        else -> if (width < 600) 3 else width / 140
    }
}

/** A complete, unfiltered member window can refresh a stale album summary without another query. */
object ClientAlbumPresentation {
    /** Resolve the directory itself, not its parent or the first member location. */
    fun uploadLocation(path: String?, catalog: ClientSpaceCatalog): ClientFileLocation? {
        val target = path?.let { SpacePaths.authorizedPath(it, catalog) } ?: return null
        return ClientFileLocation(target.kind, target.spaceName,
            SpacePaths.relativeDisplay(target.path).removePrefix("/").split('/').filter { it.isNotEmpty() },
            target.path, target.authorizedRoot)
    }

    fun totalCount(knownCount: Int, loadedCount: Int, unfiltered: Boolean, hasMore: Boolean): Int =
        if (unfiltered && !hasMore) loadedCount.coerceAtLeast(0) else knownCount
}

internal fun decodeClientAlbum(row: kotlinx.serialization.json.JsonObject): ClientAlbum = ClientAlbum(
    row.text("albumId"), row.text("name"), row.number("mediaCount")?.toInt() ?: -1,
    (row["coverFile"] as? kotlinx.serialization.json.JsonObject)?.let(::decodeServerNode),
    (row["uploadDirectory"] as? kotlinx.serialization.json.JsonObject)?.let(ServerContract::path),
    !row.containsKey("showInAll") || row.flag("showInAll"),
    if ("collections" in row) row.rows("collections").map {
        ClientCollectionRef(it.text("collectionId"), it.text("name"))
    } else emptyList())
