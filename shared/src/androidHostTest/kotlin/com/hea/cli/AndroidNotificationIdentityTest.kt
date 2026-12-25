package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.common.session.*
import com.hea.cli.mobile.miniapp.SyncParticipant
import com.hea.cli.mobile.miniapp.SyncWindowSummary
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.UserIdentity
import java.util.Locale
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.*

class AndroidNotificationIdentityTest {
    private val scope = AccountScope(ServerIdentity("id-nas-a"), "id-account")
    private val record = AccountRecord(scope, UserIdentity(scope.userId, "Alex"))
    private val login = AccountSession(record, "session-a", SessionMode.ONLINE)
    private val owner = SyncParticipant(AuthorizationStatus(scope, 1, AuthorizationState.ALLOWED), "Home", "Alex")
    private val peer = owner.copy(grant = owner.grant.copy(scope = AccountScope(ServerIdentity("id-nas-b"), scope.userId)),
        device = "Office")
    private val other = owner.copy(grant = owner.grant.copy(scope = AccountScope(scope.server, "other-id")), account = "Kai")

    @Test fun compactUsesTwoNamesWithoutSplittingSurrogatesOrExposingRawKeys() {
        val label = assertNotNull(NotificationIdentity.of(scope, "  Ab🚀C\n\u202eD ", " Kai\u2069\rHello "))
        assertEquals("Ab🚀… · Kai…", label.compact(4))
        assertEquals("Ab🚀CD · KaiHello", label.full)
        assertNull(NotificationIdentity.of(scope, " id-nas-a ", "Alex"))
        assertNull(NotificationIdentity.of(scope, "  ", "Alex"))
        assertNull(NotificationIdentity.of(scope, "Home", "\n\u2066"))
        assertNull(NotificationIdentity.of(scope, "Home", null))
    }

    @Test fun showOnlyVerifiedContributorsWithCurrentFirstAndNoDuplicateScopes() {
        val status = buildJsonObject {}
        val group = SyncWindowSummary(status, true, listOf(peer, owner, other, peer)).participants(owner)
        assertEquals(listOf(owner, other, peer), group)
        val text = assertNotNull(SyncNoticeText.from(group, Locale.US))
        assertEquals("Home · Alex +2", text.compact)
        assertEquals("Home · Alex\nHome · Kai\nOffice · Alex", text.full)
        assertEquals(listOf(peer), SyncWindowSummary(status, false, listOf(peer, peer)).participants(owner))
        assertNull(SyncNoticeText.from(emptyList(), Locale.US))
        assertNull(SyncNoticeText.from(group + peer.copy(device = null), Locale.US))
    }

    @Test fun currentWithoutFoldersCannotOpenOrBeNamedForAnotherMembersWindow() {
        val view = SyncNoticeOwner(scope, login.generation, { true }, { true })
        view.replace(listOf(peer))
        assertNull(view.ticket)
        assertFalse(view.canOpen(login, null))
        assertFalse(view.canOpen(login, "other"))
        assertEquals("Office · Alex", SyncNoticeText.from(view.actors, Locale.US)?.compact)
        view.replace(listOf(owner, peer))
        val first = assertNotNull(view.ticket)
        assertTrue(view.canOpen(login, first))
        view.replace(listOf(owner, peer))
        assertEquals(first, view.ticket)
        view.replace(listOf(peer))
        assertFalse(view.canOpen(login, first))
        view.replace(listOf(owner))
        assertNotEquals(first, assertNotNull(view.ticket))
        assertFalse(view.canOpen(login, first))
    }

    @Test fun switchReloginAndWindowReplacementInvalidateOldIntentEvenForSameDisplayNames() {
        var open = true
        val view = SyncNoticeOwner(scope, login.generation, { open }, { true })
        view.replace(listOf(owner))
        val first = assertNotNull(view.ticket)
        assertFalse(view.canOpen(login.copy(account = record.copy(scope = peer.grant.scope)), first))
        assertFalse(view.canOpen(login.copy(generation = "session-again"), first))
        assertFalse(view.canOpen(login.copy(mode = SessionMode.OFFLINE), first))
        assertFalse(view.canOpen(login.copy(mode = SessionMode.AUTHENTICATION_REQUIRED), first))
        open = false
        assertFalse(view.valid())
        assertFalse(view.canOpen(login, first))
        view.replace(listOf(owner))
        assertTrue(view.actors.isEmpty())
        assertNull(view.ticket)
        val next = SyncNoticeOwner(scope, login.generation, { true }, { true })
        next.replace(listOf(owner))
        assertFalse(next.canOpen(login, first))
    }

    @Test fun missingMemberLabelRetiresTapUntilTheWholeGroupIsIdentified() {
        val view = SyncNoticeOwner(scope, login.generation, { true }, { true })
        view.replace(listOf(owner, peer))
        val first = assertNotNull(view.ticket)
        view.replace(listOf(owner, peer.copy(device = null)))
        assertNull(view.ticket)
        assertFalse(view.canOpen(login, first))
        view.replace(listOf(owner, peer))
        assertNotEquals(first, assertNotNull(view.ticket))
    }

    @Test fun grantChangesInvalidateWholeSampleUntilNewObservation() {
        var granted = setOf(owner.grant, peer.grant)
        val view = SyncNoticeOwner(scope, login.generation, { true }, { it.grant in granted })
        view.replace(listOf(owner, peer))
        val ticket = assertNotNull(view.ticket)
        granted = setOf(owner.grant, peer.grant.copy(generation = 2))
        assertFalse(view.valid())
        assertFalse(view.canOpen(login, ticket))
        view.replace(listOf(owner, peer))
        assertTrue(view.actors.isEmpty())
        assertNull(view.ticket)
        view.replace(listOf(owner))
        assertTrue(view.canOpen(login, assertNotNull(view.ticket)))
        assertFalse(view.canOpen(login, ticket))
    }
}
