package com.hea.cli.mobile.backup

import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.AccountRecord
import com.hea.cli.fs.FsContentVariant
import com.hea.cli.mobile.network.AndroidAccountWire
import com.hea.cli.mobile.network.AuthRequiredException
import com.hea.cli.mobile.network.HttpStatusException
import com.hea.cli.mobile.network.UploadRefused
import com.hea.cli.mobile.network.RemoteRpcException
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.IOException

/** FileCenter adapter for the per-user model/tag/type document. No initialization policy here. */
class AndroidBackupRootRemote(
    private val account: AccountRecord,
    private val wire: AndroidAccountWire,
    private val logger: Logger,
) : BackupRootRemote {
    override val scope = account.scope
    private val directory = RemotePath(com.hea.cli.mobile.client.SpacePaths.personalRoot(account.scope.userId))

    override suspend fun write(roots: BackupRootDocument, replaceExisting: Boolean): Outcome<Unit> {
        if (!validAccount()) return Outcome.Failure(ProtocolFailure.InvalidInput)
        val bytes = roots.json.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_CONFIG_BYTES) return Outcome.Failure(ProtocolFailure.InvalidInput)
        return try {
            val written = wire.uploadSmallFile(directory = directory, fileName = FILE_NAME,
                bytes = bytes, replaceExisting = replaceExisting)
            if (!written.endsWith("/$FILE_NAME")) {
                logger.warn("backup.location_upload_renamed")
                Outcome.Failure(ProtocolFailure.Conflict)
            } else Outcome.Success(Unit)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: UploadRefused) {
            logger.info("backup.location_write_refused", mapOf("reason" to error.code))
            Outcome.Failure(ProtocolFailure.Remote(error.code))
        }
        catch (error: Exception) {
            logger.warn("backup.location_write_uncertain", mapOf("type" to error.javaClass.simpleName))
            Outcome.Failure(failure(error))
        }
    }

    override suspend fun read(): Outcome<BackupRootDocument?> {
        if (!validAccount()) return Outcome.Failure(ProtocolFailure.InvalidInput)
        try {
            logger.debug("backup.location_probe")
            val probe = when (val result = wire.probeUpload(directory, FILE_NAME)) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value
            }
            if (!probe.exists) return Outcome.Success(null)
            if (!probe.complete) return Outcome.Failure(ProtocolFailure.Conflict)
            val content = wire.get("${directory.value}/$FILE_NAME", FsContentVariant.ORIGINAL)
            val bytes = ByteArrayOutputStream()
            val reader = content.source.open(0)
            try {
                if (content.sizeBytes > MAX_CONFIG_BYTES) return Outcome.Failure(ProtocolFailure.InvalidResponse("backup_location_size"))
                while (true) {
                    val chunk = reader.read(4096) ?: break
                    if (chunk.isEmpty()) throw IOException("backup_location_empty_chunk")
                    if (bytes.size() + chunk.size > MAX_CONFIG_BYTES) return Outcome.Failure(ProtocolFailure.InvalidResponse("backup_location_size"))
                    bytes.write(chunk)
                }
            } finally { reader.close() }
            val roots = BackupRootDocument(Json.parseToJsonElement(bytes.toString(Charsets.UTF_8.name())).jsonObject)
            logger.info("backup.location_loaded", mapOf("deviceCount" to roots.json.size.toString()))
            return Outcome.Success(roots)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            logger.warn("backup.location_read_failed", mapOf("type" to error.javaClass.simpleName))
            return Outcome.Failure(failure(error))
        }
    }

    private fun failure(error: Exception): ProtocolFailure = when (error) {
        is AuthRequiredException -> ProtocolFailure.Unauthenticated
        is RemoteRpcException -> ProtocolFailure.Remote(error.code)
        is HttpStatusException -> ProtocolFailure.Remote("http_${error.statusCode}")
        is IllegalArgumentException -> ProtocolFailure.InvalidResponse("backup_location_record")
        is IOException -> ProtocolFailure.Unavailable
        else -> ProtocolFailure.Unknown("backup_location_io")
    }

    private fun validAccount() = account.user.userName.isNotBlank() && account.user.userName !in setOf(".", "..") &&
        '/' !in account.user.userName && '\\' !in account.user.userName && account.user.userName.none(Char::isISOControl)
    private companion object {
        const val FILE_NAME = ".phone_backup_config.json"
        const val MAX_CONFIG_BYTES = 16_384
    }
}
