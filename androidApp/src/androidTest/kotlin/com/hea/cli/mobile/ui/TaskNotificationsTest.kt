package com.hea.cli.mobile.ui

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.logging.AndroidDiagnosticLogs
import com.hea.cli.common.routing.*
import com.hea.cli.common.logging.Logger
import com.hea.cli.common.scope.*
import com.hea.cli.common.content.LocalContentRef
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Account navigation remains product-app owned; publisher cases run in the isolated shared APK. */
@RunWith(AndroidJUnit4::class)
class TaskNotificationsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = AccountScope(ServerIdentity("notification-test-nas"), "notice-user")
    @Test fun unknownWindowOrLegacySyncCannotOfferAccountSwitchOrNavigation() {
        val handle = androidx.lifecycle.SavedStateHandle()
        val store = androidx.lifecycle.ViewModelStore()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val model = AppModel(context.applicationContext as android.app.Application, handle)
            store.put("notice", model)
            try {
                for ((id, ticket) in listOf(AndroidTaskNotifications.SYNC_SUMMARY to null,
                    AndroidTaskNotifications.SYNC_SUMMARY to "expired",
                    AndroidTaskNotifications.TRANSFER_SUMMARY to "expired")) {
                    model.openTaskNotice(android.content.Intent(AndroidTaskNotifications.OPEN_TASK)
                        .putExtra("device", scope.server.deviceId).putExtra("user", scope.userId).putExtra("task", id)
                        .putExtra(AndroidTaskNotifications.EXTRA_WINDOW, ticket))
                    assertNull(model.state.value.noticeRequest)
                    assertNull(model.state.value.noticeNavigation)
                    assertFalse(model.state.value.noticeNeedsAccount)
                    assertNull(handle.get<String>("noticeWindow"))
                }
            } finally { store.clear() }
        }
    }

    @Test fun notificationAccountIdentitySurvivesModelRecreation(): Unit = runBlocking {
        val handle=androidx.lifecycle.SavedStateHandle()
        val store=androidx.lifecycle.ViewModelStore()
        lateinit var model: AppModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            model=AppModel(context.applicationContext as android.app.Application,handle)
            store.put("notice",model)
            model.openTaskNotice(android.content.Intent(AndroidTaskNotifications.OPEN_TASK)
                .putExtra("device",scope.server.deviceId).putExtra("user",scope.userId).putExtra("task","notification-test"))
        }
        kotlinx.coroutines.withTimeout(5000) { while(!model.state.value.noticeNeedsAccount) kotlinx.coroutines.delay(20) }
        assertEquals(scope,model.state.value.noticeRequest?.scope)
        assertNull(model.state.value.noticeTask)
        assertNull(model.state.value.noticeNavigation)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            store.clear()
            model=AppModel(context.applicationContext as android.app.Application,handle)
            store.put("notice",model)
        }
        try {
            kotlinx.coroutines.withTimeout(5000) { while(!model.state.value.noticeNeedsAccount) kotlinx.coroutines.delay(20) }
            assertEquals(scope,model.state.value.noticeRequest?.scope)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { model.dismissTaskNotice() }
            assertNull(handle.get<String>("noticeTask"))
        } finally { InstrumentationRegistry.getInstrumentation().runOnMainSync { store.clear() } }
    }

}
