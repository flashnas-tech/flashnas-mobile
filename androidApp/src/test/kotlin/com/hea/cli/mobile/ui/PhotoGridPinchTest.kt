package com.hea.cli.mobile.ui

import androidx.compose.ui.geometry.Offset
import com.hea.cli.mobile.client.PhotoGridZoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoGridPinchTest {
    private fun samePoint(expected: Offset, actual: Offset) {
        assertEquals(expected.x, actual.x, .001f)
        assertEquals(expected.y, actual.y, .001f)
    }

    @Test fun fractionalColumnsRoundTripAtBothEdgesAndAcrossWindows() {
        for (width in listOf(320, 394, 430, 1280, 2048)) {
            val columns = PhotoGridZoom.columns(PhotoGridZoom.month, width)
            for (size in listOf(1, columns - 1, columns)) {
                val row = PhotoRow(columns, size)
                for (column in 0 until size) {
                    val left = row.anchor(191, column, Offset.Zero, width, 24, 2, false)
                    val right = row.anchor(191, column, Offset.Zero, width, 24, 2, true)
                    assertEquals("@${191 + column}", left.key)
                    assertEquals(left.key, right.key)
                    assertEquals(width.toFloat(), left.center.x + right.center.x, 0f)
                    assertEquals(column, row.column(left.center.x, width, 2, false))
                    assertEquals(column, row.column(right.center.x, width, 2, true))
                    assertTrue(left.width > 0f)
                }
                // A tap in the trailing space of a short row does not select its last photo.
                if (size < columns) {
                    assertTrue(row.column(width.toFloat(), width, 2, false) >= size)
                    assertTrue(row.column(0f, width, 2, true) >= size)
                }
            }
        }
    }

    @Test fun translationTracksBothFingersAndHandoffPreservesTheSameTile() {
        val start = Offset(384f, 514f)
        val end = Offset(462f, 470f)
        val rows = PhotoRow(49, 23)
        val source = rows.anchor(147, 14, Offset(0f, 498f), 1280, 24, 2, false)
        val next = PhotoRow(22, 22).anchor(154, 7, Offset(0f, 442f), 1280, 56, 2, false)
        assertEquals(source.key, next.key)
        for (k in listOf(.59f, 1f, 1.62f)) {
            val live = PhotoTransform.between(start, end, k)
            samePoint(end, live.apply(start))
            val move = PhotoHandoff(-1, 0, source, live)
            val begin = move.align(next)
            samePoint(live.apply(source.center), begin.apply(next.center))
            assertEquals(k * source.width, begin.scale * next.width, .001f)
            samePoint(next.center, begin.settle(1f).apply(next.center))
            samePoint(start, live.settle(1f).apply(start))
            assertEquals((1f + k) / 2f, live.settle(.5f).scale, .001f)
        }
    }

    @Test fun densityChangesOnlyOneStepAtTheInclusiveThresholds() {
        for (level in PhotoGridZoom.month..PhotoGridZoom.day) {
            for (scale in listOf(.8001, 1.0, 1.2499, 0.0, Double.NaN, Double.POSITIVE_INFINITY))
                assertEquals(level, PhotoGridZoom.afterPinch(level, scale))
            for (scale in listOf(.5, .8))
                assertEquals(maxOf(PhotoGridZoom.month, level - 1), PhotoGridZoom.afterPinch(level, scale))
            for (scale in listOf(1.25, 3.0))
                assertEquals(minOf(PhotoGridZoom.day, level + 1), PhotoGridZoom.afterPinch(level, scale))
        }
    }
    @Test fun headerIndexAndEndSpaceRespectShortYearsAndOriginalDensity() {
        val periods = listOf(com.hea.cli.mobile.client.PhotoPeriod("2026-12", 0, 1535),
            com.hea.cli.mobile.client.PhotoPeriod("2017-01", 1535, 1))
        for (columns in listOf(2, 3, 7, 13, 22)) {
            val row = (390f + 1f) / columns
            val index = periods.gridIndex(1535, if (columns >= 13) columns else 1) - 1
            assertEquals(if (columns >= 13) 2 + 1534 / columns else 1536, index)
            assertEquals(0f, yearEndSpace(periods, 0, columns, 650f, row, 40f, 1f), .01f)
            assertEquals(651f - 40f - row, yearEndSpace(periods, 1535, columns, 650f, row, 40f, 1f), .01f)
            assertEquals(0f, yearEndSpace(periods, -1, columns, 650f, row, 40f, 1f), .01f)
        }
    }
}
