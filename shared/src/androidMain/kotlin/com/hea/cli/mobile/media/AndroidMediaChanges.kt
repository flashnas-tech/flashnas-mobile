package com.hea.cli.mobile.media

import android.content.Context
import android.database.ContentObserver
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Invalidation signal, never an assertion that a selected grant covers the entire library. */
class AndroidMediaChanges(context: Context) {
    private val context = context.applicationContext
    private val resolver = context.applicationContext.contentResolver
    fun observe(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) { trySend(Unit) }
        }
        // Android 10 introduced named external volumes. Register every mounted
        // volume so a secondary SD card does not silently bypass backup
        // invalidation. Volumes can be mounted after this flow starts, so the
        // receiver below refreshes the observer registrations on mount/removal.
        val registered = LinkedHashSet<Uri>()
        fun currentUris(): List<Uri> = if (android.os.Build.VERSION.SDK_INT >= 29) {
            MediaStore.getExternalVolumeNames(context).flatMap { volume ->
                listOf(MediaStore.Images.Media.getContentUri(volume), MediaStore.Video.Media.getContentUri(volume))
            }
        } else {
            listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        }.distinct()
        fun refresh() {
            try { resolver.unregisterContentObserver(observer) } catch (_: RuntimeException) { }
            registered.clear()
            currentUris().forEach { uri ->
                resolver.registerContentObserver(uri, true, observer)
                registered += uri
            }
        }
        try { refresh() } catch (error: RuntimeException) { throw error }
        val volumeReceiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                refresh()
                trySend(Unit)
            }
        }
        val volumeFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addAction(Intent.ACTION_MEDIA_CHECKING)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(context, volumeReceiver, volumeFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        trySend(Unit)
        awaitClose {
            // unregisterContentObserver is observer-wide; one call removes all
            // registrations created above and is safe after partial teardown.
            try { resolver.unregisterContentObserver(observer) } catch (_: RuntimeException) { }
            try { context.unregisterReceiver(volumeReceiver) } catch (_: IllegalArgumentException) { }
        }
    }.conflate()
}
