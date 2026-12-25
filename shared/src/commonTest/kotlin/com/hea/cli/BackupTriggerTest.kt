package com.hea.cli

import com.hea.cli.mobile.backup.*
import com.hea.cli.mobile.task.NetworkRequirement
import kotlin.test.*

class BackupTriggerTest {
    @Test fun manualStartBypassesOnlyAutomaticChargingRequirement() {
        val saved = BackupConditions(chargingOnly = true, network = NetworkRequirement.WIFI_ONLY)
        val manual = saved.forTrigger(BackupTrigger.MANUAL).toTaskConstraints()
        assertFalse(manual.chargingOnly)
        assertEquals(NetworkRequirement.WIFI_ONLY, manual.network)
        assertTrue(saved.chargingOnly)
        for (trigger in BackupTrigger.entries.filter { it != BackupTrigger.MANUAL }) {
            assertTrue(saved.forTrigger(trigger).toTaskConstraints().chargingOnly)
        }
    }
}
