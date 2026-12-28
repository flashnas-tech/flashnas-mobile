package com.hea.cli.mobile.client

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.miniapp.RemovalSyncLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Created from the complete persisted index, never from search results or activeAccount. */
class LocalRemovalPlan internal constructor(
    val server: ServerRecord,
    val wholeDevice: Boolean,
    internal val captured: List<StoredAccount>,
    internal val reviews: Map<AccountScope, LocalRemovalReview>,
    private val deviceAccounts: List<AccountRecord>,
) {
    val accounts: List<AccountRecord> = captured.map { it.session.account }
    fun accountNumber(record: AccountRecord): String? =
        record.disambiguatingNumber(deviceAccounts).takeIf { record in accounts }
    internal val scopes = accounts.map { it.scope }.toSet()
    val counts = accounts.map { reviews.getValue(it.scope).counts(it.scope) }
    fun disconnectsSync(scope: AccountScope) = reviews[scope]?.syncLinks?.isNotEmpty() == true
    val needsTaskConsent = counts.any { it.pendingTasks > 0 }
    val canRemove = reviews.values.all { it.blocker(stopPending = true) == null }
    init {
        require(scopes.size == accounts.size && scopes.all { it.server == server.identity })
        require(wholeDevice || accounts.size == 1)
        require(scopes == reviews.keys && reviews.all { (scope, review) -> review.tasks.all { it.ref.scope == scope } })
    }
}

enum class LocalRemovalIssue { UNCOMMITTED_FILES, SHARED_OWNER, CHANGED, INCOMPLETE, READ_FAILED, SOURCE_UNAVAILABLE, SYNC_DISCONNECT }

data class LocalRemovalResult(
    val removed: Set<AccountScope>,
    val forgotten: ServerIdentity?,
    val disconnected: Set<AccountScope>,
    val problem: LocalRemovalIssue?,
)

/** All calls are serialized with activation by the host. Preflight is read-only. Once
 * confirmed, cancellation cannot strand an authorized account with a missing data root. */
internal class LocalRemoval(
    private val sessions: PersistentAccountSessions,
    private val server: suspend (ServerIdentity) -> ServerRecord?,
    private val inspect: suspend (AccountScope) -> LocalRemovalReview,
    private val stop: suspend (AccountScope) -> Unit,
    private val erase: suspend (AccountScope) -> Unit,
    private val eraseDevice: suspend (ServerIdentity) -> Unit,
    private val unlist: suspend (ServerRecord) -> Unit,
    private val disconnectSync: suspend (StoredAccount, Set<RemovalSyncLink>) -> Unit = { _, links -> check(links.isEmpty()) },
    private val releaseBindings: suspend (AccountScope, String?) -> Unit = { _, _ -> },
) {
    suspend fun plan(device: ServerIdentity, account: AccountScope?): LocalRemovalPlan {
        require(account == null || account.server == device)
        val record = requireNotNull(server(device))
        val all = sessions.accounts().filter { it.scope.server == device }
        val rows = all.filter { account == null || it.scope == account }
        return LocalRemovalPlan(record, account == null, rows, rows.associate { it.scope to read(it.scope) },
            all.map { it.session.account })
    }

    private suspend fun read(scope: AccountScope): LocalRemovalReview = try {
        inspect(scope)
    } catch (cancel: CancellationException) { throw cancel }
    catch (_: Exception) { LocalRemovalReview(issue = LocalRemovalIssue.READ_FAILED) }

    private suspend fun unchanged(plan: LocalRemovalPlan): Boolean {
        val device = plan.server.identity
        val all = sessions.accounts().filter { it.scope.server == device }
        val current = all.filter { plan.wholeDevice || it.scope in plan.scopes }
        return server(device) == plan.server && current.size == plan.captured.size &&
            plan.accounts.all { it.disambiguatingNumber(all.map { row -> row.session.account }) == plan.accountNumber(it) } &&
            plan.captured.all { old -> current.any { it.sameLogin(old) } }
    }

    suspend fun checkForAction(plan: LocalRemovalPlan, scope: AccountScope) {
        check(scope in plan.scopes && unchanged(plan))
        val review = read(scope)
        check(review.issue != LocalRemovalIssue.READ_FAILED && review == plan.reviews[scope])
    }

    suspend fun confirm(plan: LocalRemovalPlan, stopPending: Boolean = false): LocalRemovalResult {
        val device = plan.server.identity
        val removed = mutableSetOf<AccountScope>()
        val disconnected = mutableSetOf<AccountScope>()
        fun failed(issue: LocalRemovalIssue) = LocalRemovalResult(removed.toSet(), null, disconnected.toSet(), issue)
        suspend fun checkAll(): LocalRemovalIssue? {
            if (!unchanged(plan)) return LocalRemovalIssue.CHANGED
            for (scope in plan.scopes) {
                val current = read(scope)
                current.blocker(stopPending)?.let { return it }
                if (current != plan.reviews[scope]) return LocalRemovalIssue.CHANGED
            }
            return null
        }
        try {
            checkAll()?.let { return failed(it) }
            currentCoroutineContext().ensureActive()
            return withContext(NonCancellable) {
                if (!unchanged(plan)) return@withContext failed(LocalRemovalIssue.CHANGED)
                for (scope in plan.scopes) {
                    disconnected += scope
                    stop(scope)
                }
                // Drain every writer and recheck all members before erasing even the first.
                checkAll()?.let { return@withContext failed(it) }
                // Keep login material and local receipts available through the last NAS acknowledgement.
                if (plan.reviews.values.any { it.syncLinks.isNotEmpty() }) {
                    for (old in plan.captured) {
                        val links = plan.reviews.getValue(old.scope).syncLinks
                        if (links.isEmpty()) continue
                        try { disconnectSync(old, links) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { return@withContext failed(LocalRemovalIssue.SYNC_DISCONNECT) }
                    }
                    checkAll()?.let { return@withContext failed(it) }
                }
                for (old in plan.captured) {
                    val scope = old.scope
                    sessions.eraseLocalAccount(old, releaseBindings = {
                        releaseBindings(scope, plan.reviews.getValue(scope).syncBindings)
                    }) { erase(scope) }
                    removed += scope
                }
                if (plan.wholeDevice) {
                    if (server(device) != plan.server) return@withContext failed(LocalRemovalIssue.CHANGED)
                    sessions.eraseLocalDevice(device) { eraseDevice(device) }
                    // Keep a visible, retryable device until every other write succeeded.
                    unlist(plan.server)
                }
                LocalRemovalResult(removed.toSet(), device.takeIf { plan.wholeDevice }, disconnected.toSet(), null)
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { return failed(LocalRemovalIssue.INCOMPLETE) }
    }
}

internal fun StoredAccount.sameLogin(other: StoredAccount) =
    scope == other.scope && session.credential == other.session.credential && session.account == other.session.account
