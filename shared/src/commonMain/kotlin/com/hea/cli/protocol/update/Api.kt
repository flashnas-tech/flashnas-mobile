package com.hea.cli.protocol.update

import com.hea.cli.protocol.common.BinarySink
import com.hea.cli.protocol.common.OperationReceipt
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.TransferProgress

interface AppUpdateProtocol {
    suspend fun check(currentVersion: String, platform: String): Outcome<AvailableUpdate?>
    suspend fun download(
        update: AvailableUpdate,
        sink: BinarySink,
        onProgress: (TransferProgress) -> Unit = {},
    ): Outcome<OperationReceipt>
}
