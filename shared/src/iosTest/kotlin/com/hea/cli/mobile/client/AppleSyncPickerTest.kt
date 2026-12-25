@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import platform.Foundation.NSURL
import kotlin.test.*

class AppleSyncPickerTest {
    @Test fun timeoutClosesNativeSelectionAndNextChoiceStillWorks() = runTest {
        val main = newSingleThreadContext("picker-timeout-main")
        Dispatchers.setMain(main)
        try { withContext(Dispatchers.Main) {
            var cancellations = 0
            var reply: ((NSURL?) -> Unit)? = null
            val picker = object : IosSyncPicker {
                override fun choose(directory: Boolean, completion: (NSURL?) -> Unit): IosSyncSelection {
                    reply = completion
                    return object : IosSyncSelection {
                        override fun cancel() { cancellations++; completion(null) }
                    }
                }
            }
            val interaction = AppleSyncPickerInteraction(picker, selectionTimeoutMillis = 100)
            assertNull(withTimeout(2000) { interaction.directory() })
            yield()
            assertEquals(1, cancellations)
            val expired = reply!!
            val next = async { interaction.directory() }; yield()
            expired(NSURL.fileURLWithPath("/expired"))
            reply!!(NSURL.fileURLWithPath("/new"))
            assertEquals("/new", next.await()?.path)
            assertEquals(1, cancellations)
        } } finally { Dispatchers.resetMain(); main.close() }
    }

    @Test fun cancelDismissesPickerAndLateDuplicateResultsCannotCompleteNewChoice() = runTest {
        val main = newSingleThreadContext("picker-test-main")
        Dispatchers.setMain(main)
        try { withContext(Dispatchers.Main) {
            val entered = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            var reply: ((NSURL?) -> Unit)? = null
            val native = object : IosSyncPicker {
                override fun choose(directory: Boolean, completion: (NSURL?) -> Unit): IosSyncSelection {
                    assertTrue(directory); reply = completion; entered.complete(Unit)
                    return object : IosSyncSelection { override fun cancel() { cancelled.complete(Unit); completion(null) } }
                }
            }
            val interaction = AppleSyncPickerInteraction(native)
            val first = async { interaction.directory() }
            entered.await(); first.cancelAndJoin(); withTimeout(2000) { cancelled.await() }
            reply!!(NSURL.fileURLWithPath("/late")); reply!!(null)
            val next = async { interaction.directory() }; yield()
            reply!!(NSURL.fileURLWithPath("/selected")); reply!!(NSURL.fileURLWithPath("/duplicate"))
            assertEquals("/selected", next.await()?.path)
        } } finally { Dispatchers.resetMain(); main.close() }
    }
}
