package com.hea.cli.mobile.ui

// Standalone Android drawing adapter. Place in your own package.
// Copy the selected clips/ and rigs/ entries under assets/motion/.
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.AssetManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import com.hea.cli.mobile.client.FlightPalette
import android.view.animation.LinearInterpolator
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.min

private typealias Channels = Map<String, FloatArray>

class FlashMotion private constructor(
    val width: Float, val height: Float, val durationMs: Long,
    val loop: Boolean, val poster: Float, private val roots: List<Node>
) {
    private interface Node { fun paint(canvas: Canvas, t: Float) }

    private class Part(val rest: FloatArray, val keys: Channels, val children: List<Node>) : Node {
        private fun at(key: String, t: Float, fallback: Float = 0f): Float {
            val a = keys[key] ?: return fallback
            if (t <= a[0]) return a[1]
            var i = 2
            while (i < a.size) {
                if (t <= a[i]) {
                    val u = (t - a[i-2]) / (a[i] - a[i-2])
                    return a[i-1] + (a[i+1] - a[i-1]) * u * u * (3f - 2f * u)
                }
                i += 2
            }
            return a.last()
        }
        override fun paint(canvas: Canvas, t: Float) {
            val alpha = rest[5] * at("o",t,1f)
            val s = at("s",t,1f)
            val sx = rest[3]*s*at("sx",t,1f)
            val sy = rest[4]*s*at("sy",t,1f)
            if (alpha <= 0.0001f || abs(sx) < 0.0001f || abs(sy) < 0.0001f) return
            val save = canvas.save()
            canvas.translate(rest[0]+at("x",t),rest[1]+at("y",t))
            canvas.rotate(rest[2]+at("r",t))
            canvas.scale(sx,sy)
            if (alpha < 1f) canvas.saveLayerAlpha(null,(alpha*255f+0.5f).toInt())
            for (i in children.indices) children[i].paint(canvas,t)
            canvas.restoreToCount(save)
        }
    }
    private class Mark(val path: Path, val ink: Paint) : Node {
        override fun paint(canvas: Canvas, t: Float) = canvas.drawPath(path,ink)
    }
    fun draw(canvas: Canvas, boxWidth: Float, boxHeight: Float, progress: Float) {
        if (boxWidth <= 0f || boxHeight <= 0f) return
        val save = canvas.save()
        val scale = min(boxWidth/width,boxHeight/height)
        canvas.translate((boxWidth-width*scale)/2,(boxHeight-height*scale)/2)
        canvas.scale(scale,scale)
        canvas.clipRect(0f,0f,width,height)
        val t = progress.coerceIn(0f,1f)*1000f
        for (i in roots.indices) roots[i].paint(canvas,t)
        canvas.restoreToCount(save)
    }
    companion object {
        private val token = Regex("""[MLCZ]|-?\d+(?:\.\d+)?""")
        private fun geometry(d: String): Path {
            val a = token.findAll(d).iterator()
            fun n() = a.next().value.toFloat()
            return Path().apply {
                fillType = Path.FillType.EVEN_ODD
                while (a.hasNext()) when (a.next().value) {
                    "M" -> moveTo(n(),n())
                    "L" -> lineTo(n(),n())
                    "C" -> cubicTo(n(),n(),n(),n(),n(),n())
                    "Z" -> close()
                    else -> error("Invalid motion drawing")
                }
            }
        }
        private fun ink(row: JSONArray, palette: FlightPalette?) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            fun rgb(hex: String, gradient: Boolean) = Color.parseColor("#" + (palette?.color(hex, gradient) ?: hex))
            val gradient = row.optJSONArray(2)
            if (gradient != null) {
                val stops = IntArray(gradient.length()-4) { rgb(gradient.getString(it+4), true) }
                shader = LinearGradient(gradient.num(0),gradient.num(1),gradient.num(2),gradient.num(3),
                    stops,null,Shader.TileMode.CLAMP)
            } else color = rgb(row.getString(2), false)
            alpha = (row.num(4)*255f+0.5f).toInt().coerceIn(0,255)
            if (row.num(3) > 0) {
                style = Paint.Style.STROKE
                strokeWidth = row.num(3)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        }
        private fun JSONArray.num(i: Int) = getDouble(i).toFloat()
        private fun JSONObject.channels(id: String): Channels {
            val c = optJSONObject(id) ?: return emptyMap()
            return c.keys().asSequence().associateWith { name ->
                val values = c.getJSONArray(name)
                require(values.length() >= 2 && values.length()%2 == 0)
                FloatArray(values.length()) { values.num(it) }
            }
        }
        private fun parse(row: JSONArray, prefix: String, tracks: JSONObject, palette: FlightPalette?): Node {
            val key = row.getString(0)
            if (key == "p") return Mark(geometry(row.getString(1)),ink(row, palette))
            val base = row.getJSONArray(1)
            val body = row.getJSONArray(2)
            return Part(FloatArray(6) { base.num(it) }, tracks.channels("$prefix.$key"),
                List(body.length()) { parse(body.getJSONArray(it),prefix,tracks,palette) })
        }

        // Read trusted local files once, outside the animation and UI drawing loop.
        fun load(assets: AssetManager, id: String, palette: FlightPalette? = null): FlashMotion {
            require(Regex("[a-z-]+").matches(id))
            fun read(file: String) = assets.open("motion/$file.json").bufferedReader().use { it.readText() }
            val clip = JSONObject(read("clips/$id"))
            val layers = clip.getJSONArray("layers")
            val tracks = clip.getJSONObject("tracks")
            val drawings = mutableMapOf<String,JSONArray>()
            val nodes = List(layers.length()) { i ->
                val row = layers.getJSONArray(i)
                val name = row.getString(0)
                val key = row.getString(1)
                val art = drawings.getOrPut(name) { JSONArray(read("rigs/$name")) }
                Part(FloatArray(6) { row.num(it+2) }, tracks.channels(key), listOf(parse(art,key,tracks,palette)))
            }
            val w = clip.getInt("w").toFloat()
            val h = clip.getInt("h").toFloat()
            val duration = clip.getLong("ms")
            require(w > 0f && h > 0f && duration > 0L)
            return FlashMotion(w,h,duration,clip.getBoolean("loop"),clip.getInt("still")/1000f,nodes)
        }
    }
}

// Optional host (API 24+). Give it an explicit size. The business owner removes
// this view on success, failure, cancellation or navigation. Do not await its end.
class FlashMotionView(context: Context) : View(context) {
    private var clip: FlashMotion? = null
    internal var onProgress: ((Float) -> Unit)? = null
    internal var onFirstFrame: (() -> Unit)? = null
    private var frameDrawn = false
    private var playhead = 0f
        set(value) { field = value; onProgress?.invoke(value) }
    private var motionAllowed = true
    private var visibleToUser = false
    private val ticker = ValueAnimator.ofFloat(0f,1f).apply {
        interpolator = LinearInterpolator()
        addUpdateListener { playhead = it.animatedFraction; invalidate() }
    }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun show(item: FlashMotion, allowMotion: Boolean = true) {
        if (clip === item && motionAllowed == allowMotion) return
        ticker.cancel()
        clip = item
        frameDrawn = false
        motionAllowed = allowMotion
        playhead = if (allowMotion) 0f else item.poster
        updateAnimation()
        invalidate()
    }
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleToUser = isVisible
        updateAnimation()
    }
    private fun updateAnimation() {
        val item = clip ?: return
        if (!motionAllowed || (android.os.Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            ticker.cancel()
            playhead = item.poster
            invalidate()
            return
        }
        if (!visibleToUser || !isAttachedToWindow) {
            if (ticker.isStarted) ticker.pause()
            return
        }
        if (ticker.isPaused) { ticker.resume(); return }
        if (ticker.isStarted || (!item.loop && playhead >= 1f)) return
        ticker.duration = item.durationMs
        ticker.repeatCount = if (item.loop) ValueAnimator.INFINITE else 0
        ticker.start()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); updateAnimation() }
    override fun onDetachedFromWindow() {
        ticker.cancel()
        visibleToUser = false
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val item = clip ?: return
        if (width <= 0 || height <= 0) return
        item.draw(canvas,width.toFloat(),height.toFloat(),playhead)
        if (!frameDrawn) {
            frameDrawn = true
            onFirstFrame?.invoke()
        }
    }
}
