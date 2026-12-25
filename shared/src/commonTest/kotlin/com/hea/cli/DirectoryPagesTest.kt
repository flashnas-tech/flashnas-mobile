package com.hea.cli

import com.hea.cli.fs.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class DirectoryPagesTest {
    private fun node(name: String, size: Long = 1) = FsNode(name, null, name,
        AccessPath("/spaces/u/files/$name"), FsNodeKind.FILE, sizeBytes = size)

    @Test fun refreshRebuildsVisitedPagesAndStopsWhenDirectoryShrinks() = runTest {
        val fetched = mutableListOf<Int>()
        val result = refreshDirectoryPages(5) { page ->
            fetched += page
            FsResult.Success(FsDirectory(AccessPath("/spaces/u/files"), listOf(node("new$page")), page, page < 2))
        }
        assertEquals(listOf(1, 2), fetched)
        val pages = assertIs<FsResult.Success<DirectoryPages>>(result).value
        assertEquals(listOf("new1", "new2"), pages.entries.map { it.name })
        assertFalse(pages.hasMore)
    }

    @Test fun refreshLaterPageFailureDoesNotPublishPartialSuccess() = runTest {
        val failure = FsError.RemoteFailure("network_failed")
        val result = refreshDirectoryPages(3) { page ->
            if(page == 2) FsResult.Failure(failure)
            else FsResult.Success(FsDirectory(AccessPath("/spaces/u/files"), listOf(node("new")), page, true))
        }
        assertEquals(FsResult.Failure(failure), result)
    }

    @Test fun onlinePageReplacesCachedEntriesIncludingDeletionsAndChangedMetadata() {
        val first = DirectoryPages().replace(1, listOf(node("first")), true, true)
        val cached = first.replace(2, listOf(node("deleted"), node("changed", 1)), true, false)
        val online = cached.replace(2, listOf(node("changed", 9), node("new")), false, true)
        assertEquals(listOf("first", "changed", "new"), online.entries.map { it.name })
        assertEquals(9, online.entries[1].sizeBytes)
        assertEquals(2, online.completedPage)
        assertFalse(online.hasMore)
    }

    @Test fun failedRefreshDoesNotSkipTheUnfinishedPageOnRetry() {
        val first = DirectoryPages().replace(1, listOf(node("first")), true, true)
        val cacheThenNetworkFailure = first.replace(2, listOf(node("cached")), false, false)
        assertEquals(1, cacheThenNetworkFailure.completedPage)
        assertTrue(cacheThenNetworkFailure.hasMore)
        val retry = cacheThenNetworkFailure.replace(cacheThenNetworkFailure.completedPage + 1,
            listOf(node("fresh")), true, true)
        assertEquals(listOf("first", "fresh"), retry.entries.map { it.name })
        assertEquals(2, retry.completedPage)
    }

    @Test fun overlappingPagesHaveStableUniqueItemsAndEmptyLastPageCompletes() {
        val pages = DirectoryPages().replace(1, listOf(node("a"), node("b")), true, true)
            .replace(2, listOf(node("b"), node("c")), true, true)
            .replace(3, emptyList(), false, true)
        assertEquals(listOf("a", "b", "c"), pages.entries.map { it.name })
        assertFalse(pages.hasMore)
        assertFailsWith<IllegalArgumentException> { DirectoryPages().replace(2, emptyList(), false, true) }
    }
}
