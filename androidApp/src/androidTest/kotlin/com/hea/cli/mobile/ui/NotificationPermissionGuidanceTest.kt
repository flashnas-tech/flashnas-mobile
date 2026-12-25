package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.hea.cli.mobile.interaction.AndroidActivityGateway
import com.hea.cli.mobile.shared.R
import com.hea.cli.mobile.task.AndroidTaskNotifications
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run on the retained acceptance emulator with notification permission explicitly revoked.
 * Restores the onboarding preference; never clears product/account data. */
@RunWith(AndroidJUnit4::class)
class NotificationPermissionGuidanceTest {
    @Test fun declineContinuesOnceThenAllowAndGrantedDoesNotPrompt(): Unit = runBlocking {
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        val device = UiDevice.getInstance(ins)
        val prefs = context.getSharedPreferences("notification-guidance", android.content.Context.MODE_PRIVATE)
        val existed = prefs.contains("shown"); val shown = prefs.getBoolean("shown", false)
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        assertFalse("Revoke notification permission before running", AndroidTaskNotifications.permissionState(context).enabled)
        try {
            prefs.edit().remove("shown").commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var gateway: AndroidActivityGateway
                lateinit var localized: android.content.Context
                scenario.onActivity { activity ->
                    localized = activity
                    gateway = MainActivity::class.java.getDeclaredField("gateway").apply { isAccessible = true }.get(activity) as AndroidActivityGateway
                }
                val first = jobs.async { gateway.offerTransferNotifications(); true }
                requireNotNull(device.wait(Until.findObject(By.text(localized.getString(R.string.hea_notification_later))), 5000)).click()
                assertTrue(withTimeout(5000) { first.await() })
                assertTrue(prefs.getBoolean("shown", false))
                withTimeout(5000) { jobs.async { gateway.offerTransferNotifications() }.await() }
                assertFalse(device.hasObject(By.text(localized.getString(R.string.hea_notification_prompt))))
                assertFalse(AndroidTaskNotifications.permissionState(context).enabled)
                scenario.onActivity { gateway.openNotificationSettings() }
                assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings")), 5000))
                device.pressBack()
            }
            acceptOpensSystemPermissionAndGrantedDoesNotPrompt()
        } finally {
            jobs.cancel()
            prefs.edit().apply { if(existed) putBoolean("shown", shown) else remove("shown") }.commit()
        }
    }

    private suspend fun acceptOpensSystemPermissionAndGrantedDoesNotPrompt() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val context = ins.targetContext
        val device = UiDevice.getInstance(ins)
        val prefs = context.getSharedPreferences("notification-guidance", android.content.Context.MODE_PRIVATE)
        val existed = prefs.contains("shown"); val shown = prefs.getBoolean("shown", false)
        val jobs = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        assertFalse("Revoke notification permission before running", AndroidTaskNotifications.permissionState(context).enabled)
        try {
            prefs.edit().remove("shown").commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var gateway: AndroidActivityGateway
                lateinit var localized: android.content.Context
                scenario.onActivity { activity ->
                    localized = activity
                    gateway = MainActivity::class.java.getDeclaredField("gateway").apply { isAccessible = true }.get(activity) as AndroidActivityGateway
                }
                val offered = jobs.async { gateway.offerTransferNotifications() }
                requireNotNull(device.wait(Until.findObject(By.text(localized.getString(R.string.hea_notification_enable))), 5000)).click()
                requireNotNull(device.wait(Until.findObject(By.res("com.android.permissioncontroller", "permission_allow_button")), 5000)).click()
                withTimeout(5000) { offered.await() }
                assertTrue(AndroidTaskNotifications.permissionState(context).enabled)
                prefs.edit().remove("shown").commit()
                withTimeout(5000) { jobs.async { gateway.offerTransferNotifications() }.await() }
                assertFalse(device.hasObject(By.text(localized.getString(R.string.hea_notification_prompt))))
                assertFalse("Granted path should not show guidance", prefs.getBoolean("shown", false))
            }
        } finally {
            jobs.cancel()
            prefs.edit().apply { if(existed) putBoolean("shown", shown) else remove("shown") }.commit()
        }
    }
}
