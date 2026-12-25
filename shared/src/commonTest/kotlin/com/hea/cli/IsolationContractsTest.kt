package com.hea.cli

import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.common.scope.ServerRecord
import com.hea.cli.mobile.task.TaskPayload
import com.hea.cli.mobile.task.TaskRecord
import com.hea.cli.mobile.task.TaskRef
import com.hea.cli.mobile.task.TaskRequest
import com.hea.cli.mobile.task.TaskState
import com.hea.cli.protocol.common.UserIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class IsolationContractsTest {
    private val server = ServerIdentity("device-a")
    private val scope = AccountScope(server, "user-a")

    @Test
    fun renamingNeverChangesTheIsolationKey() {
        val original = ServerRecord(server, "old-access", "Home")
        assertEquals(original.identity, original.copy(accessName = "new-access").identity)
        val account = AccountRecord(scope, UserIdentity("user-a", "old-name"))
        assertEquals(account.scope, account.copy(user = UserIdentity("user-a", "new-name")).scope)
    }

    @Test
    fun sameUserOnAnotherServerAndAnotherUserOnSameServerAreIsolated() {
        assertNotEquals(scope, AccountScope(ServerIdentity("device-b"), "user-a"))
        assertNotEquals(scope, AccountScope(server, "user-b"))
        assertFailsWith<IllegalArgumentException> { ServerIdentity(" ") }
        assertFailsWith<IllegalArgumentException> { AccountScope(server, "") }
        assertFailsWith<IllegalArgumentException> {
            AccountRecord(scope, UserIdentity("user-b", "same-display-name"))
        }
    }

    @Test
    fun persistedTaskCannotCarryAnotherAccountsPayload() {
        val request = TaskRequest(scope, TaskPayload.RemoteDownload("nas-job"), "dedup-key")
        assertFailsWith<IllegalArgumentException> {
            TaskRecord(
                ref = TaskRef(AccountScope(server, "user-b"), "local-job"),
                request = request,
                state = TaskState.QUEUED,
                revision = 0,
            )
        }
    }
}
