@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSTemporaryDirectory

class AppleTaskStoreTest {
    private val scope = AccountScope(ServerIdentity("task-test-server"), "test-user")

    private fun root() = NSTemporaryDirectory() + "task-test-${uuid()}"

    private fun request(key: String, account: AccountScope = scope) =
        TaskRequest(account, TaskPayload.RemoteDownload("remote"), key)

    private fun <T> Outcome<T>.value(): T = assertIs<Outcome.Success<T>>(this).value

    @Test
    fun historyRemovalRechecksTerminalStateAndNeverWidensSelection() = runTest {
        val store = AppleTaskStore.open(scope, root())
        try {
            val rows = listOf(TaskState.SUCCEEDED, TaskState.FAILED, TaskState.CANCELLED, TaskState.PAUSED,
                TaskState.RUNNING, TaskState.QUEUED, TaskState.RETRY_SCHEDULED, TaskState.FAILED).mapIndexed { index, state ->
                val original = store.insert(request("history-$index")).value()
                original.copy(state = state, revision = 1).also { store.update(it, 0).value() }
            }
            val selected = rows.dropLast(1).map { it.ref.id }
            store.removeHistory(selected, "FAILED").value()
            assertEquals(rows.toSet() - rows[1], store.list(PageRequest()).value().items.toSet())
            store.removeHistory(selected + List(402) { "unknown-$it" } + selected, "").value()
            assertEquals(rows.drop(3).toSet(), store.list(PageRequest()).value().items.toSet())
        } finally {
            store.close()
        }
    }

    @Test
    fun recordsSurviveReopenWithDedupAndAccountIsolation() = runTest {
        val root = root()
        val first = AppleTaskStore.open(scope, root)
        val record = first.insert(request("key")).value()
        assertEquals(record, first.insert(request("key")).value())
        first.close()
        val reopened = AppleTaskStore.open(scope, root)
        try {
            assertEquals(record, reopened.get(record.ref).value())
            for (other in
                listOf(
                    AccountScope(scope.server, "another-user"),
                    AccountScope(ServerIdentity("another-server"), scope.userId),
                )) {
                val isolated = AppleTaskStore.open(other, root)
                try {
                    assertTrue(isolated.list(PageRequest()).value().items.isEmpty())
                    assertIs<Outcome.Failure>(isolated.get(record.ref))
                    assertIs<Outcome.Failure>(isolated.insert(request("foreign")))
                    assertEquals(other, isolated.insert(request("key", other)).value().ref.scope)
                } finally {
                    isolated.close()
                }
            }
        } finally {
            reopened.close()
        }
    }

    @Test
    fun onlyOneConcurrentClaimCanWinAndStaleWriterCannotOverwritePause() = runTest {
        val store = AppleTaskStore.open(scope, root())
        try {
            val record = store.insert(request("key")).value()
            val results = coroutineScope {
                List(8) { async(Dispatchers.Default) { store.claim(record, 0) } }.awaitAll()
            }
            assertEquals(1, results.count { it is Outcome.Success })
            val claimed = store.get(record.ref).value()!!
            val paused = claimed.copy(state = TaskState.PAUSED, revision = claimed.revision + 1)
            store.update(paused, claimed.revision).value()
            assertIs<Outcome.Failure>(
                store.update(
                    claimed.copy(state = TaskState.SUCCEEDED, revision = claimed.revision + 1),
                    claimed.revision,
                )
            )
            assertEquals(paused, store.get(record.ref).value())
            val changedKey =
                paused.copy(
                    request = paused.request.copy(idempotencyKey = "another"),
                    revision = paused.revision + 1,
                )
            assertIs<Outcome.Failure>(store.update(changedKey, paused.revision))
            assertEquals(paused, store.get(record.ref).value())
        } finally {
            store.close()
        }
    }

    @Test
    fun filteringPagingAndReadyQueueAreBounded() = runTest {
        val store = AppleTaskStore.open(scope, root())
        try {
            val rows = (1..73).map { store.insert(request("key-$it")).value() }
            val future =
                rows[0].copy(
                    state = TaskState.RETRY_SCHEDULED,
                    revision = 1,
                    nextAttemptAtEpochMillis = 500,
                )
            store.update(future, 0).value()
            val paused = rows[1].copy(state = TaskState.PAUSED, revision = 1)
            store.update(paused, 0).value()
            val first = store.list(PageRequest(1, 30)).value()
            val second = store.list(PageRequest(2, 30)).value()
            val third = store.list(PageRequest(3, 30)).value()
            assertEquals(73L, first.totalItems)
            assertEquals(
                73,
                (first.items + second.items + third.items).map { it.ref.id }.toSet().size,
            )
            assertEquals(
                listOf(paused),
                store.list(PageRequest(), setOf(TaskState.PAUSED)).value().items,
            )
            val ready = store.ready(0, 64).value()
            assertEquals(64, ready.size)
            assertTrue(ready.none { it.ref == future.ref || it.ref == paused.ref })
            assertIs<Outcome.Failure>(store.ready(0, 65))
            assertIs<Outcome.Failure>(store.list(PageRequest(perPage = 201)))
        } finally {
            store.close()
        }
    }

    @Test
    fun processRecoveryAndLogoutPreserveExplicitControls() = runTest {
        val root = root()
        var store = AppleTaskStore.open(scope, root)
        val running = store.claim(store.insert(request("running")).value(), 0).value()
        val paused = store.insert(request("paused")).value()
        store.update(paused.copy(state = TaskState.PAUSED, revision = 1), 0).value()
        val cancelled = store.insert(request("cancelled")).value()
        store.update(cancelled.copy(state = TaskState.CANCELLED, revision = 1), 0).value()
        store.close()
        store = AppleTaskStore.open(scope, root)
        try {
            store.releaseInterruptedExecutions().value()
            assertEquals(TaskState.QUEUED, store.get(running.ref).value()!!.state)
            assertEquals(0, store.get(running.ref).value()!!.attempts)
            waitForSessionAuthentication(store).value()
            assertEquals(TaskState.WAITING_AUTHENTICATION, store.get(running.ref).value()!!.state)
            resumeSessionAuthentication(store).value()
            assertEquals(TaskState.PAUSED, store.get(paused.ref).value()!!.state)
            assertEquals(TaskState.CANCELLED, store.get(cancelled.ref).value()!!.state)
            pauseSessionTasks(
                    store,
                    object : TaskNotifications {
                        override suspend fun publish(record: TaskRecord) {}

                        override suspend fun remove(ref: TaskRef) {}
                    },
                )
                .value()
            store.releaseInterruptedExecutions().value()
            assertEquals(TaskState.PAUSED, store.get(running.ref).value()!!.state)
        } finally {
            store.close()
        }
    }

    @Test
    fun concurrentInsertUsesOneDurableDedupKey() = runTest {
        val store = AppleTaskStore.open(scope, root())
        try {
            val records = coroutineScope {
                List(16) { async(Dispatchers.Default) { store.insert(request("same")).value() } }
                    .awaitAll()
            }
            assertEquals(1, records.map { it.ref }.toSet().size)
            assertEquals(1L, store.list(PageRequest()).value().totalItems)
        } finally {
            store.close()
        }
    }

    @Test
    fun corruptRowIsReportedWithoutReturningPartialHistory() = runTest {
        val root = root()
        val store = AppleTaskStore.open(scope, root)
        store.insert(request("corrupt")).value()
        store.close()
        val accountRoot =
            "$root/accounts/${sha256(AppleIO.json(listOf(scope.server.deviceId,scope.userId)).bytesArray())}"
        val connection =
            androidx.sqlite.driver.NativeSQLiteDriver().open("$accountRoot/account.sqlite")
        try {
            val statement = connection.prepare("UPDATE tasks SET json='{}'")
            try {
                statement.step()
            } finally {
                statement.close()
            }
        } finally {
            connection.close()
        }
        val reopened = AppleTaskStore.open(scope, root)
        try {
            assertEquals(
                ProtocolFailure.InvalidResponse("task_store_corrupt"),
                assertIs<Outcome.Failure>(reopened.list(PageRequest())).reason,
            )
        } finally {
            reopened.close()
        }
    }

    @Test
    fun stateObservationEmitsControlChanges() = runTest {
        val store = AppleTaskStore.open(scope, root())
        try {
            val record = store.insert(request("observe")).value()
            assertEquals(TaskState.QUEUED, store.observeState(record.ref).first())
            val observed =
                async(Dispatchers.Default) {
                    store.observeState(record.ref).first { it == TaskState.PAUSED }
                }
            store.update(record.copy(state = TaskState.PAUSED, revision = 1), 0).value()
            assertEquals(
                TaskState.PAUSED,
                withContext(Dispatchers.Default) { withTimeout(5000) { observed.await() } },
            )
        } finally {
            store.close()
        }
    }
}
