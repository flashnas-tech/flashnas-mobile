package com.hea.cli

import com.hea.cli.common.routing.ReplaySafety
import com.hea.cli.mobile.client.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.*
import kotlin.test.*

class FlashNasPresentationTest {
    @Test fun yearTileBudgetTracksFoldAndActualPixelCostWithinTheOriginalLimit() {
        val mib = 1024 * 1024
        assertEquals(22, PhotoGridZoom.columns(-2, 644))
        assertEquals(22, PhotoGridZoom.columns(PhotoGridZoom.month, 644))
        assertEquals(12*mib, yearTileBudget(418, 3200, 12*mib, 24*mib))
        assertEquals(2*2107*3200, yearTileBudget(2107, 3200, 12*mib, 24*mib))
        assertEquals(24*mib, yearTileBudget(2107, 6400, 12*mib, 24*mib))
        assertEquals(20*mib, yearTileBudget(2107, 7680, 12*mib, 20*mib))
        assertEquals(24*mib, yearTileBudget(Int.MAX_VALUE, 6400, 12*mib, 24*mib))
    }

    @Test fun waitingPlaneIsLegibleWithAndWithoutColor() {
        fun luma(hex: String): Double {
            val rgb = hex.chunked(2).map { it.toInt(16) / 255.0 }
            return rgb[0] * .2126 + rgb[1] * .7152 + rgb[2] * .0722
        }
        for (dark in listOf(false, true)) for (mono in listOf(false, true)) {
            val palette = FlightPalette(dark, mono)
            val paper = luma(palette.color("FFFFFF", true))
            val rear = luma(palette.color("FDFBF1", true))
            val edge = luma(palette.color("D3B178", false))
            assertEquals("FFFFFF", palette.color("FFFFFF", false))
            assertTrue(paper - luma(palette.color("292739", false)) > .55)
            assertTrue(paper - rear > .25)
            assertTrue(if (dark) edge > .85 && rear > .5 else edge < .35 && rear < .45)
            assertTrue(if (dark) luma(palette.track) > .6 else luma(palette.track) < .45)
            if (mono) for (hex in listOf("FFFBEC", "FAFBF1", "E8907C", "A95F2D", "85B5CD", "D3B178", "292739")) {
                assertEquals(1, palette.color(hex, true).chunked(2).distinct().size)
            } else assertEquals("FFDE8D", palette.color("FFDE8D", true))
        }
    }

    @Test fun webDocumentsNeverDependOnTextPreviewOrGenericMime() {
        for (name in listOf("index.html", "test.HTM", "file.XHTML")) {
            assertTrue(ExternalDocument.isWebFile(name, "text/plain"))
            assertEquals(if (name.endsWith("XHTML")) "application/xhtml+xml" else "text/html",
                ExternalDocument.contentType(name, "application/octet-stream", "text/plain"))
        }
        assertTrue(ExternalDocument.isWebFile("index", "Text/HTML; charset=UTF-8"))
        assertFalse(ExternalDocument.isWebFile("html.txt", "text/plain"))
        assertEquals("application/pdf", ExternalDocument.contentType("book.pdf", null, "application/pdf"))
        assertEquals("application/octet-stream", ExternalDocument.contentType("book", null, null))
    }

    @Test fun receiptsDoNotReportProgressOrCancellationAsSuccess() {
        assertEquals("queued", DownloadFeedback.phase("RUNNING"))
        assertEquals("queued", DownloadFeedback.phase("WAITING_NETWORK"))
        assertEquals("saved", DownloadFeedback.phase("SUCCEEDED"))
        listOf("FAILED", "ORPHANED", "RECONCILIATION_REQUIRED").forEach {
            assertEquals("failed", DownloadFeedback.phase(it))
        }
        assertEquals("cancelled", DownloadFeedback.phase("CANCELLED"))
    }

    @Test fun openingGestureIsOneShotAndForgetsPausesAndPageChanges() {
        val gesture = OpeningGesture()
        repeat(4) { assertFalse(gesture.tap(it * 700L)) }
        assertTrue(gesture.tap(2800))
        assertFalse(gesture.tap(2900))
        repeat(4) { assertFalse(gesture.tap(3601L + it)) }
        gesture.reset()
        repeat(4) { assertFalse(gesture.tap(3800L + it)) }
        assertFalse(gesture.tap(2))
    }

    @Test fun signatureUsesTheDrawingPlayheadForBothPhrasesAndReplay() {
        assertEquals("Small on purpose. Fast by design.", BrandMotion.signature)
        for ((at, lead, finish) in listOf(Triple(0, 0.0, 0.0), Triple(1456, 0.0, 0.0),
            Triple(1554, 0.5, 0.0), Triple(1652, 1.0, 0.0), Triple(1750, 1.0, 0.5),
            Triple(1848, 1.0, 1.0), Triple(2800, 1.0, 1.0), Triple(0, 0.0, 0.0))) {
            assertEquals(lead, BrandMotion.leadOpacity(at / 2800.0), 1e-6)
            assertEquals(finish, BrandMotion.finishOpacity(at / 2800.0), 1e-6)
        }
        assertEquals(0.15625, BrandMotion.leadOpacity(0.5375), 1e-6)
        assertEquals(0.0, BrandMotion.finishOpacity(Double.NaN))
    }

    @Test fun onlyTheWaitingCharacterRotates() {
        assertEquals("push", BrandMotion.firstOpen)
        assertEquals(650, BrandMotion.delayMillis)
        var index = 0
        assertEquals(listOf("pip-glide", "dune-listen", "flint-radar", "pip-glide"),
            List(4) { BrandMotion.waiting(index).also { index = BrandMotion.next(index) } })
    }

    private fun bucket(date: String?, offset: Int, count: Int) =
        fields("date" to date, "offset" to offset, "count" to count)
    private val request = fields("albumId" to "one", "filter" to "photo", "timeZone" to "Asia/Shanghai")
    private val summary = fields("total" to 2000, "windowSize" to 192,
        "years" to JsonArray(listOf(bucket("2024", 0, 2000))),
        "months" to JsonArray(listOf(bucket("2024-12", 0, 500), bucket("2024-02", 500, 1500))),
        "days" to JsonArray(listOf(bucket("2024-12-01", 0, 500), bucket("2024-02-29", 500, 1500))),
        "cursors" to JsonArray(List(10) { fields("captured" to 1L, "itemId" to "id-${it*192+191}") }))
    private fun row(index: Int) = fields("file" to fields("itemId" to "id-$index", "kind" to "file",
        "name" to "$index.jpg", "location" to fields("spaceId" to "sp_home", "path" to "$index.jpg"),
        "times" to fields("modifiedAt" to 1)))

    @Test fun returningToTheSameAccountAndTabReusesSummaryAndWindows() = runTest {
        val account = AlbumTimelineCache(backgroundScope)
        val key = AlbumTimelineCache.Key("one", ClientMediaFilter.PHOTO, "Asia/Shanghai", "1")
        val calls = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val source = ServerAccountTransport { method, _, _ ->
            calls.add(method)
            if (method == "gallery.timeline") { started.complete(Unit); release.await(); summary }
            else fields("items" to JsonArray(List(192) { row(it) }))
        }
        val view = async { account.obtain(key, source) }
        started.await()
        view.cancelAndJoin()
        val returned = async { account.obtain(key, source) }
        release.complete(Unit)
        val wall = returned.await()
        val first = wall.window(0)
        assertSame(first, account.peek(key)?.cachedWindow(0))
        assertSame(wall, account.obtain(key, source))
        assertEquals(listOf("gallery.timeline", "gallery.mediaWindow"), calls)
        assertNull(account.peek(key.copy(zone = "UTC")))
        assertNull(account.peek(key.copy(filter = ClientMediaFilter.ALL)))
        assertNull(account.peek(key.copy(album = null)))
        assertNull(account.peek(key.copy(revision = "2")))
        assertNull(AlbumTimelineCache(backgroundScope).peek(key))
        account.clear()
        assertNull(account.peek(key))
        assertNotSame(wall, account.obtain(key, source))
    }

    @Test fun fiveFiltersKeepTheirOwnWindowsAndRepeatedSwitchesDoNotFetchAgain() = runTest {
        val cache = AlbumTimelineCache(backgroundScope)
        val k = AlbumTimelineCache.Key(null, ClientMediaFilter.ALL, "UTC", "7")
        val calls = mutableListOf<String>()
        val transport = ServerAccountTransport { method, _, _ ->
            calls += method
            if (method == "gallery.timeline") summary
            else fields("items" to JsonArray(List(192) { row(it) }))
        }
        val walls = ClientMediaFilter.entries.associateWith { filter ->
            cache.obtain(k.copy(filter = filter), transport).also { it.window(0) }
        }
        assertEquals(5, walls.values.toSet().size)
        repeat(3) {
            for ((filter, wall) in walls) {
                val key = k.copy(filter = filter)
                assertSame(wall, cache.peek(key))
                assertSame(wall.cachedWindow(0), cache.obtain(key, transport).window(0))
            }
        }
        assertEquals(5, calls.count { it == "gallery.timeline" })
        assertEquals(5, calls.count { it == "gallery.mediaWindow" })
        cache.obtain(k.copy(revision = "8"), transport)
        for (filter in walls.keys) assertNull(cache.peek(k.copy(filter = filter)))
    }

    @Test fun refreshKeepsPreviousWallUntilEveryVisiblePageArrives() = runTest {
        val cache = AlbumTimelineCache(backgroundScope)
        val key = AlbumTimelineCache.Key("one", ClientMediaFilter.VIDEO, "UTC", "1")
        val next = key.copy(revision = "2")
        val old = cache.obtain(key) { _, _, _ -> summary }
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val updated = async {
            cache.refresh(key, "2", 190..210) { method, args, _ ->
                if (method == "gallery.timeline") summary
                else {
                    val offset = if ("after" in args) 192 else 0
                    if (offset == 192) { started.complete(Unit); release.await() }
                    fields("items" to JsonArray(List(192) { row(it + offset) }))
                }
            }
        }
        started.await()
        assertSame(old, cache.peek(key))
        assertNull(cache.peek(next))
        release.complete(Unit)
        val wall = updated.await()
        assertSame(wall, cache.peek(next))
        assertEquals("id-191", wall.cachedWindow(0)?.last()?.id)
        assertEquals("id-192", wall.cachedWindow(1)?.first()?.id)
        assertNull(wall.cachedWindow(2))
        assertNull(cache.peek(key))
        assertFailsWith<IllegalStateException> {
            cache.refresh(next, "3", 0..5) { method, _, _ ->
                if (method == "gallery.timeline") summary else error("offline")
            }
        }
        assertSame(wall, cache.peek(next))
        assertNull(cache.peek(key.copy(revision = "3")))
    }

    @Test fun clearDuringRefreshDiscardsLateWindows() = runTest {
        val cache = AlbumTimelineCache(backgroundScope)
        val key = AlbumTimelineCache.Key(null, ClientMediaFilter.ALL, "UTC", "1")
        cache.obtain(key) { _, _, _ -> summary }
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val refresh = async {
            cache.refresh(key, "2", 1900..1921) { method, args, _ ->
                if (method == "gallery.timeline") summary else {
                    val offset = if (args.number("limit") == 80L) 1920 else 1728
                    started.complete(Unit)
                    release.await()
                    fields("items" to JsonArray(List(args.number("limit")!!.toInt()) { row(it + offset) }))
                }
            }
        }
        started.await()
        cache.clear()
        release.complete(Unit)
        assertFailsWith<CancellationException> { refresh.await() }
        assertNull(cache.peek(key))
        assertNull(cache.peek(key.copy(revision = "2")))
    }

    @Test fun oldSummaryCannotReplaceANewerScopeAndFailedRequestsCanRetry() = runTest {
        val cache = AlbumTimelineCache(backgroundScope)
        val key = AlbumTimelineCache.Key(null, ClientMediaFilter.ALL, "UTC", "1")
        val next = key.copy(revision = "2")
        val pending = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val stale = async { cache.obtain(key) { _, _, _ -> started.complete(Unit); pending.await(); summary } }
        started.await()
        assertFailsWith<IllegalStateException> { cache.obtain(next) { _, _, _ -> error("offline") } }
        val fresh = cache.obtain(next) { _, _, _ -> summary }
        pending.complete(Unit)
        assertNotSame(fresh, stale.await())
        assertSame(fresh, cache.peek(next))
        assertNull(cache.peek(key))
    }

    @Test fun timelineSeeksTheLastWindowAndCoalescesConcurrentCells() = runTest {
        var calls = 0
        val wall = AlbumTimeline.load({ method, params, replay ->
            assertEquals(ReplaySafety.READ_ONLY, replay)
            if (method == "gallery.timeline") {
                assertEquals(request, params)
                summary
            } else {
                assertEquals("gallery.mediaWindow", method)
                assertEquals(request, params["query"])
                assertEquals(summary.rows("cursors").last(), params["after"])
                assertEquals(80L, params.number("limit"))
                calls++
                yield()
                fields("items" to JsonArray(List(80) { row(it + 1920) }))
            }
        }, "one", ClientMediaFilter.PHOTO, "Asia/Shanghai", backgroundScope)
        assertEquals(2000, wall.jumpYears.single().count)
        assertEquals(500, wall.sections(PhotoGridZoom.month).first().count)
        assertEquals(13, PhotoGridZoom.columns(-2, 390))
        val end = assertNotNull(wall.position(191))
        val next = assertNotNull(end.adjacent(1))
        assertEquals(1, next.page)
        assertEquals(0, next.local)
        assertEquals(191, next.adjacent(-1)?.index)
        assertEquals(2000, next.total)
        assertNull(wall.position(0)?.adjacent(-1))
        assertNull(wall.position(1999)?.adjacent(1))
        assertNull(wall.position(2000))
        assertNull(wall.position(0)?.adjacent(2))
        val one = async { wall.window(10) }
        val two = async { wall.window(10) }
        assertEquals("id-1999", one.await().last().id)
        assertSame(one.await(), two.await())
        assertEquals(1, calls)
        assertFailsWith<ClientException> { wall.window(11) }
    }

    @Test fun leavingAWindowStillStoresItsResultWithoutBlockingANewPage() = runTest {
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        val wall = AlbumTimeline.decode(summary, request, ServerAccountTransport { _, params, _ ->
            val offset = if ("after" in params) 192 else 0
            calls.add(offset)
            if (offset == 0) { started.complete(Unit); release.await() }
            fields("items" to JsonArray(List(192) { row(offset + it) }))
        }, backgroundScope)
        val old = async { wall.window(0) }
        started.await()
        old.cancelAndJoin()
        assertEquals("id-192", wall.window(1).first().id)
        release.complete(Unit)
        yield()
        val cached = wall.window(0)
        assertSame(cached, wall.window(0))
        assertEquals(listOf(0, 192), calls)
    }

    @Test fun stageOnlyVisibleYearRowsAndRespectPartialYearsAndHeaders() = runTest {
        val wall = AlbumTimeline(2265, listOf(PhotoPeriod("2026", 0, 1330), PhotoPeriod("2025", 1330, 935)),
            emptyList(), emptyList(), 192, request, emptyList(), { _, _, _ -> error("No RPC for layout") }, backgroundScope)
        assertEquals(0..1329, wall.initialYearRange(0, 31, 35, 112, 1615))
        assertEquals(1302..1360, wall.initialYearRange(1320, 31, 35, 112, 148))
        assertEquals(1330..1360, wall.initialYearRange(1330, 31, 35, 112, 147))
        assertEquals(1392..2264, wall.initialYearRange(2264, 31, 35, 112, 999))
        assertEquals(0..1329, wall.initialYearRange(0, 31, 35, 112, 1615, 135))
        assertEquals(248..402, wall.initialYearRange(316, 31, 35, 112, 175, 70))
        assertEquals(1271..1360, wall.initialYearRange(1340, 31, 35, 112, 217, 182))
        assertEquals(0..2264, wall.initialYearRange(1330, 31, 35, 112, 3000, 1200))
        assertTrue(wall.initialYearRange(0, 1, 35, 112, 1615).isEmpty())
        assertTrue(wall.initialYearRange(2265, 31, 35, 112, 1615).isEmpty())
    }

    private fun yearWall(owner: CoroutineScope, beforeRead: suspend (Int) -> Unit) =
        AlbumTimeline.decode(summary, request, ServerAccountTransport { _, args, _ ->
            val after = args["after"]?.jsonObject?.get("itemId")?.jsonPrimitive?.content
            val offset = if (after == null) 0 else after.removePrefix("id-").toInt() + 1
            beforeRead(offset / 192)
            fields("items" to JsonArray(List(args.getValue("limit").jsonPrimitive.int) { row(offset + it) }))
        }, owner)

    @Test fun monthToYearReusesTheTwoExistingWindowsAndStagesTheRestOfTheViewport() = runTest {
        val calls = mutableListOf<Int>()
        val wall = yearWall(backgroundScope) { calls.add(it) }
        wall.window(0)
        wall.window(1)
        val restored = mutableListOf<String>()
        val bounds = wall.initialYearRange(0, 31, 35, 112, 1615, 135)
        wall.stageYearTiles(0, bounds) { nodes ->
            restored.addAll(nodes.map { it.id })
            true
        }
        assertEquals((0..6).toList(), calls.sorted())
        assertEquals((0..1332).map { "id-$it" }.toSet(), restored.toSet())
        assertEquals(1333, restored.size)
        val nearEnd = wall.initialYearRange(1999, 31, 35, 112, 1615, 410)
        assertEquals(558..1999, nearEnd)
        wall.stageYearTiles(1999, nearEnd) { true }
        assertEquals((0..10).toList(), calls.sorted())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun yearWallKeepsTheGridThroughAProductiveLastRoundTrip() = runTest {
        val calls = mutableListOf<Int>()
        val wall = yearWall(backgroundScope) { page ->
            calls.add(page)
            if (page == 5) delay(970)
            if (page == 6) delay(1160)
        }
        val restored = mutableListOf<String>()
        wall.stageYearTiles(0, 0..1329) { nodes ->
            restored.addAll(nodes.map { it.id })
            true
        }
        assertEquals(1160L, testScheduler.currentTime)
        assertEquals((0..6).toList(), calls.sorted())
        assertEquals((0..1329).map { "id-$it" }.toSet(), restored.toSet())
        wall.stageYearTiles(0, 0..1329) { true }
        assertEquals(1160L, testScheduler.currentTime)
        assertEquals(7, calls.size)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun yearWallNeverWaitsForColdImagesOrExtendsAStalledReadIndefinitely() = runTest {
        val calls = mutableListOf<Int>()
        val cold = yearWall(backgroundScope) { calls.add(it) }
        cold.stageYearTiles(0, 0..1329) { false }
        assertEquals(listOf(0), calls)
        assertEquals(0L, testScheduler.currentTime)
        for ((warmPages, budget) in listOf(0 to 900L, 2 to 900L, 3 to 1800L, 5 to 1800L)) {
            val started = testScheduler.currentTime
            val reads = mutableListOf<Int>()
            val wall = yearWall(backgroundScope) { page ->
                reads.add(page)
                if (page == 6) delay(2500)
            }
            wall.stageYearTiles(0, 0..1329) { nodes ->
                nodes.first().id.removePrefix("id-").toInt() / 192 <= warmPages
            }
            assertEquals(budget, testScheduler.currentTime - started)
            assertNull(wall.cachedWindow(6))
            // The viewport detached but the original owner still completes the accepted page.
            assertEquals("id-1152", wall.window(6).first().id)
            assertEquals(2500L, testScheduler.currentTime - started)
            assertEquals(1, reads.count { it == 6 })
        }
    }

    @Test fun leavingDuringYearPreparationCannotPublishOrDiscardAnAcceptedWindow() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val wall = yearWall(backgroundScope) { page ->
            if (page == 1) { calls++; started.complete(Unit); release.await() }
        }
        var published = false
        val view = async {
            wall.stageYearTiles(123, 93..220) { true }
            published = true
        }
        started.await()
        view.cancelAndJoin()
        release.complete(Unit)
        assertEquals("id-192", wall.window(1).first().id)
        assertEquals(1, calls)
        assertFalse(published)
    }

    @Test fun quickReturnRejoinsAnUnfinishedViewportWithAnAlreadyCachedAnchor() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        val wall = yearWall(backgroundScope) { page ->
            calls.add(page)
            if (page > 0) { started.complete(Unit); release.await() }
        }
        val first = async { wall.stageYearTiles(0, 0..1329) { true } }
        started.await()
        first.cancelAndJoin()
        assertNotNull(wall.cachedWindow(0))
        assertNull(wall.cachedWindow(1))
        val seen = mutableSetOf<String>()
        val returned = async {
            wall.stageYearTiles(0, 0..1329) { nodes -> seen.addAll(nodes.map { it.id }); true }
        }
        yield()
        assertFalse(returned.isCompleted)
        release.complete(Unit)
        returned.await()
        assertEquals(1330, seen.size)
        assertEquals((0..6).toList(), calls.sorted())
    }

    @Test fun preheatOnlyReadsExistingNeighborRowsAndNeverRequestsMoreMembers() = runTest {
        var count = 0
        val wall = AlbumTimeline.decode(summary, request, ServerAccountTransport { _, _, _ ->
            count++
            fields("items" to JsonArray(List(192) { row(it) }))
        }, backgroundScope)
        assertTrue(wall.neighboringThumbnails(31, 120, 31).isEmpty())
        assertEquals(0, count)
        wall.window(0)
        assertEquals(listOf("id-130", "id-39", "id-131", "id-38"), wall.neighboringThumbnails(40, 129, 1).map { it.id })
        assertEquals(8, wall.neighboringThumbnails(0, 183, 31).size)
        assertEquals(0, wall.neighboringThumbnails(0, 191, 31).size)
        assertEquals(124, wall.neighboringThumbnails(62, 129, 31).size)
        assertTrue(wall.neighboringThumbnails(1, 0, 31).isEmpty())
        assertTrue(wall.neighboringThumbnails(1, 100, Int.MAX_VALUE).isEmpty())
        assertEquals(1, count)
    }

    @Test fun accountCloseAlsoInvalidatesCachedWindows() = runTest {
        val lifetime = SupervisorJob()
        val wall = AlbumTimeline.decode(summary, request, ServerAccountTransport { _, _, _ ->
            fields("items" to JsonArray(List(192) { row(it) }))
        }, CoroutineScope(coroutineContext + lifetime))
        assertEquals("id-0", wall.window(0).first().id)
        lifetime.cancelAndJoin()
        assertFailsWith<CancellationException> { wall.window(0) }
    }

    @Test fun timelineRejectsBrokenHierarchyDatesAndStaleWindows() = runTest {
        val never = ServerAccountTransport { _, _, _ -> error("unexpected request") }
        for (bad in listOf(
            listOf(bucket("2024-12-01", 0, 500), bucket("2024-02-30", 500, 1500)),
            listOf(bucket("2024-12-01", 0, 500), bucket("2024-01-31", 500, 1500)),
            listOf(bucket("2024-12-01", 0, 499), bucket("2024-02-29", 500, 1500)),
            listOf(bucket("2024-12-01", 0, 250), bucket("2024-12-02", 250, 250), bucket("2024-02-29",500,1500))
        )) {
            assertFailsWith<ClientException> { AlbumTimeline.decode(
                JsonObject(summary + ("days" to JsonArray(bad))), request, never, backgroundScope) }
        }
        var shifted = true
        val wall = AlbumTimeline.decode(summary, request, ServerAccountTransport { _, _, _ ->
            fields("items" to JsonArray(List(192) { row(if (shifted) it + 1 else it) }))
        }, backgroundScope)
        assertEquals("timeline_changed", assertFailsWith<ClientException> { wall.window(0) }.code)
        shifted = false
        assertEquals("id-0", wall.window(0).first().id)
    }

    @Test fun planOnlyChangesTheObservedNasAndNeverReplaysAWrite() = runTest {
        var calls = 0
        var loseReply = true
        val api = ServerUpdatesApi("home") { method, params, replay ->
            calls++
            when (method) {
                "mgmt.updates.plan" -> {
                    assertEquals(ReplaySafety.READ_ONLY, replay)
                    assertEquals(fields(), params)
                    fields("deviceId" to "home", "updatePlan" to "stable", "revision" to 9)
                }
                "mgmt.updates.setPlan" -> {
                    assertEquals(ReplaySafety.NON_REPLAYABLE, replay)
                    assertEquals(fields("deviceId" to "home", "expectedRevision" to 9, "updatePlan" to "test"), params)
                    if (loseReply) throw ClientException("conflict")
                    fields("deviceId" to "home", "updatePlan" to "test", "revision" to 10)
                }
                else -> error(method)
            }
        }
        val ordinary = ServerUpdateController(api, false, { "" })
        val previous = NasTestPlan("home", false, 9)
        assertFailsWith<ClientException> { ordinary.readPlan() }
        assertFailsWith<ClientException> { ordinary.setPlan(previous, true) }
        assertEquals(0,calls)
        val admin = ServerUpdateController(api, true, { "" })
        val current = admin.readPlan()
        assertEquals(previous,current)
        assertFailsWith<ClientException> { admin.setPlan(current.copy(deviceId="office"), true) }
        assertEquals(current, admin.setPlan(current, false))
        assertEquals(1,calls)
        assertEquals(previous, admin.setPlan(current,true))
        assertEquals(3,calls) // One failed write and exactly one read-back.
        loseReply = false
        assertEquals(NasTestPlan("home",true,10), admin.setPlan(current,true))
        assertEquals(4,calls)
        assertFailsWith<ClientException> { admin.setPlan(current,true) }
        assertEquals(4,calls)
    }

    @Test fun planReconcilesLostRepliesWithoutReplayingOrChangingSession() = runTest {
        for (scenario in listOf("applied", "unavailable", "session_closed", "stale", "wrong_device")) {
            var writes = 0
            var reads = 0
            val api = ServerUpdatesApi("home") { method, _, safety ->
                if (method == "mgmt.updates.setPlan") {
                    assertEquals(ReplaySafety.NON_REPLAYABLE, safety)
                    writes++
                    throw ClientException(if (scenario == "session_closed") scenario else "1008")
                }
                assertEquals("mgmt.updates.plan", method)
                assertEquals(ReplaySafety.READ_ONLY, safety)
                reads++
                if (reads == 1) fields("deviceId" to "home", "updatePlan" to "stable", "revision" to 9)
                else {
                    if (scenario == "unavailable") throw ClientException("1008")
                    fields("deviceId" to if (scenario == "wrong_device") "other" else "home",
                        "updatePlan" to "test", "revision" to if (scenario == "stale") 9 else 10)
                }
            }
            val owner = ServerUpdateController(api, true, { "" })
            val observed = owner.readPlan()
            if (scenario == "applied") assertEquals(NasTestPlan("home", true, 10), owner.setPlan(observed, true))
            else assertFailsWith<ClientException> { owner.setPlan(observed, true) }
            assertFailsWith<ClientException> { owner.setPlan(observed, true) }
            assertEquals(1, writes)
            assertEquals(if (scenario == "session_closed") 1 else 2, reads)
        }
    }

    @Test fun visibleWaitScenesAndActualProgress() {
        assertEquals(160, WaitScene.RECOVERY.side)
        assertEquals(112, WaitScene.FEEDBACK.side)
        assertEquals("flint-radar", BrandMotion.clip(WaitScene.RECOVERY, 2))
        WaitScene.entries.filterNot { it == WaitScene.RECOVERY }.forEach {
            assertEquals("pip-glide", BrandMotion.clip(it, 2))
        }
        assertNull(BrandMotion.progress(100, 0))
        assertNull(BrandMotion.progress(0, -1))
        assertEquals(0.0, BrandMotion.progress(-10, 100))
        assertEquals(0.5, BrandMotion.progress(50, 100))
        assertEquals(1.0, BrandMotion.progress(101, 100))
    }

    @Test fun planRejectsOtherDevicesAndUnknownLabels() = runTest {
        for (reply in listOf(fields("deviceId" to "office", "updatePlan" to "test", "revision" to 1),
            fields("deviceId" to "home", "updatePlan" to "unexpected", "revision" to 1),
            fields("deviceId" to "home", "updatePlan" to "test", "revision" to 0))) {
            assertFailsWith<ClientException> { ServerUpdatesApi("home") { _,_,_ -> reply }.readPlan() }
        }
    }
}
