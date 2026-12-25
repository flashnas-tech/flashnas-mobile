@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.IosPlatformStorage
import platform.Foundation.*
import kotlin.test.*

/** Real Bonjour browser/delegates on the guest main run loop; no product NAS/account. */
class AppleDiscoveryLifecycleTest {
    private fun awaitState(label: String, timeoutSeconds: Double = 40.0, condition: () -> Boolean) {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(timeoutSeconds)
        while (!condition() && deadline.timeIntervalSinceNow > 0) {
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.05))
        }
        assertTrue(condition(), label)
    }

    @Test fun sessionKeepsBonjourAfterPageExitAndRecoversRepublishedPort() {
        assertTrue(NSThread.isMainThread, "Bonjour fixture requires the native test main thread")
        val storage = IosPlatformStorage("discovery-native-${uuid()}"); storage.prepare()
        val logs = IosDiagnosticLogs(storage, IosConsoleOutput { _, _ -> })
        val discovery = IosDiscovery(logs)
        val name = "connectivity-${uuid()}"
        val type = "_flashnas-probe._tcp"
        var service = NSNetService(domain = "local.", type = "$type.", name = name, port = 39021)
        try {
            discovery.configure(type)
            discovery.sessionActive(true)
            discovery.start(type)
            discovery.stop() // Page exit leaves the online session's demand intact.
            service.publish()
            awaitState("session discovers service after page exit") {
                discovery.current().services.any { it.name == name && it.candidate.address.contains(":39021") }
            }
            val network = discovery.networkGeneration
            service.stop()
            awaitState("removed advertisement disappears") { discovery.current().services.none { it.name == name } }
            service = NSNetService(domain = "local.", type = "$type.", name = name, port = 39022)
            service.publish()
            awaitState("same network discovers replacement port") {
                discovery.current().services.any { it.name == name && it.candidate.address.contains(":39022") }
            }
            assertEquals(network, discovery.networkGeneration)
            discovery.foreground(false)
            awaitState("background stops browsing", 2.0) { !discovery.current().browsing }
            discovery.foreground(true)
            awaitState("foreground resumes browser and resolves service") {
                discovery.current().browsing && discovery.current().services.any { it.name == name }
            }
            discovery.sessionActive(false)
            awaitState("no page or session demand stops browsing", 2.0) { !discovery.current().browsing }
        } finally {
            service.stop(); discovery.close()
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.1))
            AppleIO.remove(storage.durable); AppleIO.remove(storage.cache); AppleIO.remove(storage.temporary)
        }
    }
}
