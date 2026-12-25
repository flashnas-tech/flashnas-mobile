package com.hea.cli

import com.hea.cli.mobile.client.WindowPartition
import com.hea.cli.mobile.client.WindowPartition.Span
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowPartitionTest {
    @Test fun noReportedFoldDoesNotGuessTheMiddle() {
        for (width in listOf(320, 599, 600, 839, 840, 1280))
            assertEquals(Span(0, width), WindowPartition.largest(width, 24, emptyList()))
    }
    @Test fun ordinaryPagesShareTheSameBoundsOnARealVerticalSeparator() {
        fun layout(cut: Span) = WindowPartition.vertical(880, 24, cut, minContent = 280, minNavigation = 80)
        assertEquals(WindowPartition.VerticalPanes(Span(0,416), Span(464,880)), layout(Span(440,440)))
        assertEquals(WindowPartition.VerticalPanes(Span(0,296), Span(368,880)), layout(Span(320,344)))
        assertEquals(WindowPartition.VerticalPanes(null, Span(0,696)), layout(Span(720,720)))
        assertEquals(WindowPartition.VerticalPanes(null, Span(84,880)), layout(Span(60,60)))
        assertEquals(WindowPartition.VerticalPanes(null, Span(0,880)), layout(Span(921,925)))
    }
    @Test fun horizontalFoldRespectsImeAndZeroWidthSeparator() {
        assertEquals(listOf(Span(0, 416), Span(464, 880)), WindowPartition.free(880, 24, listOf(Span(440,440))))
        assertEquals(Span(0, 340), WindowPartition.largest(340, 24, listOf(Span(440,445))))
        assertEquals(Span(0, 416), WindowPartition.largest(480, 24, listOf(Span(440,445))))
    }
    @Test fun twoHingesAndOverlappingBuffersNeverSpanTheSeam() {
        val cuts = listOf(Span(970,990),Span(341,358),Span(355,359))
        assertEquals(listOf(Span(0,317),Span(383,946),Span(1014,1300)), WindowPartition.free(1300,24,cuts))
        assertEquals(Span(383,946), WindowPartition.largest(1300,24,cuts))
        assertEquals(Span(0,20), WindowPartition.largest(24,24,listOf(Span(20,24))))
    }
}
