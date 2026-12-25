package com.hea.cli.protocol.filecenter

import com.hea.cli.protocol.common.Page
import com.hea.cli.protocol.common.PageRequest

enum class SearchScope { FILES, DOCUMENTS, PHOTOS, ALBUMS }

data class SearchQuery(
    val term: String,
    val scopes: Set<SearchScope> = SearchScope.entries.toSet(),
    val publicSpace: Boolean = false,
    val page: PageRequest = PageRequest(),
)

data class DocumentHit(val file: FileEntry, val snippet: String? = null)

data class SearchResult(
    val files: Page<FileEntry>? = null,
    val documents: Page<DocumentHit>? = null,
    val photos: Page<MediaItem>? = null,
    val albums: Page<Album>? = null,
)

data class MediaSearchQuery(
    val albumId: String,
    val term: String,
    val page: PageRequest = PageRequest(),
)
