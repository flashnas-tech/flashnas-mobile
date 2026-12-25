package com.hea.cli.mobile.ui

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.AccountSession
import com.hea.cli.common.session.SessionMode
import com.hea.cli.mobile.client.ClientAccountRole
import com.hea.cli.mobile.client.ClientAlbum
import com.hea.cli.mobile.client.NasTestPlan
import com.hea.cli.mobile.client.P2pConnectionState
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.UserIdentity
import org.junit.Assert.*
import org.junit.Test

class MobileInteractionTest {
    private val scope = AccountScope(ServerIdentity("nas"), "u")
    private val account = AccountRecord(scope, UserIdentity("u", "user"))
    private val session = AccountSession(account, "one", SessionMode.ONLINE)
    private val online = AppModel.State(account = account, activeSession = session, consentAccepted = true)
    private val relogged = online.copy(activeSession = session.copy(generation = "two"))

    @Test fun pageReadKeepsTheLeftEdgeAndNeverReverses() {
        assertNull(pageReadPosition(199, false, false))
        assertNull(pageReadPosition(199, false, true))
        assertEquals(PAGE_PULL_LENGTH, pageReadPosition(199, true, false))
        assertEquals(PAGE_PULL_LENGTH, pageReadPosition(200, true, false))
        for (pull in listOf(false, true)) {
            val start = pageReadPosition(200, pull, false)!!
            assertTrue(start > 0f && pageReadPosition(201, pull, false)!! > start)
            var previous = start
            for (ms in (201L..12000L step 17) + listOf(60000L, 3600000L, Long.MAX_VALUE)) {
                val current = pageReadPosition(ms, pull, false)!!
                assertTrue(current >= previous && current < 1f)
                assertEquals(PAGE_PULL_LENGTH, pageReadPosition(ms, pull, true))
                previous = current
            }
        }
    }

    @Test fun pasteReadsOnlyTheSinglePlainTextItem() {
        for (count in listOf(0, 2, 3)) assertNull(connectionClipboardText(count) { error("unexpected read") })
        assertNull(connectionClipboardText(1) { null })
        assertNull(connectionClipboardText(1) { "  \n" })
        assertEquals("not a link", connectionClipboardText(1) { "not a link" })
        assertEquals("https://example.test/", connectionClipboardText(1) { StringBuilder("https://example.test/") })
    }

    @Test fun allFiveFiltersResetOrdinaryPagesAndReuseTheCurrentSelection() {
        var state = online.copy(mediaPage = 8, mediaMore = true, mediaLoading = true, mediaAppending = true, mediaLoadFailed = true)
        for (filter in listOf(1, 2, 3, 4, 0)) {
            state = state.withMediaFilter(filter)
            assertEquals(filter, state.mediaFilter)
            assertTrue(state.timelineFilterOnly)
            assertEquals(0, state.mediaPage)
            assertFalse(state.mediaMore || state.mediaLoading || state.mediaAppending || state.mediaLoadFailed)
            assertSame(state, state.withMediaFilter(filter))
        }
        assertSame(state, state.withMediaFilter(5))
        assertSame(state, state.withMediaFilter(-1))
        val busy = state.copy(busy = true)
        assertSame(busy, busy.withMediaFilter(1))
        assertFalse(online.copy(cachedSession = true).withMediaFilter(2).timelineFilterOnly)
        assertFalse(online.copy(offlineBrowsing = true).withMediaFilter(2).timelineFilterOnly)
    }

    @Test fun lateTimelineCannotOpenPagesForAnotherQueryOrAccount() {
        assertTrue(online.sameTimeline(online))
        for (other in listOf(relogged, online.withMediaFilter(1), online.copy(timelineRevision = 2),
            online.copy(album = ClientAlbum("album", "album", 3)), online.copy(account = null),
            online.copy(cachedSession = true), online.copy(needsPassword = true))) {
            assertFalse(other.sameTimeline(online))
        }
    }

    @Test fun p2pConfirmationBelongsToThePresentedStatusAndSession() {
        val saved = online.copy(p2pConnection = P2pConnectionState.SAVED)
        assertTrue(saved.acceptsP2p(saved))
        assertFalse(online.acceptsP2p(online))
        assertFalse(saved.copy(p2pWorking = P2pConnectionState.SAVED).acceptsP2p(saved))
        assertFalse(saved.copy(account = null).acceptsP2p(saved))
        assertFalse(saved.copy(needsPassword = true).acceptsP2p(saved))
        assertFalse(saved.copy(activeSession = relogged.activeSession).acceptsP2p(saved))
        for (status in P2pConnectionState.entries) {
            val now = saved.copy(p2pConnection = status)
            assertTrue(now.acceptsP2p(now))
            assertEquals(status == P2pConnectionState.SAVED, now.acceptsP2p(saved))
        }
    }

    @Test fun nasPlanRequiresFreshAdministratorAndTheNamedDeviceForBothDirections() {
        val admin = online.copy(roleSession = session, accountRole = ClientAccountRole.ADMIN)
        for (test in listOf(false, true)) {
            val plan = NasTestPlan("nas", test, 7)
            assertTrue(admin.acceptsNasPlan(session, plan, true))
            assertFalse(admin.acceptsNasPlan(session, plan, false))
            assertFalse(admin.acceptsNasPlan(session, plan.copy(deviceId = "elsewhere"), true))
            for (other in listOf(relogged, admin.copy(accountRole = ClientAccountRole.MEMBER), admin.copy(needsPassword = true),
                admin.copy(consentAccepted = false), admin.copy(cachedSession = true), admin.copy(offlineBrowsing = true))) {
                assertFalse(other.acceptsNasPlan(session, plan, true))
            }
        }
    }

    private fun task(id: String, state: TaskState, owner: AccountScope = scope) = TaskRecord(
        TaskRef(owner, id), TaskRequest(owner, TaskPayload.RemoteDownload(id), id), state, revision = 1)

    @Test fun historyConfirmationOnlyShrinksAndCannotCrossSessions() {
        val failed = task("failed", TaskState.FAILED)
        val done = task("done", TaskState.SUCCEEDED)
        val cancelled = task("cancelled", TaskState.CANCELLED)
        val running = task("running", TaskState.RUNNING)
        val other = task("done", TaskState.SUCCEEDED, AccountScope(ServerIdentity("other"), "u"))
        val otherUser = task("done", TaskState.SUCCEEDED, AccountScope(scope.server, "v"))
        val rows = listOf(failed, done, cancelled, running, other, otherUser)
        val requested = rows.mapTo(mutableSetOf()) { it.ref }
        val current = online.copy(tasks = rows + task("new", TaskState.SUCCEEDED))
        assertEquals(listOf(failed.ref, done.ref, cancelled.ref), current.removableHistory(session, "all", "all", requested))
        assertEquals(listOf(done.ref), current.removableHistory(session, "download", "finished", requested))
        assertTrue(current.removableHistory(session, "upload", "all", requested).isEmpty())
        assertTrue(current.removableHistory(session, "all", "active", requested).isEmpty())
        assertTrue(relogged.copy(tasks = rows).removableHistory(session, "all", "all", requested).isEmpty())
        val remaining = historyForRemoval(listOf(failed.copy(state = TaskState.RUNNING), done), requested)
        assertEquals(listOf(done), remaining)
        assertEquals(listOf(done), historyForRemoval(rows, remaining.mapTo(mutableSetOf()) { it.ref }))
    }
}
