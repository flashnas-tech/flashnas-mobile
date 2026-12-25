package com.hea.cli

import com.hea.cli.mobile.client.ClientException
import com.hea.cli.mobile.client.isTimelineMethodMissing
import com.hea.cli.mobile.interaction.NotificationAccess
import com.hea.cli.mobile.network.RemoteRpcException
import kotlin.test.*

class MobileInteractionTest {
    @Test fun onlyAnAbsentTimelineMethodAllowsLegacyPaging() {
        assertTrue(isTimelineMethodMissing(RemoteRpcException("-32601", null)))
        assertTrue(isTimelineMethodMissing(ClientException("rpc_failed", "-32601")))
        for (error in listOf(RemoteRpcException("-32602", "-32601"), ClientException("permission_denied", "-32601"),
            ClientException("rpc_failed", "-32000"), java.io.IOException("-32601"), IllegalArgumentException())) {
            assertFalse(isTimelineMethodMissing(error))
        }
    }

    @Test fun onlyAnUnansweredSystemPermissionCanRequestNotifications() {
        assertEquals(NotificationAccess.NOT_REQUESTED, NotificationAccess.resolve(true, false, false, false, false))
        assertEquals(NotificationAccess.DISABLED, NotificationAccess.resolve(true, false, false, true, false))
        assertEquals(NotificationAccess.DISABLED, NotificationAccess.resolve(true, false, false, false, true))
        assertEquals(NotificationAccess.DISABLED, NotificationAccess.resolve(true, true, false, false, false))
        assertEquals(NotificationAccess.DISABLED, NotificationAccess.resolve(false, false, false, false, false))
        assertEquals(NotificationAccess.ALLOWED, NotificationAccess.resolve(true, true, true, false, true))
        assertEquals(NotificationAccess.ALLOWED, NotificationAccess.resolve(false, true, true, false, false))
    }
}
