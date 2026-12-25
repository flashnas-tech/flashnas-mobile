package com.hea.cli.mobile.storage

import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

internal suspend fun <T> androidIo(block: suspend () -> T): Outcome<T> = withContext(Dispatchers.IO) {
    try { Outcome.Success(block()) }
    catch (error: CancellationException) { throw error }
    catch (_: SecurityException) { Outcome.Failure(ProtocolFailure.PermissionDenied) }
    catch (_: FileNotFoundException) { Outcome.Failure(ProtocolFailure.NotFound) }
    catch (_: IllegalArgumentException) { Outcome.Failure(ProtocolFailure.InvalidInput) }
    catch (_: IOException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: org.json.JSONException) { Outcome.Failure(ProtocolFailure.InvalidResponse("invalid_local_record")) }
    catch (_: java.security.GeneralSecurityException) { Outcome.Failure(ProtocolFailure.Unauthenticated) }
    catch (_: android.system.ErrnoException) { Outcome.Failure(ProtocolFailure.Unavailable) }
    catch (_: android.database.sqlite.SQLiteException) { Outcome.Failure(ProtocolFailure.Unavailable) }
}

internal fun storageKey(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).toHexString()
