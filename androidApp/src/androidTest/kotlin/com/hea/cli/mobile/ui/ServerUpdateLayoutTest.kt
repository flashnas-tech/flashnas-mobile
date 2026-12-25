package com.hea.cli.mobile.ui

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Render the production update container; no NAS requests or update installation. */
@RunWith(AndroidJUnit4::class)
class ServerUpdateLayoutTest {
    @Test fun updatePaneMeasuresLongContentWithoutNestedScrollCrash() {
        val ins=InstrumentationRegistry.getInstrumentation()
        val device=UiDevice.getInstance(ins)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for(compact in listOf(true,false)) {
                scenario.onActivity { activity -> activity.setContent {
                    MaterialTheme {
                        AppWindow(folds=emptyList(),selected=0,onSelect={},computer="fixture",twoPane=false,showNavigation=false) {
                            CompositionLocalProvider(LocalCompactNavigation provides compact) {
                                ServerUpdatePane({}) { Text("Update layout fixture $compact");repeat(60){Text("Component $it")}}
                            }
                        }
                    }
                }}
                assertNotNull(device.wait(Until.findObject(By.text("Update layout fixture $compact")),10000))
                device.waitForIdle()
            }
        }
    }
}
