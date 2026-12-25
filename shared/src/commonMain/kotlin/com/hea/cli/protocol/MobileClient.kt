package com.hea.cli.protocol

import com.hea.cli.protocol.ai.AiConversationProtocol
import com.hea.cli.protocol.cloud.CloudAccessProtocol
import com.hea.cli.protocol.filecenter.FileCenterApi
import com.hea.cli.protocol.syscenter.DeviceProtocol
import com.hea.cli.protocol.update.AppUpdateProtocol
import com.hea.cli.protocol.usercenter.AccountProtocol

/** Module composition only; feature code depends on the relevant module interface. */
interface MobileClientProtocols {
    val accounts: AccountProtocol
    val devices: DeviceProtocol
    val cloudAccess: CloudAccessProtocol
    val fileCenter: FileCenterApi
    val ai: AiConversationProtocol
    val updates: AppUpdateProtocol
}
