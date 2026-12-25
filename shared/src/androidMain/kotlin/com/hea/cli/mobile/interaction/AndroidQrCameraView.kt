package com.hea.cli.mobile.interaction

import android.content.Context
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.PlanarYUVLuminanceSource
import com.hea.cli.mobile.client.decodeQrSource
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Native camera adapter. UI owns permission and lifecycle; decoding stays on one worker. */
class AndroidQrCameraView(context: Context) : FrameLayout(context) {
    private val previewView = PreviewView(context).also { addView(it, LayoutParams(-1, -1)) }
    private val executor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private val preview = Preview.Builder().build()
    private val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
    private var stopped = false
    private val delivered = AtomicBoolean(false)
    fun start(owner: LifecycleOwner, onCode: (String) -> Unit, onError: () -> Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                provider = future.get()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                analysis.setAnalyzer(executor) { frame ->
                    try {
                        if (!delivered.get()) {
                            val plane = frame.planes[0]
                            val buffer = plane.buffer.duplicate()
                            val base = buffer.position()
                            val bytes = ByteArray(frame.width * frame.height)
                            for (y in 0 until frame.height) for (x in 0 until frame.width)
                                bytes[y * frame.width + x] = buffer.get(base + y * plane.rowStride + x * plane.pixelStride)
                            val source = PlanarYUVLuminanceSource(bytes, frame.width, frame.height, 0, 0, frame.width, frame.height, false)
                            val text = decodeQrSource(source)
                            if (text != null && delivered.compareAndSet(false, true)) post { if (!stopped) onCode(text) }
                        }
                    } catch (_: Exception) { /* A single incomplete frame must not terminate scanning. */ }
                    finally { frame.close() }
                }
                provider!!.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: Exception) { if (!stopped) onError() }
        }, ContextCompat.getMainExecutor(context))
    }
    fun stop() {
        stopped = true
        analysis.clearAnalyzer()
        provider?.unbind(preview, analysis)
        executor.shutdown()
    }
}
