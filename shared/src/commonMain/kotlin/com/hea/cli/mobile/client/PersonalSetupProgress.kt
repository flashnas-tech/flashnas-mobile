package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** The paths are server-native values, never paths on the phone. */
internal sealed interface PersonalSetupTarget {
    data class Create(val parent: String, val directoryName: String) : PersonalSetupTarget
    data class Existing(val root: String) : PersonalSetupTarget
}

/** In-memory only. A lost response is never permission to repeat a write. */
internal class PersonalSetupProgress {
    private enum class Stage { CHECK_NICKNAME, SUBMIT_FOLDER, CHECK_FOLDER, CHECK_REFUSAL, RESELECT }

    private class Receipt(
        val scope: AccountScope, val generation: String, val target: PersonalSetupTarget, val nickname: String?,
    ) {
        val busy = Mutex()
        var stage = if (nickname == null) Stage.SUBMIT_FOLDER else Stage.CHECK_NICKNAME
    }

    private val pending = MutableStateFlow<Receipt?>(null)
    private fun current(scope: AccountScope, generation: String) =
        pending.value?.takeIf { it.scope == scope && it.generation == generation }

    private val Stage.refreshOnly get() = this != Stage.SUBMIT_FOLDER && this != Stage.RESELECT

    fun awaitingRefresh(scope: AccountScope, generation: String) = current(scope, generation)?.stage?.refreshOnly == true

    fun status(scope: AccountScope, generation: String): PersonalSetupStatus? {
        val receipt = current(scope, generation) ?: return null
        val target = when (val target = receipt.target) {
            is PersonalSetupTarget.Create -> PersonalSetupLocation(target.parent, target.directoryName)
            is PersonalSetupTarget.Existing -> PersonalSetupLocation(target.root, "", existing = true)
        }
        val stage = receipt.stage
        return PersonalSetupStatus(target, stage.refreshOnly, stage == Stage.RESELECT)
    }

    fun lockedTarget(scope: AccountScope, generation: String) = current(scope, generation)?.target
    fun clear() { pending.value = null }

    /** Both callbacks must use the captured session. Refresh applies the verified session and returns its context. */
    suspend fun complete(
        scope: AccountScope, generation: String, api: ServerAccountApi, target: PersonalSetupTarget,
        nickname: String?, refreshOnly: Boolean = false, refresh: suspend () -> JsonObject,
    ) {
        currentCoroutineContext().ensureActive()
        when (target) {
            is PersonalSetupTarget.Existing -> if (target.root.isBlank()) fail("invalid_path")
            is PersonalSetupTarget.Create -> if (target.parent.isBlank() || target.directoryName.isBlank()) fail("invalid_path")
        }
        val observed = pending.value
        val last = observed?.takeIf { it.scope == scope && it.generation == generation }
        if (refreshOnly && last?.stage?.refreshOnly != true) fail("personal_space_required")
        if (last?.stage == Stage.RESELECT && target == last.target) fail("personal_space_reselect")
        val previous = last?.takeUnless { it.stage == Stage.RESELECT }
        val newNickname = nickname?.trim()?.takeIf { it.isNotEmpty() && it != last?.nickname }
        val receipt = previous ?: Receipt(scope, generation, target, newNickname)
        if (target != receipt.target) fail("personal_space_required")
        if (!receipt.busy.tryLock()) fail("busy")

        suspend fun checkSession() {
            currentCoroutineContext().ensureActive()
            if (pending.value !== receipt) throw CancellationException("session_changed")
        }
        suspend fun read(): JsonObject {
            checkSession()
            val context = refresh()
            checkSession()
            validateSessionContext(context, scope)
            return context
        }
        fun done() {
            if (!pending.compareAndSet(receipt, null)) throw CancellationException("session_changed")
        }
        try {
            if (previous == null && !pending.compareAndSet(observed, receipt)) fail("busy")
            checkSession()
            var failure: Exception? = null
            if (receipt.stage == Stage.CHECK_NICKNAME) {
                if (previous == null) {
                    try {
                        api.saveSetupNickname(requireNotNull(receipt.nickname))
                        checkSession()
                        receipt.stage = Stage.SUBMIT_FOLDER
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { failure = error }
                }
                if (receipt.stage == Stage.CHECK_NICKNAME) {
                    val context = read()
                    val root = context["personalRoot"] as? JsonPrimitive
                    if (root?.isString == true && root.content.isNotBlank()) return done()
                    if (context["personalRoot"] != JsonNull) fail("invalid_response")
                    if (context.obj("user").text("nickname") != receipt.nickname) {
                        done()
                        throw failure ?: ClientException("personal_space_required")
                    }
                    receipt.stage = Stage.SUBMIT_FOLDER
                    // An explicit refresh is read-only. The original submission can continue.
                    if (previous != null) fail("personal_space_required")
                    failure = null
                }
            }
            if (receipt.stage == Stage.SUBMIT_FOLDER) {
                checkSession()
                receipt.stage = Stage.CHECK_FOLDER
                try {
                    when (target) {
                        is PersonalSetupTarget.Create -> api.initialize(target.parent, target.directoryName, null)
                        is PersonalSetupTarget.Existing -> api.initializeExisting(target.root, null)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: PersonalSpaceWriteRefused) {
                    if (target is PersonalSetupTarget.Create) receipt.stage = Stage.CHECK_REFUSAL
                    failure = ClientException("permission_denied")
                } catch (error: Exception) { failure = error }
            }
            val context = read()
            val root = context["personalRoot"] as? JsonPrimitive
            if (root?.isString == true && root.content.isNotBlank()) return done()
            // A missing/empty root, a timeout or an ordinary permission error cannot authorize another write.
            if (receipt.stage == Stage.CHECK_REFUSAL && context["personalRoot"] == JsonNull &&
                context.obj("authentication")["state"] == JsonPrimitive("authenticated") &&
                context.obj("user")["role"] == JsonPrimitive("admin") &&
                context.obj("user")["needChangePassword"] == JsonPrimitive(false) &&
                context.obj("user")["userId"] == JsonPrimitive(scope.userId) &&
                context.obj("server")["deviceId"] == JsonPrimitive(scope.server.deviceId)) {
                receipt.stage = Stage.RESELECT
                fail("personal_space_reselect")
            }
            throw failure ?: ClientException("personal_space_required")
        } finally {
            receipt.busy.unlock()
        }
    }
}
