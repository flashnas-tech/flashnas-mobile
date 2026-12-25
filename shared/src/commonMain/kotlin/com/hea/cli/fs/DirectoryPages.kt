package com.hea.cli.fs

/** A directory query's loaded pages. Cache and online emissions replace the same page. */
data class DirectoryPages(
    private val pages: Map<Int, List<FsNode>> = emptyMap(),
    val completedPage: Int = 0,
    val hasMore: Boolean = false,
) {
    val entries: List<FsNode> = pages.entries.sortedBy { it.key }.flatMap { it.value }.distinctBy { it.path }

    fun replace(page: Int, entries: List<FsNode>, hasMore: Boolean, complete: Boolean): DirectoryPages {
        require(page in 1..completedPage + 1)
        return copy(pages = pages + (page to entries),
            completedPage = if (complete) page else completedPage,
            hasMore = if (complete) hasMore else this.hasMore)
    }
}

/** Build a fresh window in isolation. A failed later page must not expose a mixed old/new list. */
suspend fun refreshDirectoryPages(
    loadedPages: Int,
    fetch: suspend (Int) -> FsResult<FsDirectory>,
): FsResult<DirectoryPages> {
    var pages = DirectoryPages()
    for(page in 1..loadedPages.coerceAtLeast(1)) {
        when(val result = fetch(page)) {
            is FsResult.Failure -> return result
            is FsResult.Success -> {
                val directory = result.value
                pages = pages.replace(page, directory.entries, directory.hasMore, complete = true)
                if(!directory.hasMore) break
            }
        }
    }
    return FsResult.Success(pages)
}
