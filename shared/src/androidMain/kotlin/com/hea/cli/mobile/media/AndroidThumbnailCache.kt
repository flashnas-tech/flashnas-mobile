package com.hea.cli.mobile.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.opengl.ETC1
import android.util.LruCache
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.storage.SharedRequests
import com.hea.cli.fs.FsError
import com.hea.cli.fs.FsNode
import com.hea.cli.mobile.app.AndroidAccountResources
import com.hea.cli.mobile.client.MicroThumbnailKey as Key
import com.hea.cli.mobile.client.AlbumTimeline
import com.hea.cli.mobile.storage.MicroThumbnailStore.Digest
import com.hea.cli.mobile.storage.AndroidFsLocalStore.LocalThumbnail
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.client.initialYearRange
import com.hea.cli.mobile.client.stageYearTiles
import com.hea.cli.mobile.client.yearTileBudget
import java.nio.ByteBuffer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

data class ThumbnailPixels(val bitmap: Bitmap?, val unavailable: Boolean = false)

/** Subscribe to at most two groups of the current row. One slow file cannot hold
 * the next group. Both use the same bounded account queue. Once the row leaves,
 * only work already admitted by that queue can continue. */
internal suspend fun readVisibleRuns(
    count: Int, runSize: Int?, read: suspend (start: Int, end: Int) -> Unit,
) {
    require(count in 0..90)
    if (count == 0) return
    if (runSize == null || count == 1) return read(0, count)
    require(runSize > 0)
    val step = minOf(count, runSize)
    coroutineScope {
        suspend fun alternate(first: Int) {
            var start = first
            while (start < count) {
                ensureActive()
                val end = minOf(start + step, count)
                read(start, end)
                start = end + step
            }
        }
        launch(start = CoroutineStart.UNDISPATCHED) { alternate(0) }
        alternate(step)
    }
}

/** A visible read can arrive after a nearby batch started waiting for the disk.
 * Yield the lock to it, then retry the same batch unless the viewport changed. */
internal suspend inline fun Mutex.readTileBatch(visible: StateFlow<Int>?, read: () -> Unit) {
    while (true) {
        if (visible != null && visible.value != 0) visible.first { it == 0 }
        withLock {
            if (visible == null || visible.value == 0) {
                read()
                return
            }
        }
    }
}

/** Display only. Re-check a confirmed member before reusing a held preview. */
class YearTilePreview internal constructor(
    private val scope: AccountScope, private val ids: List<Digest?>, private val images: List<Bitmap?>,
    private val valid: () -> Boolean,
) {
    fun image(index: Int): Bitmap? = if (valid()) images[index] else null
    fun matching(node: FsNode): Bitmap? {
        if (!valid()) return null
        val id = Key.from(node).identity(scope)?.let(Digest::of) ?: return null
        return images.getOrNull(ids.indexOf(id))
    }
}

/** One cache per verified account generation, including offline access. Fs owns all files. */
class AndroidThumbnailCache internal constructor(context: Context, private val account: AndroidAccountResources) {
    private val scope = account.session.account.scope
    private fun key(node: FsNode) = Key.from(node)
    private fun id(key: Key) = key.identity(scope)?.let(Digest::of)
    private data class Request(val key: Key, val localOnly: Boolean)
    private class Pixels<K : Any>(divisor: Int, minMiB: Int, maxMiB: Int) : LruCache<K, Bitmap>(
        (Runtime.getRuntime().maxMemory() / divisor).coerceIn(minMiB * 1048576L, maxMiB * 1048576L).toInt()
    ) {
        override fun sizeOf(key: K, value: Bitmap) = value.allocationByteCount
    }

    private data class Acquisition(val full: ThumbnailPixels?, val version: Long, val local: Bitmap? = null)
    private class Pending(val key: Key, val tile: Bitmap)
    private class Visit(val wall: AlbumTimeline, owner: AccountScope) {
        val index = YearTileVisit(owner, wall.windowSize, wall.total)
        var start = -1
        var direction = 0
        var aheadRows = 4
    }
    private inner class Generation(parent: CoroutineScope) {
        val version = account.caches.microVersion(account.session.account.scope)
        val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
        val requests = SharedRequests<Request, Acquisition>(
            CoroutineScope(scope.coroutineContext + Dispatchers.IO), reuseWorkers = true,
        )
        val full = Pixels<Key>(8, 8, 32)
        val small = Pixels<Digest>(16, 6, 12)
        private val edge = object : LruCache<Digest, Bitmap>(4 * 90 * Key.EDGE * Key.EDGE * 4) {
            override fun sizeOf(key: Digest, value: Bitmap) = value.allocationByteCount
        }
        private val ordinary = full.maxSize()
        private val minimum = small.maxSize()
        private val combined = ordinary + minimum
        private var edgeBytes = 0
        private var largestViewport = 0
        private var bytesPerTile = Key.EDGE * Key.EDGE * 2
        @Volatile var active: Visit? = null
        @Synchronized fun visit(wall: AlbumTimeline): Visit {
            active?.takeIf { it.wall === wall }?.let { return it }
            return Visit(wall, this@AndroidThumbnailCache.scope).also { active = it }
        }

        @Synchronized fun clearEdge() { active = null; edge.evictAll() }
        // Reading ahead may use spare space, but must not displace a visible tile.
        // Promote on consumption, otherwise the next look-ahead can evict a just-drawn row.
        fun peek(id: Digest): Bitmap? = small.get(id) ?: synchronized(this) {
            small.get(id) ?: edge.remove(id)?.also { store(id, it) }
        }

        fun lookup(id: Digest, warming: Boolean) = if (warming) small.get(id) ?: edge.get(id) else peek(id)
        fun tiny(key: Key) = id(key)?.let(::peek)

        @Synchronized fun reserve(visible: Int) {
            if (visible <= largestViewport) return
            largestViewport = visible
            if (edgeBytes == 0) {
                edgeBytes = minOf(edge.maxSize(), ordinary - 6 * 1048576)
                edge.resize(edgeBytes)
                full.resize(ordinary - edgeBytes)
            }
            rebalance()
        }

        private fun rebalance() {
            val target = yearTileBudget(largestViewport, bytesPerTile, minimum, combined - edgeBytes - maxOf(6 * 1048576, ordinary / 2))
            if (target <= small.maxSize()) return
            full.resize(combined - target - edgeBytes)
            small.resize(target)
        }

        val disk = Dispatchers.IO.limitedParallelism(2)
        val localRows = Dispatchers.IO.limitedParallelism(3)
        val fileIndex = SharedRequests<List<Key>, Map<Key, LocalThumbnail>>(scope, capacity = 6)
        val visibleReads = MutableStateFlow(0)
        val batch = Mutex()

        // Bound both work and retained pixels. Never hold the file lock during compression.
        private val pending = Channel<Pending>(192)
        private val underPressure = java.util.concurrent.atomic.AtomicBoolean()
        private val writer = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            for (first in pending) {
                ensureCurrent(this@Generation)
                val work = ArrayList<Pending>(12)
                work.add(first)
                while (work.size < 12) work.add(pending.tryReceive().getOrNull() ?: break)
                try {
                    val allowance = if (underPressure.getAndSet(false)) account.localFiles.rawMicroAllowance() else 0
                    val packed = work.mapIndexed { i, item -> item.key to pack(item.tile, i < allowance) }
                    account.localFiles.writeMicro(packed, version) { valid(this@Generation) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A temporary cache failure must not discard resident tiles or stop later writes.
                    ensureCurrent(this@Generation)
                }
                yield()
            }
        }.also { job ->
            job.invokeOnCompletion { pending.cancel(CancellationException("image_cache_retired")) }
        }

        suspend fun save(key: Key, tile: Bitmap) {
            writer.start()
            val entry = Pending(key, tile)
            if (!pending.trySend(entry).isSuccess) {
                underPressure.set(true)
                pending.send(entry)
            }
        }

        // Use already decoded pixels only. A busy writer always gives way to a normal grid cell.
        fun offer(key: Key, bitmap: Bitmap) {
            val id = id(key) ?: return
            if (lookup(id, warming = true) != null || !valid(this)) return
            val tile = crop(bitmap)
            writer.start()
            if (pending.trySend(Pending(key, tile)).isSuccess) store(id, tile)
        }

        // The look-ahead shares the existing budget. Never evict visible pixels to warm a row.
        @Synchronized fun store(id: Digest, tile: Bitmap, warming: Boolean = false) {
            if (warming) {
                if (tile.allocationByteCount > small.maxSize() - small.size()) {
                    edge.put(id, tile)
                    return
                }
            } else if (tile.allocationByteCount > bytesPerTile) {
                bytesPerTile = tile.allocationByteCount
                rebalance()
            }
            small.put(id, tile)
        }
    }

    internal fun peekEdge(wall: AlbumTimeline, first: Int, count: Int, authorized: () -> Boolean): YearTilePreview? {
        val current = generation
        val visit = current.active ?: return null
        val revision = visit.index.revision
        fun available() = visit.wall === wall && current.active === visit && visit.index.revision == revision && valid(current) && authorized()
        if (!available()) return null
        val ids = visit.index.ids(first, count)
        val images = ids.map { it?.let(current::peek) }
        if (images.none { it != null } || !available()) return null
        return YearTilePreview(scope, ids, images, ::available)
    }

    @Volatile private var generation = Generation(account.lifetime)
    private val decoder = AndroidFileImages(context)
    private val logger = Logger("mobile.images", account.logs)

    @Synchronized fun invalidate() {
        val previous = generation
        generation = Generation(account.lifetime)
        previous.scope.cancel()
        previous.clearEdge()
        previous.full.evictAll()
        previous.small.evictAll()
    }

    fun trim(dropAll: Boolean) {
        val current = generation
        current.clearEdge()
        for (cache in listOf(current.full, current.small)) {
            if (dropAll) cache.evictAll() else cache.trimToSize(cache.maxSize() / 2)
        }
    }

    fun peek(node: FsNode, tiny: Boolean): Bitmap? {
        val current = generation
        val identity = key(node)
        if (!identity.versioned) return null
        if (!valid(current)) return null
        return if (tiny) current.tiny(identity) else current.full.get(identity)
    }

    private fun valid(current: Generation) = generation === current && current.scope.isActive &&
        account.caches.currentMicroVersion(scope, current.version)

    private fun currentGeneration(): Generation {
        val previous = generation
        if (!account.caches.currentMicroVersion(scope, previous.version)) synchronized(this) {
            if (generation === previous) invalidate()
        }
        return generation
    }

    /** Phase one never joins the three remote workers. Return the row in input order, holes included. */
    suspend fun localTiles(nodes: List<FsNode?>, visible: IntRange = nodes.indices): List<Bitmap?> {
        val current = currentGeneration()
        current.visibleReads.update { it + 1 }
        return try {
            readIds(current, nodes.map { it?.let(::key)?.let(::id) }, visible)
        } finally {
            current.visibleReads.update { it - 1 }
        }
    }

    suspend fun visibleSources(
        nodes: List<FsNode>, priorities: List<Int>, runSize: Int?, deliver: suspend (Int, List<Bitmap?>) -> Unit,
    ) {
        if (nodes.isEmpty() || nodes.size > 90 || android.os.Build.VERSION.SDK_INT < 28) return
        require(priorities.size == nodes.size && (runSize == null || runSize > 0))
        val ui = currentCoroutineContext().minusKey(Job)
        withContext(Dispatchers.Default) {
            val current = currentGeneration()
            val keys = nodes.map(::key)
            val files = current.fileIndex.awaitOrdered(keys, priorities.first()) {
                withContext(current.localRows) {
                    ensureCurrent(current)
                    val missing = keys.filter { it.versioned && current.tiny(it) == null && current.full.get(it) == null }
                    try {
                        account.localFiles.localThumbnails(missing, current.version)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        ensureCurrent(current)
                        emptyMap() // Missing or unavailable index. Use the ordinary Fs path.
                    }
                }
            }
            ensureCurrent(current)
            readVisibleRuns(keys.size, runSize.takeIf { files.isNotEmpty() }) { start, end ->
                val group = keys.subList(start, end)
                val ready = group.map { current.tiny(it) ?: current.full.get(it) }.toMutableList()
                val needed = group.indices.filter { ready[it] == null && group[it] in files }
                if (needed.isNotEmpty()) {
                    val batch = current.requests.awaitBatch(
                        needed.map { Request(group[it], false) }, needed.map { priorities[start + it] },
                    ) { request -> sample(current, request.key, files.getValue(request.key)) }
                    batch.forEachIndexed { j, pixels ->
                        val i = needed[j]
                        ready[i] = pixels.local ?: current.tiny(group[i]) ?: pixels.full?.bitmap
                    }
                }
                ensureCurrent(current)
                if (ready.any { it != null }) withContext(ui) {
                    ensureCurrent(current)
                    deliver(start, ready)
                }
            }
        }
    }

    private suspend fun sample(current: Generation, key: Key, file: LocalThumbnail): Acquisition {
        ensureCurrent(current)
        val id = checkNotNull(id(key))
        val cached = current.peek(id) ?: current.full.get(key)
        if (cached != null) return Acquisition(null, current.version, cached)
        val tile = file.read {
            val image = decoder.localTile(it)
            if (image.config == Bitmap.Config.RGB_565 || image.hasAlpha() && image.config == Bitmap.Config.ARGB_8888) image
            else crop(image)
        }
        ensureCurrent(current)
        if (tile != null) {
            current.store(id, tile)
            current.save(key, tile)
        }
        return Acquisition(null, current.version, tile)
    }

    private suspend fun readIds(
        current: Generation, keys: List<Digest?>, visible: IntRange, nearby: Visit? = null,
    ): List<Bitmap?> {
        val tiles = keys.mapIndexed { index, key -> key?.let { current.lookup(it, index !in visible) } }.toMutableList()
        val readDisk = nearby != null || !visible.isEmpty()
        if (readDisk && keys.indices.any { keys[it] != null && tiles[it] == null }) withContext(current.disk) {
            current.batch.readTileBatch(if (nearby == null) null else current.visibleReads) {
                ensureCurrent(current)
                if (nearby != null && nearby !== current.active) return@readTileBatch
                // The preceding visible/nearby batch may have satisfied overlapping requests.
                val needed = keys.mapIndexedNotNull { index, key ->
                    if (key == null || tiles[index] != null) return@mapIndexedNotNull null
                    tiles[index] = current.lookup(key, index !in visible)
                    key.takeIf { tiles[index] == null }
                }
                if (needed.isEmpty()) return@readTileBatch
                val stored = account.localFiles.readMicro(needed)
                // Finish an admitted, bounded batch even if the viewport moved during the
                // read. The next consumer can use it. Account or cache retirement always wins.
                if (!valid(current)) throw CancellationException("image_cache_changed")
                for ((index, key) in keys.withIndex()) {
                    if (key == null || tiles[index] != null) continue
                    tiles[index] = current.lookup(key, index !in visible) ?: stored[key]?.let(::unpack)?.also {
                        if (!valid(current)) throw CancellationException("image_cache_changed")
                        current.store(key, it, warming = index !in visible)
                    }
                }
            }
        }
        ensureCurrent(current)
        return tiles
    }

    /** Keep the ordinary grid on screen while a known hot viewport is restored. This never
     * asks Fs for content. Missing pixels are left to the ordinary visible-row subscribers. */
    suspend fun prepareYear(wall: AlbumTimeline, anchor: Int, columns: Int, rowPixels: Int,
                            headerPixels: Int, height: Int, anchorTop: Int?) {
        val bounds = wall.initialYearRange(anchor, columns, rowPixels, headerPixels, height, anchorTop)
        val current = currentGeneration()
        current.reserve(bounds.count())
        wall.stageYearTiles(anchor, bounds) { nodes ->
            ensureCurrent(current)
            localTiles(nodes).any { it != null }
        }
        ensureCurrent(current)
    }

    suspend fun warmNeighbors(wall: AlbumTimeline, first: Int, last: Int, columns: Int) {
        val current = currentGeneration()
        withContext(current.disk) {
            current.reserve(last - first + 1)
            if (columns !in 1..90 || first !in 0 until wall.total || last !in first until wall.total) return@withContext
            ensureCurrent(current)
            val visit = current.visit(wall)
            val windows = wall.cachedWindows()
            for (page in first / wall.windowSize..last / wall.windowSize) {
                windows[page]?.let { visit.index.learn(page, it) }
            }
            val previous = visit.start
            visit.start = first
            if (previous >= 0 && first != previous) {
                visit.direction = first.compareTo(previous)
                val rows = (kotlin.math.abs(first - previous) - 1) / columns + 1
                visit.aheadRows = (rows.coerceAtMost(3) * 3).coerceIn(4, 8)
            }
            // Metadata arriving for the same area does not reverse the scroll direction.
            val steps = visit.aheadRows
            val ahead = when (visit.direction) { 1 -> steps; -1 -> 0; else -> 2 }
            // Use only confirmed identities. Changing direction drops unstarted batches.
            // No call here can open an adjacent member page or fetch an ordinary image.
            // Let the nearest pair start before assembling farther batches.
            for (offset in 0 until steps step 2) {
                val batch = ArrayList<Digest?>(2 * columns)
                for (distance in offset until minOf(offset + 2, steps)) {
                    ensureCurrent(current)
                    if (visit !== current.active) return@withContext
                    val start = if (distance < ahead) last + 1 + distance * columns else first - (distance - ahead + 1) * columns
                    val lo = maxOf(start, 0)
                    val hi = minOf(start + columns, wall.total)
                    if (lo >= hi) continue
                    for (page in lo / wall.windowSize..(hi - 1) / wall.windowSize) {
                        windows[page]?.let { visit.index.learn(page, it) }
                    }
                    batch.addAll(visit.index.ids(lo, hi - lo))
                }
                if (visit !== current.active) break
                if (batch.isEmpty()) continue
                readIds(current, batch, IntRange.EMPTY, visit)
            }
        }
    }

    /** Called only for holes from a completed row lookup, or by individual month/accessible cells. */
    suspend fun image(node: FsNode, localOnly: Boolean, tiny: Boolean, rank: Int = Int.MAX_VALUE,
                      checkedLocal: Boolean = false): ThumbnailPixels {
        val current = currentGeneration()
        val key = key(node)
        val hit = if (!key.versioned) null else if (tiny) current.tiny(key) else current.full.get(key)
        if (hit != null) return ThumbnailPixels(hit)
        if (tiny && !checkedLocal) {
            localTiles(listOf(node)).single()?.let { return ThumbnailPixels(it) }
            ensureCurrent(current)
        }
        // The owner, not the view, completes the crop and write after an accepted load goes off screen.
        var acquired: Acquisition
        do {
            acquired = current.requests.awaitOrdered(Request(key, localOnly), rank) {
                ensureCurrent(current)
                val version = current.version
                val full = (if (key.versioned) current.full.get(key) else null)?.let { ThumbnailPixels(it) } ?: read(node, localOnly)
                ensureCurrent(current)
                full.bitmap?.let { bitmap ->
                    if (key.versioned && !tiny) {
                        current.full.put(key, bitmap)
                        if (!localOnly) current.offer(key, bitmap)
                    } else if (key.versioned) makeTile(current, key, bitmap, version, localOnly)
                }
                Acquisition(full, version)
            }
            ensureCurrent(current)
            if (tiny && acquired.local != null) return ThumbnailPixels(acquired.local)
            // A grid photo needs a full-size thumbnail if it joined a sampled local read.
            // The completed item has left the queue; other full readers join the same retry.
        } while (acquired.full == null)
        val result = checkNotNull(acquired.full)
        if (!account.caches.currentMicroVersion(scope, acquired.version)) return ThumbnailPixels(null)
        if (result.bitmap == null) return result
        if (!tiny) {
            // An ordinary cell may have joined a tiny acquisition.
            if (key.versioned) current.full.put(key, result.bitmap)
            return result
        }
        if (!key.versioned) return ThumbnailPixels(withContext(current.disk) { crop(result.bitmap) })
        val small = current.tiny(key) ?: withContext(current.disk) {
            // A dense cell may instead have joined an ordinary acquisition.
            makeTile(current, key, result.bitmap, acquired.version, localOnly)
        }
        ensureCurrent(current)
        return ThumbnailPixels(small)
    }

    private suspend fun ensureCurrent(current: Generation) {
        currentCoroutineContext().ensureActive()
        if (!valid(current)) throw CancellationException("image_cache_changed")
    }

    private suspend fun makeTile(current: Generation, key: Key, bitmap: Bitmap, version: Long, localOnly: Boolean): Bitmap {
        current.tiny(key)?.let { return it }
        val tile = crop(bitmap)
        ensureCurrent(current)
        if (account.caches.currentMicroVersion(scope, version)) {
            current.store(checkNotNull(id(key)), tile)
            if (!localOnly && key.versioned) current.save(key, tile)
        }
        return tile
    }

    // Fixed-size opaque blocks fit more visits in the existing disk budget. Alpha, tiny
    // images and earlier raw records preserve their original format and platform stride.
    private val texture = ThreadLocal.withInitial {
        Pair(ByteBuffer.allocateDirect(Key.EDGE * Key.EDGE * 2).order(java.nio.ByteOrder.nativeOrder()),
            ByteBuffer.allocateDirect(ETC1.getEncodedDataSize(Key.EDGE, Key.EDGE)).order(java.nio.ByteOrder.nativeOrder()))
    }

    private fun pack(bitmap: Bitmap, raw: Boolean): ByteArray {
        if (!raw && bitmap.config == Bitmap.Config.RGB_565 && bitmap.width == Key.EDGE && bitmap.rowBytes == Key.EDGE * 2) {
            val (input, result) = texture.get()!!
            input.clear()
            result.clear()
            bitmap.copyPixelsToBuffer(input)
            input.rewind()
            ETC1.encodeImage(input, Key.EDGE, Key.EDGE, 2, bitmap.rowBytes, result)
            result.rewind()
            return ByteArray(2 + result.capacity()).also {
                it[0] = Key.EDGE.toByte()
                it[1] = 1
                result.get(it, 2, result.capacity())
            }
        }
        val buffer = ByteBuffer.allocate(2 + bitmap.byteCount)
        buffer.put(bitmap.width.toByte())
        buffer.put(if (bitmap.config == Bitmap.Config.RGB_565) 2.toByte() else 4.toByte())
        bitmap.copyPixelsToBuffer(buffer)
        return buffer.array()
    }

    private fun unpack(bytes: ByteArray): Bitmap? {
        if (bytes.size < 2) return null
        val side = bytes[0].toInt()
        val bpp = bytes[1].toInt()
        if (bpp == 1 && side == Key.EDGE && bytes.size == 2 + ETC1.getEncodedDataSize(side, side)) {
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.RGB_565)
            val (buffer, input) = texture.get()!!
            input.clear()
            buffer.clear()
            input.put(bytes, 2, bytes.size - 2)
            input.rewind()
            ETC1.decodeImage(input, buffer, side, side, 2, bitmap.rowBytes)
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
            return bitmap
        }
        if (side !in 1..Key.EDGE || bpp != 2 && bpp != 4) return null
        val config = if (bpp == 2) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        val bitmap = Bitmap.createBitmap(side, side, config)
        if (bytes.size != bitmap.byteCount + 2) return null
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(bytes, 2, bitmap.byteCount))
        return bitmap
    }

    private suspend fun read(node: FsNode, localOnly: Boolean): ThumbnailPixels {
        repeat(3) { attempt ->
            try {
                account.checkOpen()
                val bitmap = if (localOnly) decoder.cachedImage(account, node, thumbnailOnly = true)
                    else decoder.decode(account, node, thumbnail = true)
                return ThumbnailPixels(bitmap)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val reason = ((e as? ImageResourceException)?.failure as? FsError.RemoteFailure)?.reason
                val retryable = reason == "network_failed" || reason == "content_invalidated" || reason?.startsWith("http_5") == true
                logger.warn("thumbnail.load_failed", mapOf("type" to e.javaClass.simpleName,
                    "reason" to (reason?.takeIf { it in setOf("network_failed", "content_invalidated", "unauthenticated", "http_404", "http_500", "http_503") } ?: "other"),
                    "attempt" to attempt.toString()))
                if (reason == "http_404") return ThumbnailPixels(null, unavailable = true)
                if (localOnly || !retryable || attempt == 2) return ThumbnailPixels(null)
                delay(500L * (attempt + 1))
            }
        }
        return ThumbnailPixels(null)
    }

    private fun crop(full: Bitmap): Bitmap {
        val side = minOf(full.width, full.height)
        val x = (full.width - side) / 2
        val y = (full.height - side) / 2
        // Opaque year tiles need only two bytes per pixel. Keep alpha for transparent media.
        // A typical 8 MiB budget now covers over 2,600 distinct 40px photos.
        val edge = minOf(side, Key.EDGE)
        val format = if (full.hasAlpha()) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        return Bitmap.createBitmap(edge, edge, format).also { result ->
            Canvas(result).drawBitmap(full, Rect(x, y, x + side, y + side),
                Rect(0, 0, edge, edge), Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }
}
