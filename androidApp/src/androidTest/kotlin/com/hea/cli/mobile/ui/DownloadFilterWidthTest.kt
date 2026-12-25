package com.hea.cli.mobile.ui

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import com.hea.cli.mobile.testhost.R
import com.hea.cli.mobile.client.ClientAccountRole
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.core.view.descendants
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadFilterWidthTest {
    @Test fun fiveChineseStatesFitAt320Dp() = checkWidth(1f)
    @Test fun narrowLargeTextOffersAllFiveStatesInMenu() = checkWidth(2f)

    @Test fun germanBatchActionsRemainUsableWithLargerText() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val selected = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { host ->
                val config = Configuration(host.resources.configuration).apply { setLocale(Locale.GERMAN); fontScale = 1.35f }
                val context = host.createConfigurationContext(config)
                host.setContent {
                    CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides config,
                        LocalDensity provides Density(host.resources.displayMetrics.density, config.fontScale)) {
                        MaterialTheme {
                            Box(Modifier.width(329.dp)) {
                                TaskRecordControls(R.string.mobile_all_task_types, true, true, true,
                                    {}, {}, { selected.countDown() }, { closed.countDown() }) {}
                            }
                        }
                    }
                }
            }
            val select = requireNotNull(device.wait(Until.findObject(By.text("Alle geladenen auswählen")), 8000))
            val close = requireNotNull(device.wait(Until.findObject(By.text("Schließen")), 8000))
            assertTrue(!android.graphics.Rect.intersects(select.visibleBounds, close.visibleBounds))
            assertTrue(select.visibleBounds.right <= device.displayWidth && close.visibleBounds.right <= device.displayWidth)
            select.click()
            close.click()
            assertTrue(selected.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test fun memberCanRefreshButCannotBrowseHost() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val refreshed = java.util.concurrent.CountDownLatch(1)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { host ->
                host.setContent {
                    MaterialTheme {
                        PendingPersonalSpace(AppModel.State(accountRole = ClientAccountRole.MEMBER),
                            { error("Member should only refresh assigned space") }, { refreshed.countDown() })
                    }
                }
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val refresh = requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.mobile_refresh))), 8000))
            assertTrue(device.hasObject(By.text(context.getString(R.string.mobile_space_waiting))))
            assertTrue(!device.hasObject(By.text(context.getString(R.string.mobile_setup_heading))))
            refresh.click()
            assertTrue(refreshed.await(3, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun checkWidth(scale: Float) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val labels = listOf("全部", "进行中", "已完成", "失败", "已取消")
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            val laidOut = java.util.concurrent.CountDownLatch(1)
                activity.onActivity { host ->
                    val config = Configuration(host.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE); fontScale=scale }
                    val context = host.createConfigurationContext(config)
                    host.setContent {
                        CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides config, 
                            LocalDensity provides Density(host.resources.displayMetrics.density,scale)) {
                            MaterialTheme {
                                var filter by remember { mutableStateOf("all") }
                                TaskStatusFilters(filter,{ filter=it }, Modifier.width(if (scale == 1f) 320.dp else 180.dp).onGloballyPositioned { laidOut.countDown() })
                            }
                        }
                    }
                }
                assertTrue(laidOut.await(5, java.util.concurrent.TimeUnit.SECONDS))
                device.waitForIdle()
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                activity.onActivity { host ->
                    val root = (host.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<RootForTest>().first()
                    root.measureAndLayoutForTest()
                    fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
                    val texts = nodes(root.semanticsOwner.rootSemanticsNode).mapNotNull { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }?.let { it to node }
                    }.toMap()
                    if (scale == 1f) {
                        val states = labels.map { requireNotNull(texts[it]) { "$it; actual labels ${texts.keys}" } }
                        val first = states.first().boundsInRoot
                        for (node in states) {
                            assertTrue(node.boundsInRoot.center.y == first.center.y && node.boundsInRoot.width > 0)
                            assertTrue(node.boundsInRoot.right <= first.left + 320 * host.resources.displayMetrics.density)
                        }
                    } else {
                        assertTrue("large font nodes: ${texts.keys}", labels.count { it in texts } == 1)
                        val selector = requireNotNull(texts[labels.first()])
                        assertTrue(selector.config[SemanticsActions.OnClick].action?.invoke() == true)
                    }
                }
                if (scale == 2f) {
                    val last = requireNotNull(device.wait(Until.findObject(By.text(labels.last())),5000))
                    last.click()
                }
        }
    }
}
