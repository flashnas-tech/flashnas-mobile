package com.hea.cli.mobile.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Platform callers capture the account resource, not a lookup of whichever account is active. */
internal fun licenseSessionTransport(
    checkSession: suspend () -> Unit,
    transport: ServerAccountTransport,
): ServerAccountTransport = ServerAccountTransport { method, params, replay ->
    suspend fun check() { currentCoroutineContext().ensureActive(); checkSession() }
    check()
    try { transport.call(method, params, replay).also { check() } }
    catch (error: CancellationException) { throw error }
    catch (error: Exception) { check(); throw error }
}
