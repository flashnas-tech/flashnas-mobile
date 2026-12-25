package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.common.routing.Endpoint
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.valueOrThrow
import com.hea.cli.mobile.task.AndroidTaskScheduler
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Product AppModel/Compose navigation and runtime; UUID NAS fixture, no user server calls. */
@RunWith(AndroidJUnit4::class)
class AccountAuthorizationPresentationTest {
    @Test fun concurrentFailuresNavigateOnceAndKeepKnownLoginWithoutPassword(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        val args = InstrumentationRegistry.getArguments()
        val abandoned = args.getString("abandonedFixtureDevice")
        if (abandoned != null) {
            val selected = runtime.registry.selected().valueOrThrow()
            check(selected?.server?.deviceId == abandoned && abandoned.startsWith("auth-ui-"))
            check(runtime.currentAccount() == null) { "Never interrupt an active session" }
            requireNotNull(selected)
            AndroidTaskScheduler(context).cancelAccount(selected)
            runtime.credentials.remove(selected); runtime.sessions.remove(selected); runtime.registry.removeAccount(selected)
            runtime.endpoints.replace(selected.server, emptyList())
            // Preserve failed fixture files and logs for diagnosis; remove only its stale login selection.
        }
        val trace = File(context.getExternalFilesDir(null), "gallery-case-steps-${System.currentTimeMillis()}.txt")
        fun step(name: String) { trace.appendText("${android.os.SystemClock.elapsedRealtime()} $name\n") }
        val previousSelection = runtime.registry.selected().valueOrThrow()
        check(runtime.currentAccount() == null) { "Never interrupt an active session" }
        if (previousSelection != null) {
            val saved = runtime.sessions.load(previousSelection).valueOrThrow()
            check(previousSelection.server.deviceId == args.getString("inactiveFixtureDevice") &&
                previousSelection.server.deviceId.startsWith("ios-auth-") && saved?.credential == null &&
                saved?.authorizationState == AuthorizationState.LOGIN_REQUIRED) {
                "Only the explicitly named, revoked test fixture may be temporarily deselected"
            }
        }
        val scope = AccountScope(ServerIdentity("auth-ui-${UUID.randomUUID()}"), "a1b2c3")
        val account = AccountRecord(scope, UserIdentity(scope.userId, "fixture-user"))
        val socket = ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val threads = Executors.newCachedThreadPool()
        val sockets = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        val protectedCalls = AtomicInteger()
        val contentCalls = AtomicInteger()
        val failMetadata = java.util.concurrent.atomic.AtomicBoolean()
        val onlyRefresh = InstrumentationRegistry.getArguments().getString("onlyRefresh") == "true"
        val onlyScroll = InstrumentationRegistry.getArguments().getString("onlyScroll") == "true"
        val onlyAuthentication = args.getString("onlyAuthentication") == "true"
        val walkAll = args.getString("walkAll") == "true"
        val fixtureGrantMillis = if (walkAll || !onlyScroll) 300_000L else 60_000L
        val samplePixels = InstrumentationRegistry.getArguments().getString("samplePixels") == "true"
        val png = java.io.ByteArrayOutputStream().use { output ->
            val image = android.graphics.Bitmap.createBitmap(320, 320, android.graphics.Bitmap.Config.ARGB_8888)
            image.eraseColor(android.graphics.Color.rgb(30, 180, 70)); image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
            image.recycle(); output.toByteArray()
        }
        val realDirectory = args.getString("realSamplesDir")?.let(::File)
        val samples = realDirectory?.let { directory ->
            require(directory.canonicalPath.startsWith(context.getExternalFilesDir(null)!!.canonicalPath + "/"))
            (0 until 6).map { File(directory, "photo-$it.jpg").readBytes() }
        } ?: listOf(png)
        val realPixels = realDirectory != null && samplePixels
        val coldGate = java.util.concurrent.CountDownLatch(if(realPixels) 1 else 0)
        var measuredBlankColor: Int? = null
        val references = if (realDirectory != null) samples.map {
            val decoded = requireNotNull(android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size))
            val orientation = android.media.ExifInterface(java.io.ByteArrayInputStream(it)).getAttributeInt("Orientation", 1)
            val matrix = android.graphics.Matrix().apply {
                when (orientation) {
                    2 -> setScale(-1f, 1f); 3 -> setRotate(180f); 4 -> setScale(1f, -1f)
                    5 -> { setRotate(90f); postScale(-1f, 1f) }; 6 -> setRotate(90f)
                    7 -> { setRotate(-90f); postScale(-1f, 1f) }; 8 -> setRotate(-90f)
                }
            }
            if (orientation in 2..8) android.graphics.Bitmap.createBitmap(decoded, 0, 0,
                decoded.width, decoded.height, matrix, true).also { rotated -> if(rotated !== decoded) decoded.recycle() }
            else decoded
        } else emptyList()
        val suffix = if (realDirectory == null) "png" else "jpg"
        val mime = if (realDirectory == null) "image/png" else "image/jpeg"
        val checkedIds = mutableSetOf<Int>()
        fun sample(index: Int) = samples[index % samples.size]
        val server = JSONObject().put("deviceId", scope.server.deviceId).put("displayName", "Fixture NAS")
            .put("brandId", "recalquera").put("serverVersion", "fixture").put("channel", "test")
        val pagination = JSONObject().put("page", 1).put("perPage", 100).put("total", 0).put("hasMore", false)
        val root = "/spaces/sp_${scope.userId}/files"
        threads.submit {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                sockets.add(client)
                threads.submit {
                    try { client.use {
                        val input = it.getInputStream().bufferedReader()
                        val requestLine = input.readLine() ?: return@use
                        var length = 0; var authenticated = false
                        while (true) {
                            val line = input.readLine() ?: return@use
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                            if (line.startsWith("Authorization:", true)) authenticated = true
                        }
                        if (requestLine.startsWith("GET ")) {
                            contentCalls.incrementAndGet()
                            check(coldGate.await(15, java.util.concurrent.TimeUnit.SECONDS)) { "Cold fixture not released" }
                            val index = Regex("photo-(\\d+)").find(requestLine)?.groupValues?.get(1)?.toInt()
                                ?: error("Unexpected fixture content path")
                            val bytes = sample(index)
                            it.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(bytes); flush()
                            }
                            return@use
                        }
                        val buffer = CharArray(length); var read = 0
                        while (read < length) { val n = input.read(buffer, read, length-read); if(n < 0) return@use; read += n }
                        if(authenticated) protectedCalls.incrementAndGet()
                        val request = JSONObject(String(buffer))
                        if (failMetadata.get() && request.getString("method") == "gallery.media") {
                            it.getOutputStream().apply { write("HTTP/1.1 503 Fixture\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
                            return@use
                        }
                        val result = when(request.getString("method")) {
                            "facade.bootstrap" -> JSONObject().put("server", server).put("setup", JSONObject().put("initialized", true).put("registrationAllowed", false))
                            "users.preAuth" -> JSONObject().put("algorithm", "challenge_v1").put("preAuthId", "fixture").put("challenge", "fixture").put("salt", "fixture")
                            "facade.refreshSession", "facade.login" -> JSONObject().put("context", JSONObject().put("server", server)
                                .put("user", JSONObject().put("userId", scope.userId).put("userName", "fixture-user").put("nickname", "Fixture").put("needChangePassword", false))
                                .put("personalRoot", root)).put("session", JSONObject().put("expiresAt", System.currentTimeMillis()+fixtureGrantMillis).put("accessToken", "fixture-new-token"))
                            "storage.spaces" -> JSONObject().put("spaces", JSONArray().put(JSONObject()
                                .put("spaceId", "sp_${scope.userId}").put("name", "Personal fixture")
                                .put("kind", "personal").put("writable", true).put("roots", JSONArray().put(""))))
                            "facade.storageDevices" -> JSONObject().put("devices", JSONArray())
                            "storage.readdir" -> JSONObject().put("files", JSONArray((0 until 100).map { index ->
                                JSONObject().put("itemId", "item-$index").put("name", "Item %03d".format(index)).put("kind", "directory")
                                    .put("location", JSONObject().put("spaceId", "sp_${scope.userId}").put("path", "sub/item-$index"))
                                    .put("times", JSONObject().put("modifiedAt", 1000))
                            })).put("pagination", pagination)
                            "gallery.media" -> JSONObject().put("items", JSONArray((0 until 150).map { index ->
                                JSONObject().put("itemId", "photo-$index").put("name", "FixturePhoto %03d".format(index)).put("kind", "file")
                                    .put("size", sample(index).size).put("revision", "v1").put("format", JSONObject().put("mimeType", mime))
                                    .put("location", JSONObject().put("spaceId", "sp_${scope.userId}").put("path", "photo-$index.$suffix"))
                                    .put("times", JSONObject().put("modifiedAt", 1000))
                            })).put("pagination", pagination)
                            else -> JSONObject()
                        }
                        val payload = JSONObject().put("jsonrpc", "2.0").put("id", request.get("id")).put("result", result).toString().toByteArray()
                        it.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(payload); flush() }
                    } } catch (_: Exception) { /* fixture cleanup */ }
                }
            }
        }
        val address = "http://127.0.0.1:${socket.localPort}"
        val locations = runtime.storage.locate(scope).valueOrThrow()
        val marker = File(locations.offline.value, "kept").apply { writeText("fixture") }
        val report = JSONObject().put("passed", false).put("sampleKind", if(realDirectory == null) "generatedGreen" else "sixRealPhotosRepeatedAcross150ResourceIds")
        try {
            if (previousSelection != null) runtime.registry.select(null).valueOrThrow()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                withTimeout(10_000) { while(!model.state.value.legalReady) delay(20) }
                check(model.state.value.consentAccepted) { "Existing app consent required; fixture does not change consent" }
                step("activity_ready")
                val ref = runtime.saveCredential(scope, "fixture-only-token").valueOrThrow()
                runtime.endpoints.replace(scope.server, listOf(Endpoint("fixture", scope.server, ServiceEntry(address, AccessKind.LOCAL_NETWORK)))).valueOrThrow()
                step("activating_fixture")
                runtime.activate(SavedSession(account, ref, System.currentTimeMillis()+fixtureGrantMillis)).valueOrThrow()
                step("restoring_product_model")
                scenario.onActivity { model.restoreAccount(false) }
                withTimeout(15_000) { while(model.state.value.account?.scope != scope || model.state.value.busy || model.restoringAccount) delay(20) }
                step("model_ready")
                assertEquals("Fixture NAS", model.state.value.computer)
                val galleryDevice = UiDevice.getInstance(instrumentation)
                fun openGallery() {
                    val label = context.getString(com.hea.cli.mobile.testhost.R.string.mobile_albums)
                    check(galleryDevice.wait(Until.hasObject(By.text(label)), 10_000)) { "Gallery navigation not visible" }
                    // The current prototype calls the navigation Albums; Photos is only a media filter.
                    galleryDevice.findObjects(By.text(label)).maxBy { it.visibleBounds.bottom }.click()
                }
                if (!onlyAuthentication) {
                if (realPixels) {
                    step("opening_cold_gallery")
                    // Actual production Loading tiles, not an overlay: keep all remote bodies held.
                    openGallery()
                    withTimeout(10_000) { while(model.state.value.media.size != 150 || contentCalls.get() == 0) delay(20) }
                    step("cold_gallery_ready")
                    val cells = galleryDevice.findObjects(By.descStartsWith("FixturePhoto ")).map { it.visibleBounds }
                        .filter { it.width() > 30 && kotlin.math.abs(it.width() - it.height()) <= 2 }
                    check(cells.isNotEmpty())
                    val shot = instrumentation.uiAutomation.takeScreenshot()
                    measuredBlankColor = shot.getPixel(cells.first().centerX(), cells.first().centerY())
                    assertTrue(model.state.value.media.all { model.cachedThumbnail(it) == null })
                    assertTrue("Cold cells must be actual uniform placeholders", cells.all { rect ->
                        (1..3).all { row -> (1..3).all { column ->
                            shot.getPixel(rect.left + rect.width()*column/4, rect.top + rect.height()*row/4) == measuredBlankColor
                        } }
                    })
                    shot.recycle()
                    val tileHeight = cells.maxOf { it.height() }
                    val region = android.graphics.Rect(cells.minOf { it.left }, cells.minOf { it.top } + tileHeight/4,
                        cells.maxOf { it.right }, cells.maxOf { it.bottom } - tileHeight/4)
                    val columns = cells.map { it.centerX() }.distinct().sorted()
                    lateinit var coldSampler: GalleryPixelSampler
                    scenario.onActivity { coldSampler = GalleryPixelSampler(it.window, region, columns, tileHeight,
                        blankColor = measuredBlankColor).also { sampler -> sampler.start() } }
                    delay(900)
                    lateinit var stopped: CompletableDeferred<Unit>
                    scenario.onActivity { stopped = coldSampler.stop() }
                    withTimeout(5_000) { stopped.await() }
                    report.put("blankDetectorNegativeControl", coldSampler.report())
                    assertTrue("Actual cold Loading must remain detectable >500ms",
                        coldSampler.report().getDouble("longestObservedBlankMs") > 500)
                    coldGate.countDown()
                }
                step("warming_disk_resources")
                // Populate real disk resources without decoding the unseen rows; never touch user accounts.
                val fs = runtime.currentAccount()!!.fileSystem()
                val permits = kotlinx.coroutines.sync.Semaphore(4)
                coroutineScope { (0 until 150).map { index -> async {
                    permits.acquire()
                    try {
                        val cached = fs.resource(com.hea.cli.fs.AccessPath("$root/photo-$index.$suffix"), com.hea.cli.fs.FsContentVariant.THUMBNAIL)
                        assertTrue(cached is com.hea.cli.fs.FsResult.Success)
                        fs.releaseResource((cached as com.hea.cli.fs.FsResult.Success).value)
                    } finally { permits.release() }
                } }.awaitAll() }
                step("disk_resources_ready")
                val beforeGallery = contentCalls.get()
                openGallery()
                withTimeout(10_000) { while(model.state.value.media.size != 150) delay(20) }
                val settle = mutableListOf<Long>()
                fun verifyImages() {
                    val start = System.nanoTime()
                    while (true) {
                        val cells = try {
                            galleryDevice.findObjects(By.descStartsWith("FixturePhoto "))
                                .map { it.contentDescription.substringAfter("FixturePhoto ").toInt() to it.visibleBounds }
                                .filter { (_, rect) -> rect.width() > 30 && rect.height() > 30 &&
                                    (realDirectory == null || kotlin.math.abs(rect.width() - rect.height()) <= 2) }
                        } catch (_: StaleObjectException) {
                            check((System.nanoTime()-start) < 2_000_000_000L) { "Gallery accessibility tree never settled" }
                            continue
                        }
                        val screenshot = instrumentation.uiAutomation.takeScreenshot()
                        val all = cells.isNotEmpty() && cells.all { (index, rect) ->
                            if (realDirectory != null) {
                                matchesPhoto(screenshot, rect, references[index % references.size])
                            } else {
                                val pixel = screenshot.getPixel(rect.centerX(), rect.centerY())
                                android.graphics.Color.green(pixel) > 140 && android.graphics.Color.red(pixel) < 60 && android.graphics.Color.blue(pixel) < 100
                            }
                        }
                        if (all) checkedIds.addAll(cells.map { it.first })
                        if (!all && (System.nanoTime()-start) >= 2_000_000_000L) {
                            val stamp = System.currentTimeMillis()
                            File(context.getExternalFilesDir(null), "gallery-mismatch-$stamp.png").outputStream().use {
                                screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                            }
                            report.put("mismatchCells", JSONArray(cells.map { (index, rect) ->
                                JSONObject().put("index", index).put("bounds", rect.toShortString())
                                    .put("matches", if(realDirectory == null) false else matchesPhoto(screenshot, rect, references[index % references.size]))
                            }))
                        }
                        screenshot.recycle()
                        if (all) { settle += (System.nanoTime()-start)/1_000_000; break }
                        check((System.nanoTime()-start) < 2_000_000_000L) { "Cached gallery tiles stayed blank" }
                        Thread.sleep(16)
                    }
                }
                if (realDirectory != null) {
                    val gray = android.graphics.Bitmap.createBitmap(320, 320, android.graphics.Bitmap.Config.ARGB_8888)
                    gray.eraseColor(android.graphics.Color.GRAY)
                    assertTrue("Every real-photo reference must reject a blank tile", references.all {
                        !matchesPhoto(gray, android.graphics.Rect(0, 0, 320, 320), it)
                    })
                    gray.recycle()
                    report.put("realPhotoBlankNegativeControl", true)
                }
                verifyImages()
                if (walkAll) {
                    require(realDirectory != null && onlyScroll) { "Full traversal requires real-photo scroll mode" }
                    val firstNodes = model.state.value.media.take(12)
                    assertTrue("First viewport must have decoded cache entries", firstNodes.all { model.cachedThumbnail(it) != null })
                    var windows = 1
                    while (checkedIds.size < 150 && windows <= 40) {
                        galleryDevice.findObject(By.scrollable(true)).scroll(Direction.DOWN, 0.55f, 1500)
                        verifyImages()
                        windows++
                    }
                    assertEquals("Every one of the 150 resource identities must be pixel-checked", (0 until 150).toSet(), checkedIds)
                    val evicted = firstNodes.filter { model.cachedThumbnail(it) == null }
                    assertTrue("Traversal must actually evict original decoded images", evicted.isNotEmpty())
                    repeat(4) { galleryDevice.findObject(By.scrollable(true)).fling(Direction.UP) }
                    verifyImages()
                    assertTrue("Evicted first viewport must be restored", firstNodes.all { model.cachedThumbnail(it) != null })
                    assertEquals("Eviction must not cause network fetch", beforeGallery, contentCalls.get())
                    report.put("fullTraversal", JSONObject().put("windows", windows).put("all150PixelChecked", true)
                        .put("firstViewportEvicted", evicted.size).put("firstViewportRestored", true).put("newContentRequests", 0))
                }
                var pixelSampler: GalleryPixelSampler? = null
                if (samplePixels) {
                    val cells = galleryDevice.findObjects(By.descStartsWith("FixturePhoto ")).map { it.visibleBounds }
                        .filter { it.width() > 30 && it.height() > 30 }
                    val tileHeight = cells.maxOf { it.height() }
                    val region = android.graphics.Rect(cells.minOf { it.left }, cells.minOf { it.top } + tileHeight / 4,
                        cells.maxOf { it.right }, cells.maxOf { it.bottom } - tileHeight / 4)
                    val columns = cells.map { it.centerX() }.distinct().sorted()
                    // The real-photo branch already measured actual held Loading above.
                    if (!realPixels) {
                        // Generated fixture negative control uses an opaque Window overlay.
                        lateinit var control: GalleryPixelSampler
                        lateinit var overlay: android.view.View
                        scenario.onActivity { activity ->
                            overlay = android.view.View(activity).apply { setBackgroundColor(android.graphics.Color.GRAY) }
                            (activity.window.decorView as android.view.ViewGroup).addView(overlay,
                                android.view.ViewGroup.LayoutParams(-1, -1))
                            control = GalleryPixelSampler(activity.window, region, columns, tileHeight).also { it.start() }
                        }
                        delay(900)
                        lateinit var stopped: CompletableDeferred<Unit>
                        scenario.onActivity { stopped = control.stop(); (it.window.decorView as android.view.ViewGroup).removeView(overlay) }
                        withTimeout(5_000) { stopped.await() }
                        val negative = control.report()
                        report.put("blankDetectorNegativeControl", negative)
                        assertTrue("Detector must catch >500ms actual window blank", negative.getDouble("longestObservedBlankMs") > 500)
                        verifyImages()
                    }
                    scenario.onActivity { pixelSampler = GalleryPixelSampler(it.window, region, columns, tileHeight,
                        blankColor = measuredBlankColor).also { sampler -> sampler.start() } }
                }
                val frameThread = android.os.HandlerThread("gallery-frame-metrics").apply { start() }
                val frameTimes = java.util.Collections.synchronizedList(mutableListOf<Long>())
                val droppedCallbacks = AtomicInteger()
                val flingIntervals = mutableListOf<Pair<Long, Long>>()
                data class FrameSample(val intended: Long, val total: Long, val draw: Long, val layout: Long, val gpu: Long, val deadline: Long)
                val frameDetails = java.util.Collections.synchronizedList(mutableListOf<FrameSample>())
                val listener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
                    // Copy immediately: Android reuses the FrameMetrics object after callback returns.
                    val duration = metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION)
                    if (duration > 0 && metrics.getMetric(android.view.FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
                        frameTimes.add(duration)
                        frameDetails.add(FrameSample(metrics.getMetric(android.view.FrameMetrics.INTENDED_VSYNC_TIMESTAMP), duration,
                            metrics.getMetric(android.view.FrameMetrics.DRAW_DURATION), metrics.getMetric(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION),
                            metrics.getMetric(android.view.FrameMetrics.GPU_DURATION), metrics.getMetric(android.view.FrameMetrics.DEADLINE)))
                    }
                    droppedCallbacks.addAndGet(dropped)
                }
                var refreshRate = 60f
                scenario.onActivity {
                    refreshRate = it.display?.refreshRate ?: 60f
                    it.window.addOnFrameMetricsAvailableListener(listener, android.os.Handler(frameThread.looper))
                }
                try {
                    if (!onlyRefresh) {
                        fun measuredFling(direction: Direction) {
                            val scroll = galleryDevice.findObject(By.scrollable(true))
                            val start = System.nanoTime()
                            scroll.fling(direction)
                            flingIntervals += start to System.nanoTime()
                            verifyImages()
                        }
                        repeat(4) { measuredFling(Direction.DOWN) }
                        repeat(4) { measuredFling(Direction.UP) }
                    }
                } finally {
                    scenario.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
                    frameThread.quitSafely(); frameThread.join()
                    pixelSampler?.let { sampler ->
                        lateinit var stopped: CompletableDeferred<Unit>
                        scenario.onActivity { stopped = sampler.stop() }
                        withTimeout(5_000) { stopped.await() }
                        report.put("continuousPixels", sampler.report())
                    }
                }
                val measured = synchronized(frameTimes) { frameTimes.sorted() }
                if (!onlyRefresh) {
                    assertTrue("Must measure actual rendered frames", measured.size >= 30)
                    fun percentile(p: Double) = measured[(kotlin.math.ceil(measured.size * p).toInt()-1).coerceIn(measured.indices)] / 1_000_000.0
                    val budgetNanos = (1_000_000_000.0 / refreshRate).toLong()
                    report.put("frameMetrics", JSONObject().put("count", measured.size).put("refreshHz", refreshRate)
                        .put("p50Ms", percentile(.50)).put("p95Ms", percentile(.95)).put("p99Ms", percentile(.99))
                        .put("maxMs", measured.last()/1_000_000.0).put("overRefreshBudget", measured.count { it > budgetNanos })
                        .put("over100Ms", measured.count { it > 100_000_000 }).put("over500Ms", measured.count { it > 500_000_000 })
                        .put("droppedCallbacks", droppedCallbacks.get()).put("samplesNs", JSONArray(measured))
                        .put("measurement", "Android_Window_FrameMetrics_TOTAL_DURATION_during_UiAutomator_flings_and_pixel_checks"))
                }
                val pure = synchronized(frameDetails) { frameDetails.filter { frame -> flingIntervals.any { frame.intended in it.first..it.second } } }
                if (!onlyRefresh) {
                    fun quantile(values: List<Long>, p: Double): Double = values.sorted().let { it[(kotlin.math.ceil(it.size * p).toInt()-1).coerceIn(it.indices)]/1_000_000.0 }
                    assertTrue(pure.size >= 30)
                    report.put("flingOnlyFrameMetrics", JSONObject().put("count", pure.size)
                        .put("p50Ms", quantile(pure.map { it.total }, .50)).put("p95Ms", quantile(pure.map { it.total }, .95))
                        .put("drawP95Ms", quantile(pure.map { it.draw }, .95)).put("layoutP95Ms", quantile(pure.map { it.layout }, .95))
                        .put("gpuP95Ms", quantile(pure.map { it.gpu }, .95)).put("deadlineP50Ms", quantile(pure.map { it.deadline }, .50))
                        .put("missedDeadline", pure.count { it.deadline > 0 && it.total > it.deadline })
                        .put("over500Ms", pure.count { it.total > 500_000_000 }).put("recordingEnabled", false).put("pixelCopyEnabled", samplePixels)
                        .put("measurement", "INTENDED_VSYNC_TIMESTAMP_inside_fling_start_end_excludes_screenshot_windows"))
                }
                assertEquals("Disk-hot gallery must not fetch content", beforeGallery, contentCalls.get())
                report.put("gallery", JSONObject().put("media", 150).put("warmFlingWindows", if (onlyRefresh) 1 else 9)
                    .put("newContentRequests", 0).put("checkedResourceIds", JSONArray(checkedIds.sorted()))
                    .put("distinctSourcePhotos", samples.size).put("screenshotSettleMs", JSONArray(settle))
                    .put("measurement", "after_UiAutomator_fling_to_visible_tile_pixel_check_not_frame_latency"))
                if (samplePixels) {
                    val pixels = report.getJSONObject("continuousPixels")
                    // Persist even a failure; gaps/errors invalidate sampling rather than imply PASS.
                    File(context.getExternalFilesDir(null), "gallery-scroll-pixels-${System.currentTimeMillis()}.json").writeText(report.toString(2))
                    assertTrue(pixels.getInt("samples") >= 100)
                    assertEquals(0, pixels.getInt("copyErrors"))
                    assertTrue("Sampling must resolve the 500ms target", pixels.getDouble("maxSampleGapMs") < 100)
                    assertTrue("No large cached blank lasting 500ms", pixels.getDouble("conservativeBlankBoundMs") <= 500)
                }
                if (onlyScroll) {
                    report.put("passed", true)
                    File(context.getExternalFilesDir(null), "gallery-scroll-frames-${System.currentTimeMillis()}.json").writeText(report.toString(2))
                    return@use
                }
                val imageIds = model.state.value.media.map { it.id }
                val refreshBefore = model.state.value.refreshCompleted
                failMetadata.set(true)
                scenario.onActivity { model.refreshContent(files = false) }
                withTimeout(10_000) { while(model.state.value.refreshCompleted == refreshBefore || model.state.value.busy) delay(20) }
                assertTrue(model.state.value.refreshFailed)
                assertEquals(imageIds, model.state.value.media.map { it.id })
                verifyImages()
                assertEquals(beforeGallery, contentCalls.get())
                assertEquals(AuthorizationState.ALLOWED, runtime.authorization.states.value[scope]?.state)
                report.put("refresh503KeepsImagesAndAccount", true)
                failMetadata.set(false)
                }
                step("opening_file_list")
                if (!onlyAuthentication) galleryDevice.findObjects(By.text(context.getString(com.hea.cli.mobile.testhost.R.string.mobile_files))).maxBy { it.visibleBounds.bottom }.click()
                scenario.onActivity { model.files("$root/sub") }
                withTimeout(10_000) { while(model.state.value.busy || model.state.value.files.size != 100) delay(20) }
                val device = UiDevice.getInstance(instrumentation)
                device.dumpWindowHierarchy(File(context.getExternalFilesDir(null), "auth-file-list-${System.currentTimeMillis()}.xml"))
                val list = requireNotNull(device.wait(Until.findObject(By.scrollable(true).hasDescendant(By.textStartsWith("Item "))), 5_000)) { "File list not visible" }
                step("scrolling_file_list")
                list.scroll(Direction.DOWN, 1f)
                device.waitForIdle()
                val anchor = withTimeout(5_000) {
                    var found: String? = null
                    while (found == null) {
                        found = try { device.findObjects(By.textStartsWith("Item ")).firstOrNull()?.text }
                            catch (_: StaleObjectException) { null }
                        if (found == null) delay(20)
                    }
                    found
                }
                assertNotEquals("Item 000", anchor)
                step("rejecting_authorization")
                val nav = model.state.value.authenticationNavigation
                val grant = runtime.authorization.states.value.getValue(scope)
                val begin = System.nanoTime()
                assertEquals(1, coroutineScope { List(20) { async { runtime.authorization.reject(grant) } }.awaitAll().count { it } })
                withTimeout(10_000) { while(model.state.value.authenticationNavigation != nav+1 || model.state.value.busy) delay(20) }
                assertNull(model.state.value.account)
                assertEquals("", model.loginPassword)
                assertTrue("Known username must be shown on the product login page", device.wait(Until.hasObject(By.text("fixture-user")), 10_000))
                assertTrue(device.hasObject(By.clazz("android.widget.EditText")))
                val loginMillis = (System.nanoTime()-begin)/1_000_000
                val stop = protectedCalls.get()
                delay(300)
                assertEquals(stop, protectedCalls.get())
                assertEquals(nav+1, model.state.value.authenticationNavigation)
                assertTrue(marker.exists())
                val selected = runtime.registry.selected().valueOrThrow()
                assertEquals(scope, selected)
                assertNull(runtime.sessions.load(scope).valueOrThrow()!!.credential)
                step("recreating_login_page")
                scenario.recreate()
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }
                assertTrue("Username must survive Activity recreation", device.wait(Until.hasObject(By.text("fixture-user")), 5_000))
                assertEquals("", model.loginPassword)
                step("logging_in_same_account")
                scenario.onActivity { model.connect("fixture-user", "fixture-password") }
                withTimeout(15_000) { while(model.state.value.account?.scope != scope || model.state.value.busy) delay(20) }
                assertEquals("$root/sub", model.state.value.directory)
                assertTrue("Scroll anchor must survive login", device.wait(Until.hasObject(By.text(anchor)), 5_000))
                assertFalse(runtime.authorization.reject(grant))
                assertEquals(AuthorizationState.ALLOWED, runtime.authorization.states.value[scope]?.state)
                report.put("activityRecreation", true).put("sameAccountDirectoryRestored", true).put("scrollAnchorRestored", true)
                report.put("passed", true).put("navigationTransitions", 1).put("concurrentRejections", 20)
                    .put("passwordEmpty", true).put("usernameVisible", true).put("retainedContentPreserved", true)
                    .put("rejection_to_login_ms", loginMillis)
            }
        } catch (error: Throwable) {
            step("failed:${error.javaClass.simpleName}")
            runCatching { UiDevice.getInstance(instrumentation).dumpWindowHierarchy(File(context.getExternalFilesDir(null), "auth-failed-${System.currentTimeMillis()}.xml")) }
            throw error
        } finally {
            step("cleanup")
            coldGate.countDown()
            File(context.getExternalFilesDir(null), "account-auth-presentation-${System.currentTimeMillis()}.json").writeText(report.toString(2))
            references.forEach { it.recycle() }
            runtime.currentAccount()?.takeIf { it.session.account.scope == scope }?.let { runtime.close(it.session) }
            AndroidTaskScheduler(context).cancelAccount(scope)
            runtime.credentials.remove(scope); runtime.sessions.remove(scope); runtime.registry.removeAccount(scope)
            if (previousSelection != null) runtime.registry.select(previousSelection).valueOrThrow()
            runtime.endpoints.replace(scope.server, emptyList())
            // login legitimately registered this fixture server. Remove only its now-empty fixture entry.
            withContext(Dispatchers.IO) {
                val file = android.util.AtomicFile(File(context.noBackupFilesDir, "mobile-client/app/servers.json"))
                val index = JSONObject(file.openRead().bufferedReader().use { it.readText() })
                val servers = index.getJSONArray("servers")
                index.put("servers", JSONArray((0 until servers.length()).map { servers.getJSONObject(it) }
                    .filterNot {
                        val id = it.optString("device")
                        id == scope.server.deviceId
                    }))
                val output = file.startWrite()
                try { output.write(index.toString().toByteArray()); file.finishWrite(output) }
                catch (error: Exception) { file.failWrite(output); throw error }
            }
            socket.close(); sockets.forEach { it.close() }; threads.shutdownNow()
            File(locations.root.value).deleteRecursively(); File(locations.cache.value).deleteRecursively()
        }
    }

    /** Compare 25 interior patches against the expected center-crop, independent of product cache keys. */
    private fun matchesPhoto(screen: android.graphics.Bitmap, bounds: android.graphics.Rect, source: android.graphics.Bitmap): Boolean {
        val reference = android.graphics.Bitmap.createBitmap(bounds.width(), bounds.height(), android.graphics.Bitmap.Config.ARGB_8888)
        val scale = maxOf(bounds.width().toFloat() / source.width, bounds.height().toFloat() / source.height)
        val left = (bounds.width() - source.width * scale) / 2f
        val top = (bounds.height() - source.height * scale) / 2f
        android.graphics.Canvas(reference).drawBitmap(source, null,
            android.graphics.RectF(left, top, left + source.width * scale, top + source.height * scale),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        var totalError = 0.0
        var matching = 0
        for (row in 1..5) for (column in 1..5) {
            val x = (bounds.width() * column / 6).coerceIn(2, bounds.width()-3)
            val y = (bounds.height() * row / 6).coerceIn(2, bounds.height()-3)
            var error = 0.0
            for (dy in -2..2) for (dx in -2..2) {
                val actual = screen.getPixel(bounds.left+x+dx, bounds.top+y+dy)
                val expected = reference.getPixel(x+dx, y+dy)
                error += (kotlin.math.abs(android.graphics.Color.red(actual)-android.graphics.Color.red(expected)) +
                    kotlin.math.abs(android.graphics.Color.green(actual)-android.graphics.Color.green(expected)) +
                    kotlin.math.abs(android.graphics.Color.blue(actual)-android.graphics.Color.blue(expected))) / 3.0
            }
            error /= 25
            totalError += error
            if (error <= 40) matching++
        }
        reference.recycle()
        return matching >= 20 && totalError / 25 <= 25
    }

}
