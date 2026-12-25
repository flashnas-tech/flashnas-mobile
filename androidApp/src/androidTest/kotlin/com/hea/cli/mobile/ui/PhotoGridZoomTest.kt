package com.hea.cli.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The fixture has numbered images across multiple years. Pass its album name in zoomAlbum. */
@RunWith(AndroidJUnit4::class)
class PhotoGridZoomTest {
    @Test fun pinchAndSelect() {
        val album = requireNotNull(InstrumentationRegistry.getArguments().getString("zoomAlbum"))
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun click(label: String) = requireNotNull(device.wait(Until.findObject(By.text(label)), 10000)).click()
        fun tile(index: Int) = requireNotNull(device.wait(Until.findObject(
            By.desc("Zoom-${index.toString().padStart(3, '0')}.jpg")), 4000)).visibleBounds
        fun pinch(expand: Boolean, focus: android.graphics.Rect) {
            val x = focus.centerX()
            val y = focus.centerY()
            val span = device.displayWidth / 4
            val start = if (expand) span / 3 else span
            val end = if (expand) span else span / 3
            val grid = device.findObject(UiSelector().scrollable(true))
            assertTrue(grid.performTwoPointerGesture(android.graphics.Point(x, y-start),
                android.graphics.Point(x, y+start), android.graphics.Point(x, y-end),
                android.graphics.Point(x, y+end), 30))
            device.waitForIdle()
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
            }
        }
        fun columns(count: Int, index: Int) {
            val rect = tile(index)
            assertEquals(device.displayWidth.toDouble()/count, rect.width().toDouble(), 10.0)
            println("GRID $count $index $rect")
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            click("Photos")
            click("Albums")
            click(album)
            columns(3, 4)
            pinch(false, tile(4))
            columns(7, 4)
            val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
            val width = (device.displayWidth / density).toInt()
            pinch(false, tile(17))
            columns(com.hea.cli.mobile.client.PhotoGridZoom.columns(-1, width), 17)
            pinch(false, tile(17))
            columns(com.hea.cli.mobile.client.PhotoGridZoom.columns(-2, width), 17)
            assertTrue(device.wait(Until.hasObject(By.text("2026")), 3000))
            assertTrue(device.hasObject(By.text("2025")))
            click("Months")
            columns(com.hea.cli.mobile.client.PhotoGridZoom.columns(-1, width), 17)
            pinch(true, tile(17))
            columns(7, 17)
            val focus = tile(17)
            println("GRID focus $focus")
            for ((expand, count) in listOf(true to 3, true to 2, false to 3)) {
                pinch(expand, tile(17))
                columns(count, 17)
                val heading = if (count == 2) "Sep 21, 2026" else "September 2026"
                assertTrue(heading, device.wait(Until.hasObject(By.text(heading)), 3000))
                assertEquals(focus.centerY().toDouble(), tile(17).centerY().toDouble(), 36.0)
            }
            val row = tile(17).centerY()
            device.swipe(150, row, 150, row, 160)
            device.waitForIdle()
            device.swipe(500, row, 950, row, 26)
            device.waitForIdle()
            assertTrue(device.wait(Until.hasObject(By.textContains("3 selected")), 3000))
            device.swipe(540, 1780, 540, 870, 42)
            device.waitForIdle()
            assertTrue(device.hasObject(By.textContains("3 selected")))
            device.pressBack()
            device.waitForIdle()
            for (i in 1..16) {
                if (device.hasObject(By.desc("Zoom-107.jpg"))) break
                device.swipe(540, 1760, 540, 600, 30)
                device.waitForIdle()
            }
            columns(3, 107)
        }
    }
}
