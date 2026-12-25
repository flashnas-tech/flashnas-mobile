package com.hea.cli.mobile.interaction

import android.content.Context
import androidx.core.content.FileProvider
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.mobile.storage.accountShareRoot
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.protocol.common.*
import com.hea.cli.mobile.client.feedbackLogRecord
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun interface AndroidDiagnosticUploader {
    suspend fun upload(scope: AccountScope, bundle: DiagnosticBundle, remark: String): Outcome<OperationReceipt>
}
/** Explicit export only; excludes scan reports, sensitive fields, exception messages and all account data. */
class AndroidDiagnostics(context: Context, private val checkScope: suspend (AccountScope) -> Boolean,
    private val uploader: AndroidDiagnosticUploader? = null) : DiagnosticsInteractions {
    private val context = context.applicationContext
    override suspend fun exportLogs(scope: AccountScope): Outcome<DiagnosticBundle> {
        if (!checkScope(scope)) return Outcome.Failure(ProtocolFailure.PermissionDenied)
        return when (val exported = exportAppLogs(scope)) {
            is Outcome.Failure -> exported
            is Outcome.Success -> exported.value?.let { Outcome.Success(it) } ?: Outcome.Failure(ProtocolFailure.NotFound)
        }
    }

    /** Explicit local export also works before any server account exists. */
    suspend fun exportAppLogs(scope: AccountScope? = null): Outcome<DiagnosticBundle?> = androidIo {
            if (scope != null) check(checkScope(scope))
            val root = File(context.noBackupFilesDir, "mobile-client/app/diagnostics/logs")
            val inputs = listOf("lifecycle.1.jsonl", "lifecycle.jsonl", "runtime.3.jsonl", "runtime.2.jsonl", "runtime.1.jsonl", "runtime.jsonl")
                .map { File(root, it) }.filter { it.isFile && it.length() > 0 }
            if (inputs.isEmpty()) return@androidIo null
            val share = scope?.let { accountShareRoot(context.cacheDir, it) }
                ?: File(context.cacheDir, "mobile-client/share/app-diagnostics")
            if (!share.isDirectory && !share.mkdirs()) throw java.io.IOException()
            val destination = File(share, "diagnostics-${UUID.randomUUID()}.zip")
            try {
                FileOutputStream(destination).use { file -> ZipOutputStream(file).use { zip ->
                    zip.putNextEntry(ZipEntry("events.jsonl"))
                    for (input in inputs) {
                        input.bufferedReader().useLines { lines -> lines.forEach { line ->
                            feedbackLogRecord(line)?.let { safe ->
                                zip.write((safe.toString() + "\n").toByteArray())
                            }
                        } }
                    }
                    zip.closeEntry()
                } }
                DiagnosticBundle(FileProvider.getUriForFile(context, context.packageName + ".hea.files", destination).toString(), destination.length())
            } catch (error: Exception) { destination.delete(); throw error }
        }
    override suspend fun uploadLogs(scope: AccountScope, remark: String): Outcome<OperationReceipt> {
        val remote = uploader ?: return Outcome.Failure(ProtocolFailure.Unavailable)
        require(remark.length <= 2000)
        return when (val result = exportLogs(scope)) { is Outcome.Failure -> result; is Outcome.Success -> remote.upload(scope, result.value, remark) }
    }
}
