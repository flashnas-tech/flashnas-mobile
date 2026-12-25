package com.hea.cli.mobile.task

import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.session.AccountSession
import com.hea.cli.common.session.SessionMode
import com.hea.cli.mobile.miniapp.SyncParticipant
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID

/** Preserve both halves of the identity in the collapsed line. Never substitute registry keys. */
internal data class NotificationIdentity(val device: String, val account: String) {
    val full get() = "$device · $account"
    fun compact(limit: Int) = "${device.shortName(limit)} · ${account.shortName(limit)}"

    companion object {
        fun of(scope: AccountScope, device: String?, account: String?): NotificationIdentity? {
            val server = device.cleanName().takeUnless { it.isEmpty() || it == scope.server.deviceId } ?: return null
            val user = account.cleanName().takeIf { it.isNotEmpty() } ?: return null
            return NotificationIdentity(server, user)
        }

        private fun String?.cleanName() = orEmpty().filterNot {
            it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' ||
                it == '\u2028' || it == '\u2029'
        }.trim()

        private fun String.shortName(limit: Int): String =
            if (codePointCount(0, length) <= limit) this else take(offsetByCodePoints(0, limit - 1)) + "…"
    }
}

internal data class SyncNoticeText(val compact: String, val full: String) {
    companion object {
        fun from(actors: List<SyncParticipant>, locale: Locale): SyncNoticeText? {
            val labels = actors.map { NotificationIdentity.of(it.grant.scope, it.device, it.account) ?: return null }
            val first = labels.firstOrNull() ?: return null
            val suffix = if (labels.size == 1) "" else " +" + NumberFormat.getIntegerInstance(locale).format(labels.size - 1)
            return SyncNoticeText(first.compact(if (suffix.isEmpty()) 12 else 10) + suffix,
                labels.joinToString("\n") { it.full })
        }
    }
}

/** Main-thread state of one service window. A member can disappear without the service stopping. */
internal class SyncNoticeOwner(
    val scope: AccountScope,
    private val generation: String,
    private val isCurrent: () -> Boolean,
    private val allowed: (SyncParticipant) -> Boolean,
) {
    var actors: List<SyncParticipant> = emptyList()
        private set
    var ticket: String? = null
        private set

    fun active() = isCurrent()
    fun valid() = active() && actors.all(allowed)
    fun replace(next: List<SyncParticipant>) {
        val verified = next.takeIf { active() && it.all(allowed) }.orEmpty()
        if (actors == verified) return
        actors = verified
        ticket = if (actors.firstOrNull()?.grant?.scope == scope &&
            actors.all { NotificationIdentity.of(it.grant.scope, it.device, it.account) != null }
        ) UUID.randomUUID().toString() else null
    }

    fun belongsTo(session: AccountSession) = session.account.scope == scope && session.generation == generation
    fun canOpen(session: AccountSession, requested: String?) = requested != null && requested == ticket &&
        belongsTo(session) && session.mode == SessionMode.ONLINE && valid()
}
