package com.hea.cli.mobile.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Foreground recording only. Host stops/cancels on background; no hidden microphone service. */
class AndroidAudioRecorder(context: Context, private val content: AndroidContentAccess, private val checkOpen: () -> Unit) {
    private val context = context.applicationContext
    private val mutex = Mutex()
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow<ContentRef?>(null)
    val completed = mutable.asStateFlow()
    @Volatile private var limitReached = false
    suspend fun start(maxDurationMillis: Int = 5 * 60_000): Outcome<Unit> = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        checkOpen(); require(maxDurationMillis in 1..30 * 60_000)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return@withContext Outcome.Failure(ProtocolFailure.PermissionDenied)
        if (recorder != null) return@withContext Outcome.Failure(ProtocolFailure.Conflict)
        val output = File(content.locations.mediaWork.value, UUID.randomUUID().toString() + ".m4a")
        @Suppress("DEPRECATION") val native = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            mutable.value = null; limitReached = false
            native.setAudioSource(MediaRecorder.AudioSource.MIC); native.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            native.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); native.setAudioSamplingRate(48_000); native.setAudioEncodingBitRate(96_000)
            native.setMaxDuration(maxDurationMillis); native.setMaxFileSize(32L * 1024 * 1024); native.setOutputFile(output.absolutePath)
            native.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                    if (recorder === native) {
                        limitReached = true
                        scope.launch { if (recorder === native) stop() }
                    }
                }
            }
            native.setOnErrorListener { _, _, _ -> scope.launch { if (recorder === native) cancel() } }
            native.prepare(); native.start(); recorder = native; file = output
            Outcome.Success(Unit)
        } catch (_: Exception) { native.release(); output.delete(); Outcome.Failure(ProtocolFailure.Unavailable) }
    } }
    suspend fun stop(): Outcome<ContentRef> = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        checkOpen()
        val native = recorder ?: return@withContext mutable.value?.let { Outcome.Success(it) } ?: Outcome.Failure(ProtocolFailure.Conflict)
        val output = requireNotNull(file)
        try {
            try { native.stop() } catch (error: RuntimeException) { if (!limitReached) throw error }
            if (output.length() == 0L) throw java.io.IOException()
            val retriever = android.media.MediaMetadataRetriever()
            try { retriever.setDataSource(output.absolutePath); require(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { it > 0 } == true) }
            finally { retriever.release() }
            content.reference(output).also { mutable.value = it }.let { Outcome.Success(it) }
        }
        catch (_: Exception) { output.delete(); Outcome.Failure(ProtocolFailure.Unavailable) }
        finally { native.release(); recorder = null; file = null }
    } }
    suspend fun cancel() = mutex.withLock { withContext(Dispatchers.Main.immediate) {
        try { recorder?.stop() } catch (_: RuntimeException) { }
        recorder?.release(); recorder = null; file?.delete(); file = null
    } }
    suspend fun close() { cancel(); scope.cancel() }
}
