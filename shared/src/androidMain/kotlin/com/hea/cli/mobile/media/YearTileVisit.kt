package com.hea.cli.mobile.media

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.client.MicroThumbnailKey
import com.hea.cli.mobile.storage.MicroThumbnailStore.Digest
import java.lang.ref.WeakReference

/** Only confirmed, versioned identities from this visit. No paths, references to evicted
 * windows, authorization to select an item or mechanism to fetch a neighbouring page. */
internal class YearTileVisit(
    private val scope: AccountScope, private val windowSize: Int, private val total: Int,
    maxBytes: Int = (Runtime.getRuntime().maxMemory() / 80).coerceIn(256 * 1024L, 2 * 1024 * 1024L).toInt(),
) {
    private class Page(window: List<FsNode>, val ids: ByteArray) {
        val source = WeakReference(window)
    }
    init { require(windowSize > 0 && total >= 0 && maxBytes >= 0) }
    private val limit = (maxBytes / WIDTH) / windowSize
    private val pages = LinkedHashMap<Int, Page>(16, .75f, true)
    @Volatile var revision = 0L
        private set

    fun learn(page: Int, window: List<FsNode>) {
        if (limit == 0 || total == 0 || page < 0 || page > (total - 1) / windowSize) return
        if (window.size != minOf(windowSize, total - page * windowSize)) return
        val observed = revision
        val before = synchronized(this) { pages[page] }
        if (before?.source?.get() === window) return
        val ids = ByteArray(window.size * WIDTH)
        for ((index, node) in window.withIndex()) {
            val identity = MicroThumbnailKey.from(node).identity(scope) ?: continue
            Digest.of(identity).bytes.copyInto(ids, index * WIDTH)
        }
        synchronized(this) {
            if (revision != observed || pages[page] !== before) return
            if (before != null && !before.ids.contentEquals(ids)) {
                revision++
                pages.clear()
            }
            pages[page] = Page(window, ids)
            if (pages.size > limit) pages.remove(pages.keys.first())
        }
    }

    fun ids(first: Int, count: Int): List<Digest?> {
        var page = -1
        var data: ByteArray? = null
        return List(count) { offset ->
            val rank = first + offset
            if (rank !in 0 until total) return@List null
            if (rank / windowSize != page) {
                page = rank / windowSize
                data = synchronized(this) { pages[page]?.ids }
            }
            val bytes = data ?: return@List null
            val start = rank % windowSize * WIDTH
            if ((start until start + WIDTH).all { bytes[it] == 0.toByte() }) null
            else Digest(bytes.copyOfRange(start, start + WIDTH))
        }
    }

    private companion object { const val WIDTH = 32 }
}
