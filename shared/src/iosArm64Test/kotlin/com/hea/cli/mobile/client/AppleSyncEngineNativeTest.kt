package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import kotlin.test.*

class AppleSyncEngineNativeTest {
    private suspend fun isolated(block: suspend (String) -> Unit) {
        val root = NSTemporaryDirectory().trimEnd('/') + "/sync-kmp-" + NSUUID().UUIDString
        AppleIO.mkdir(root)
        try { block(root) } finally { AppleIO.remove(root) }
    }

    @Test fun wrapperRetainsIdentityRejectsOtherOwnerAndClosesIdempotently() = runBlocking {
        isolated { root ->
            assertTrue(appleSyncEngineAvailable())
            appleSyncEngineLogs()
            var expected: String? = null
            repeat(3) {
                val engine = startAppleSyncEngine(root)
                try {
                    assertEquals(9, appleSyncEnginePhase())
                    if (expected == null) expected = engine.deviceId else assertEquals(expected, engine.deviceId)
                    assertFalse(engine.request("GET", "config/restart-required").getValue("requiresRestart").jsonPrimitive.boolean)
                    assertFailsWith<IllegalStateException> { startAppleSyncEngine(root + "/other") }
                    val config = engine.request("GET", "config")
                    val gui = config.getValue("gui").jsonObject
                    assertTrue(gui["apiKey"]?.jsonPrimitive?.content.orEmpty().isEmpty())
                    assertTrue(gui["address"]?.jsonPrimitive?.content.orEmpty().isEmpty())
                    assertFailsWith<IllegalStateException> { engine.request("GET", "debug/SECRET") }
                    assertFalse(engine.request("GET", "config/restart-required").getValue("requiresRestart").jsonPrimitive.boolean)
                } finally { engine.close(); engine.close() }
                val diagnostics = appleSyncEngineLogs()
                val rows = diagnostics.getValue("rows").jsonArray
                assertTrue(rows.isNotEmpty(), "real engine lifecycle must retain diagnostic events")
                assertTrue(rows.size <= 128)
                val encoded = diagnostics.toString()
                assertFalse(encoded.contains(root))
                assertFalse(encoded.contains(engine.deviceId))
                assertFalse(encoded.contains("127.0.0.1"))
                assertFalse(encoded.contains("apiKey"))
                assertTrue(rows.any { it.jsonObject["source"]?.jsonPrimitive?.content != "unknown" })
                assertTrue(appleSyncEngineLogs().getValue("rows").jsonArray.isEmpty())
                assertEquals(0, appleSyncEnginePhase())
                assertFailsWith<IllegalStateException> { engine.request("GET", "system/status") }
            }
        }
    }

    @Test fun cancelledStartupReleasesNativeOwnerBeforeNextStart() = runBlocking {
        isolated { root ->
            val starting = launch(Dispatchers.Default) {
                val engine = startAppleSyncEngine(root)
                try { awaitCancellation() } finally { engine.close() }
            }
            delay(50)
            assertTrue(appleSyncEnginePhase() in 0..11)
            starting.cancelAndJoin()
            val reopened = withTimeout(30_000) { startAppleSyncEngine(root) }
            try { assertTrue(reopened.deviceId.isNotEmpty()) } finally { reopened.close() }
        }
    }
}
