package com.hea.cli.mobile.ui

import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario

/** ActivityScenario.onActivity waits for an idle main queue, which a looping animator need never provide. */
internal class MotionTestHost(scenario: ActivityScenario<MainActivity>) {
    private lateinit var host: MainActivity
    init { scenario.onActivity { host = it } }
    fun onActivity(block: (MainActivity) -> Unit) {
        val action = java.util.concurrent.FutureTask { block(host) }
        android.os.Handler(android.os.Looper.getMainLooper()).post(action)
        action.get(8, java.util.concurrent.TimeUnit.SECONDS)
    }
}

/** Inspect only the instrumented process. Do not acquire a second Android UiAutomation service. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
internal fun MotionTestHost.visibleText(
    text: String, click: Boolean = false, timeout: Long = 4000, popup: Boolean = false, stateOnly: Boolean = false,
): Rect? {
    val deadline = SystemClock.uptimeMillis() + timeout
    do {
        var result: Rect? = null
        onActivity { activity ->
            val windows = if (popup && android.os.Build.VERSION.SDK_INT >= 29)
                android.view.inspector.WindowInspector.getGlobalWindowViews().filter { it !== activity.window.decorView }
            else listOf(activity.window.decorView)
            fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
            for (group in windows.filterIsInstance<android.view.ViewGroup>()) {
                for (root in group.descendants.filterIsInstance<RootForTest>()) {
                    root.measureAndLayoutForTest()
                    val hit = flatten(root.semanticsOwner.rootSemanticsNode).firstOrNull { node ->
                        val matches = if (stateOnly) node.config.getOrNull(SemanticsProperties.StateDescription) == text
                            else node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
                        matches &&
                            !node.boundsInWindow.isEmpty && (!click || node.config.contains(SemanticsActions.OnClick))
                    } ?: continue
                    result = hit.boundsInWindow
                    if (click) check(hit.config[SemanticsActions.OnClick].action?.invoke() == true)
                    return@onActivity
                }
            }
        }
        if (result != null || timeout == 0L) return result
        SystemClock.sleep(30)
    } while (SystemClock.uptimeMillis() < deadline)
    return null
}
