package com.hea.cli.fs

import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.filecenter.*

/**
 * Explicit bridge from the independent FileCenter contract to Fs. The bridge
 * owns no URL or JSON-RPC knowledge: a platform wire adapter supplies the
 * route-bound operations and a streaming content reader.
 */
class ProtocolFsRemoteSource(
    override val scope: com.hea.cli.common.scope.AccountScope,
    private val metadata: ProtocolFsMetadata,
    private val contentReader: suspend (AccessPath, FsContentVariant) -> Outcome<RemoteContent>,
    private val deleteRemote: suspend (List<AccessPath>, Boolean) -> Outcome<FsMutationReceipt>,
    private val restoreRemote: suspend (List<AccessPath>, Boolean) -> Outcome<FsMutationReceipt>,
) : FsRemoteSource {
    override suspend fun directory(path: AccessPath, options: FsListOptions) = metadata.list(path, options)
    override suspend fun stat(path: AccessPath) = metadata.stat(path)

    override suspend fun read(path: AccessPath, variant: FsContentVariant): FsResult<FsRead<RemoteContent>> =
        when (val result = contentReader(path.normalized(), variant)) {
            is Outcome.Failure -> FsResult.Failure(FsError.RemoteFailure(result.reason.code()))
            is Outcome.Success -> FsResult.Success(FsRead(
                value = result.value,
                source = FsSource.REMOTE,
                cachedAtEpochMillis = 0L,
                stale = false,
            ))
        }

    override suspend fun delete(paths: List<AccessPath>, permanent: Boolean): FsResult<FsMutationReceipt> =
        deleteRemote(paths, permanent).toFsResult()

    override suspend fun restore(paths: List<AccessPath>, overwrite: Boolean): FsResult<FsMutationReceipt> =
        restoreRemote(paths, overwrite).toFsResult()

    private fun Outcome<FsMutationReceipt>.toFsResult(): FsResult<FsMutationReceipt> = when (this) {
        is Outcome.Failure -> FsResult.Failure(FsError.RemoteFailure(reason.code()))
        is Outcome.Success -> FsResult.Success(value)
    }

    private fun com.hea.cli.protocol.common.ProtocolFailure.code(): String = when (this) {
        com.hea.cli.protocol.common.ProtocolFailure.Unauthenticated -> "unauthenticated"
        com.hea.cli.protocol.common.ProtocolFailure.PermissionDenied -> "permission_denied"
        com.hea.cli.protocol.common.ProtocolFailure.NotFound -> "not_found"
        com.hea.cli.protocol.common.ProtocolFailure.Conflict -> "conflict"
        com.hea.cli.protocol.common.ProtocolFailure.InvalidInput -> "invalid_input"
        com.hea.cli.protocol.common.ProtocolFailure.Unavailable -> "unavailable"
        com.hea.cli.protocol.common.ProtocolFailure.Timeout -> "timeout"
        com.hea.cli.protocol.common.ProtocolFailure.Cancelled -> "cancelled"
        is com.hea.cli.protocol.common.ProtocolFailure.Remote -> code
        is com.hea.cli.protocol.common.ProtocolFailure.InvalidResponse -> "invalid_response"
        is com.hea.cli.protocol.common.ProtocolFailure.Unknown -> diagnosticCode ?: "unknown"
    }
}
