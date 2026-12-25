@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import platform.Foundation.NSURL
import kotlin.coroutines.resume

/** UI-only bridge. Implementations call completion once, on the main thread. */
interface IosSyncSelection { fun cancel() }
interface IosSyncPicker {
    fun choose(directory: Boolean, completion: (NSURL?) -> Unit): IosSyncSelection
}

internal class AppleSyncPickerInteraction(private val picker: IosSyncPicker,
    private val selectionTimeoutMillis: Long = 10 * 60_000L) : AppleSyncInteraction {
    init { require(selectionTimeoutMillis > 0) }
    private suspend fun choose(directory: Boolean): NSURL? = withContext(Dispatchers.Main.immediate) {
        withTimeoutOrNull(selectionTimeoutMillis) { suspendCancellableCoroutine { continuation ->
            var finished = false
            val selection = picker.choose(directory) { url ->
                if (!finished) { finished = true; continuation.resume(url) }
            }
            continuation.invokeOnCancellation {
                CoroutineScope(Dispatchers.Main.immediate).launch { selection.cancel() }
            }
        } }
    }
    override suspend fun directory() = choose(true)
    override suspend fun importFile(root: String, checkCurrent: () -> Unit): Boolean {
        val source = choose(false) ?: return false
        checkCurrent()
        return AppleSyncCopy.fromSelection(source, NSURL.fileURLWithPath(root), checkCurrent)
    }
    override suspend fun exportFile(path: String, checkCurrent: () -> Unit): Boolean {
        val directory = choose(true) ?: return false
        checkCurrent()
        return AppleSyncCopy.toSelection(NSURL.fileURLWithPath(path), directory, checkCurrent)
    }
}
