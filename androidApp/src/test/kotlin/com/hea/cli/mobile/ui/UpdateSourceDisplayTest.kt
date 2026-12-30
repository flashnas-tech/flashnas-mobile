package com.hea.cli.mobile.ui

import com.hea.cli.mobile.client.AppUpdatePresentation
import com.hea.cli.mobile.client.AppUpdateStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSourceDisplayTest {
    @Test fun localApkRequiresAnOutstandingRequestFromTheCurrentTestSession() {
        assertTrue(acceptsLocalTestApk(true, 4L, 4L))
        assertFalse(acceptsLocalTestApk(false, 4L, 4L))
        assertFalse(acceptsLocalTestApk(true, null, 4L))
        assertFalse(acceptsLocalTestApk(true, 4L, 6L))
    }

    @Test fun aboutKeepsTheSettingsChoiceThroughChecksDownloadsAndFallbacks() {
        val sites = listOf("r2", "vps")
        for (selected in listOf("auto") + sites) {
            assertEquals(selected, downloadSourceSelection(selected, sites))
            for (stage in AppUpdateStage.entries) {
                for (resolved in sites + listOf(null)) {
                    val update = AppUpdatePresentation(stage, source = resolved)
                    assertEquals(selected, update.aboutSource(true, selected, sites))
                    assertEquals(resolved, update.aboutSource(false, selected, sites))
                }
            }
        }
    }

    @Test fun changingChannelsDoesNotDisplayThePreviousMirror() {
        val update = AppUpdatePresentation(AppUpdateStage.CURRENT, source = "vps")
        val test = listOf("r2", "vps")
        val main = listOf("r2")
        assertEquals("vps", update.aboutSource(true, "vps", test))
        assertNull(update.aboutSource(true, "auto", emptyList()))
        assertEquals("r2", update.aboutSource(true, "vps", main))
        assertEquals("r2", update.aboutSource(true, "auto", main))
        assertEquals("r2", update.aboutSource(true, "github", main))
        assertEquals("auto", update.aboutSource(true, "auto", test))
    }

    @Test fun disabledSourcesUseOneMessageAndConnectionFailuresKeepTheSelection() {
        val disabled = AppUpdatePresentation(AppUpdateStage.FAILED, error = "source_disabled")
        val source = disabled.aboutSource(true, "auto", emptyList())
        assertNull(source)
        assertFalse(disabled.showUpdateFailure(true, source))
        assertTrue(disabled.showUpdateFailure(false, source))
        val unavailable = disabled.copy(error = "source_unavailable", source = "r2")
        val automatic = unavailable.aboutSource(true, "auto", listOf("r2", "vps"))
        assertEquals("auto", automatic)
        assertTrue(unavailable.showUpdateFailure(true, automatic))
        assertTrue(disabled.copy(error = "update_integrity").showUpdateFailure(true, null))
    }
}
