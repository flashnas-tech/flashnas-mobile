package com.hea.cli.protocol.syscenter

import com.hea.cli.protocol.common.OperationReceipt
import com.hea.cli.protocol.common.Outcome

interface DeviceProtocol {
    suspend fun status(): Outcome<DeviceStatus>
    suspend fun systemSummary(scopes: Set<SystemScope> = SystemScope.entries.toSet()): Outcome<SystemSummary>
    suspend fun register(activationCode: String): Outcome<OperationReceipt>
    suspend fun accessConfiguration(): Outcome<AccessConfiguration>
    suspend fun updateAccessConfiguration(request: UpdateAccessConfiguration): Outcome<AccessConfiguration>
    suspend fun reboot(): Outcome<OperationReceipt>
    suspend fun shutdown(): Outcome<OperationReceipt>
}
