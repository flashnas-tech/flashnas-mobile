package com.hea.cli.mobile.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.task.TaskState
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject
import java.io.File

/** Cancel only explicitly named failed load fixtures; preserve completed backup evidence. */
@RunWith(AndroidJUnit4::class)
class TransferFixtureCleanupTest {
    @Test fun cancelMemoryFixtures(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = (context.applicationContext as AndroidClientApplication).client
        assertTrue(com.hea.cli.mobile.client.AndroidServerClient(runtime).restore())
        val account = requireNotNull(runtime.currentAccount())
        val before = account.tasks.changes().first()
        val selected = before.filter { it.request.idempotencyKey.startsWith("memory-") &&
            it.state !in setOf(TaskState.SUCCEEDED, TaskState.CANCELLED) }
        selected.forEach { assertTrue(account.taskCenter.cancel(it.ref) is Outcome.Success) }
        val after = account.tasks.changes().first()
        assertTrue(after.filter { it.ref in selected.map { row -> row.ref } }.all { it.state == TaskState.CANCELLED })
        assertEquals(before.filterNot { it.request.idempotencyKey.startsWith("memory-") },
            after.filterNot { it.request.idempotencyKey.startsWith("memory-") })
        File(context.getExternalFilesDir(null), "memory-fixture-cleanup.json").writeText(JSONObject()
            .put("cancelled", selected.size).put("otherTasksUnchanged", true).put("passed", true).toString(2))
    }
}
