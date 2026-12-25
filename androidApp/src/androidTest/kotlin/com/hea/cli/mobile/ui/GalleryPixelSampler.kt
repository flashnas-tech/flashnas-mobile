package com.hea.cli.mobile.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.PixelCopy
import android.view.Window
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject

/** Test-only sampling of presented window pixels, never an accessibility idle wait.
 * The controlled fixture fills every tile green. A half-tile vertical non-green band
 * at any column centre is a large blank region; small gaps between rows are excluded.
 * Real-photo mode instead matches the measured Loading background at five horizontal
 * probes per row over the middle half of each column. Actual held cold requests calibrate
 * the color and prove the detector; a half-tile band is a large blank region.
 * This measures sampled screen regions, NOT individual resource latency or every frame.
 */
internal class GalleryPixelSampler(
    private val window: Window,
    private val region: Rect,
    columnCentres: List<Int>,
    tileHeight: Int,
    private val blankColor: Int? = null,
) : Choreographer.FrameCallback {
    private val handler = Handler(Looper.getMainLooper())
    private val bitmap = Bitmap.createBitmap(WIDTH, (region.height() * WIDTH / region.width()).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    private val columns = columnCentres.map { ((it - region.left) * WIDTH / region.width()).coerceIn(0, WIDTH - 1) }
    private val tileWidth = (tileHeight * WIDTH / region.width()).coerceAtLeast(1)
    private val blankBand = (tileHeight * bitmap.height / region.height() / 2).coerceAtLeast(1)
    private data class Sample(val start: Long, val end: Long, val blank: Boolean, val missing: Double)
    private val samples = mutableListOf<Sample>()
    private var errors = 0
    private var running = false
    private var copying = false
    private var stopped: CompletableDeferred<Unit>? = null

    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        check(!running && samples.isEmpty())
        running = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        Choreographer.getInstance().postFrameCallback(this)
        if (copying) return
        copying = true
        val begin = System.nanoTime()
        PixelCopy.request(window, region, bitmap, { result ->
            if (result == PixelCopy.SUCCESS) {
                var missing = 0
                var largeBlank = false
                for (x in columns) {
                    var run = 0
                    for (y in 0 until bitmap.height) {
                        val blank = if (blankColor != null) {
                            (-2..2).all { offset ->
                                val pixel = bitmap.getPixel((x + offset * tileWidth / 8).coerceIn(0, bitmap.width - 1), y)
                                kotlin.math.abs(Color.red(pixel) - Color.red(blankColor)) <= COLOR_TOLERANCE &&
                                    kotlin.math.abs(Color.green(pixel) - Color.green(blankColor)) <= COLOR_TOLERANCE &&
                                    kotlin.math.abs(Color.blue(pixel) - Color.blue(blankColor)) <= COLOR_TOLERANCE
                            }
                        } else {
                            val pixel = bitmap.getPixel(x, y)
                            !(Color.green(pixel) > 140 && Color.red(pixel) < 60 && Color.blue(pixel) < 100)
                        }
                        if (!blank) run = 0 else { missing++; run++; if (run >= blankBand) largeBlank = true }
                    }
                }
                samples += Sample(begin, System.nanoTime(), largeBlank, missing.toDouble() / (columns.size * bitmap.height))
            } else errors++
            copying = false
            if (!running) finish()
        }, handler)
    }

    /** Invoke on Main, await completion elsewhere before reading report/recycling. */
    fun stop(): CompletableDeferred<Unit> {
        check(Looper.myLooper() == Looper.getMainLooper())
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        return CompletableDeferred<Unit>().also { stopped = it; if (!copying) finish() }
    }

    private fun finish() { bitmap.recycle(); stopped?.complete(Unit) }

    fun report(): JSONObject {
        check(stopped?.isCompleted == true)
        var since: Long? = null
        var longest = 0L
        samples.forEach { sample ->
            if (sample.blank) {
                if (since == null) since = sample.start
                longest = maxOf(longest, sample.end - since!!)
            } else since = null
        }
        val gap = samples.zipWithNext { a, b -> b.end - a.end }.maxOrNull() ?: 0L
        return JSONObject().put("samples", samples.size).put("copyErrors", errors)
            .put("maxSampleGapMs", gap / 1_000_000.0)
            .put("largeBlankSamples", samples.count { it.blank })
            .put("longestObservedBlankMs", longest / 1_000_000.0)
            .put("conservativeBlankBoundMs", (longest + 2 * gap) / 1_000_000.0)
            .put(if(blankColor == null) "meanNonGreenFraction" else "meanBlankRowFraction", samples.map { it.missing }.average())
            .put("detector", if(blankColor == null) "nonGreen" else "measuredLoadingColorFiveProbes")
            .put("blankColorArgb", blankColor ?: JSONObject.NULL)
            .put("region", JSONArray(listOf(region.left, region.top, region.right, region.bottom)))
            .put("measurement", "PixelCopy_one_in_flight_per_vsync_half_tile_blank_band")
            .put("raw", JSONArray(samples.map { JSONArray(listOf(it.start, it.end, it.blank, it.missing)) }))
    }

    companion object {
        private const val WIDTH = 240
        private const val COLOR_TOLERANCE = 6
    }
}
