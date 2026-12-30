package com.hea.cli

import com.hea.cli.common.routing.Endpoint
import com.hea.cli.common.routing.VerifiedRoute
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.mobile.client.TailcatPath
import com.hea.cli.mobile.client.TailcatPathSnapshot
import com.hea.cli.mobile.task.AndroidTaskRoutes
import com.hea.cli.mobile.task.TaskRef
import com.hea.cli.protocol.common.AccessKind
import com.hea.cli.protocol.common.ConnectionPath
import com.hea.cli.protocol.common.EndpointTransport
import com.hea.cli.protocol.common.ServiceEntry
import kotlin.test.*

class TaskNotificationPathTest {
    private val owner = AccountScope(ServerIdentity("nas"), "owner")
    private val ref = TaskRef(owner, "backup")
    private val routes = AndroidTaskRoutes()
    private val native = VerifiedRoute(Endpoint("peer", owner.server,
        ServiceEntry("peer", AccessKind.PUBLIC_NETWORK, ConnectionPath.UNKNOWN, EndpointTransport.TAILCAT)), "cellular")

    @Test fun workingNativeTransferUsesOnlyItsCurrentObservedPath() {
        routes.publish(ref, native)
        assertNull(routes.notificationPath(ref, "cellular"))
        for ((path, expected) in listOf(TailcatPath.DIRECT_IPV6 to ConnectionPath.DIRECT,
                TailcatPath.RELAY to ConnectionPath.RELAY, TailcatPath.UNKNOWN to null)) {
            assertTrue(routes.observePath(ref, TailcatPathSnapshot(owner, native, path)))
            assertEquals(expected, routes.notificationPath(ref, "cellular"))
        }
        val direct = TailcatPathSnapshot(owner, native, TailcatPath.DIRECT_IPV4)
        assertFalse(routes.observePath(ref, direct.copy(scope = owner.copy(userId = "other"))))
        routes.observePath(ref, direct)
        assertNull(routes.notificationPath(ref, "wifi"))
        assertNull(routes.notificationPath(ref.copy(id = "other"), "cellular"))
        routes.publish(ref, native.copy(networkGeneration = "wifi"))
        assertFalse(routes.observePath(ref, direct))
        assertNull(routes.notificationPath(ref, "wifi"))
        routes.clear(ref)
        assertNull(routes.notificationPath(ref, "cellular"))
    }

    @Test fun verifiedHttpTransferKeepsItsOwnPath() {
        for (path in ConnectionPath.entries) {
            val entry = ServiceEntry("https://nas.invalid", AccessKind.PUBLIC_NETWORK, path)
            routes.publish(ref, VerifiedRoute(native.endpoint.copy(entry = entry), "wifi"))
            assertEquals(path.takeUnless { it == ConnectionPath.UNKNOWN }, routes.notificationPath(ref, "wifi"))
        }
    }
}
