package com.hea.cli.mobile.task

import com.hea.cli.common.routing.EndpointRouter
import com.hea.cli.common.routing.NetworkMonitor
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.protocol.common.BinarySink
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.TransferLimits
import com.hea.cli.protocol.filecenter.DownloadCheckpoint
import com.hea.cli.protocol.filecenter.DownloadResult
import com.hea.cli.protocol.filecenter.FileTransferProtocol
import com.hea.cli.protocol.filecenter.UploadRequest
import com.hea.cli.protocol.common.BinarySource
import com.hea.cli.protocol.filecenter.UploadResult

/** The shared transfer engine owns retry, checkpoint and throttling policy. */
interface TransferEngine {
    val scope: AccountScope

    suspend fun download(
        task: TaskRecord,
        sink: BinarySink,
        onProgress: suspend (TaskRecord) -> Unit = {},
    ): Outcome<DownloadResult>

    suspend fun upload(
        task: TaskRecord,
        source: BinarySource,
        request: UploadRequest,
        onProgress: suspend (TaskRecord) -> Unit = {},
    ): Outcome<UploadResult>
}

/** Platform adapter supplies the current route-bound protocol implementation. */
interface TransferProtocolFactory {
    suspend fun forCurrentRoute(): Outcome<FileTransferProtocol>
}

/** Dependencies are explicit so network changes cannot be hidden in a repository. */
data class TransferEngineDependencies(
    val network: NetworkMonitor,
    val router: EndpointRouter,
    val protocol: TransferProtocolFactory,
    val traffic: TrafficController,
)

data class TransferCheckpointUpdate(
    val task: TaskRecord,
    val checkpoint: DownloadCheckpoint?,
    val persisted: Boolean,
)

data class TrafficGrant(val bytes: Long, val throttled: Boolean)

/** Shared token bucket/scheduler. The implementation may combine global, account and job budgets. */
interface TrafficController {
    suspend fun acquire(task: TaskRef, requestedBytes: Long, limits: TransferLimits): TrafficGrant
    suspend fun update(task: TaskRef, limits: TransferLimits)
    suspend fun cancel(task: TaskRef)
}
