package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The real adaptive shell must keep its rail usable with the drawer closed. */
@RunWith(AndroidJUnit4::class)
class NativeLayoutIntegrationTest {
    @Test fun landscapeClipsClosedDrawerAndPreservesFileNavigation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        fun visible(text: String) = assertTrue(text, device.wait(Until.hasObject(By.text(text)), 30000))
        try {
            device.setOrientationNatural()
            ActivityScenario.launch(MainActivity::class.java).use {
                visible("Personal space")
                // A partly clipped row can report visible outside its clickable area.
                UiScrollable(UiSelector().scrollable(true)).scrollToBeginning(12)
                device.waitForIdle(); instrumentation.uiAutomation.clearCache()
                visible("Acceptance-Files-Rena")
                requireNotNull(device.findObject(By.text("Acceptance-Files-Rena"))).click()
                val opened = device.wait(Until.hasObject(By.desc("Back")), 30000)
                if (!opened) {
                    val directory = instrumentation.targetContext.getExternalFilesDir(null)
                    device.takeScreenshot(File(directory, "native-layout-open-failed.png"))
                    device.dumpWindowHierarchy(File(directory, "native-layout-open-failed.xml"))
                }
                assertTrue(opened)
                visible("Acceptance-Files-Rena")
                device.setOrientationLeft()
                device.waitForIdle()
                listOf("Files", "Photos", "More", "Me").forEach(::visible)
                assertFalse("Closed drawer must not leak into the rail", device.hasObject(By.clazz("android.widget.EditText")))
                visible("Acceptance-Files-Rena")
                device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "native-layout-landscape.png"))
                device.pressBack()
                visible("Personal space")
                device.setOrientationNatural()
                visible("Personal space")
                requireNotNull(device.wait(Until.findObject(By.text("A")), 15000)).click()
                visible("Accounts & computers")
                visible("Sign out of this account")
                device.pressBack()
                visible("Personal space")
            }
        } finally { device.unfreezeRotation() }
    }
}
