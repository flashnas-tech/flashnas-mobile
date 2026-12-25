package com.hea.cli.mobile.client

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject

/** A verified nickname refresh can update the display fields between the two setup writes. */
internal fun ClientSession.sameSetupSession(active: ClientSession): Boolean =
    active.copy(presentation = presentation) == this

/** The common progress tracker only sees context already verified and accepted by this iOS session. */
internal suspend fun readIosSetupContext(
    checkSession: () -> Unit,
    verify: suspend () -> JsonObject,
    accept: suspend (JsonObject) -> Unit,
): JsonObject {
    suspend fun checkOwner() {
        currentCoroutineContext().ensureActive()
        checkSession()
    }
    checkOwner()
    val result = verify()
    checkOwner()
    accept(result)
    checkOwner()
    return result.obj("context")
}
