package com.hea.cli.mobile.client

/** One axis of the usable window in pixels, after the platform has applied system/keyboard insets. */
object WindowPartition {
    data class Span(val start: Int, val end: Int) {
        val length get() = end - start
    }

    data class VerticalPanes(val navigation: Span?, val content: Span)

    /** Independent of the current tab. On asymmetric screens keep a usable
     * primary pane even if the narrow side cannot fit navigation. */
    fun vertical(length: Int, buffer: Int, separator: Span, minContent: Int, minNavigation: Int): VerticalPanes {
        val panes = free(length, buffer, listOf(separator))
        if (panes.size == 2) {
            val (left, right) = panes
            if (right.length >= minContent && left.length >= minNavigation) return VerticalPanes(left, right)
        }
        return VerticalPanes(null, largest(length, buffer, listOf(separator)))
    }

    /** Cut all physical separators out, including zero-width hinges. Never infer a hinge from aspect ratio. */
    fun free(length: Int, buffer: Int, cuts: List<Span>): List<Span> {
        require(length >= 0 && buffer >= 0)
        val gaps = mutableListOf<Span>()
        var cursor = 0
        for (cut in cuts.sortedBy { it.start }) {
            if (cut.end < cut.start || cut.end < 0 || cut.start > length) continue
            val start = (cut.start - buffer).coerceIn(0, length)
            val end = (cut.end + buffer).coerceIn(0, length)
            if (cursor < start) gaps += Span(cursor, start)
            cursor = maxOf(cursor, end)
        }
        if (cursor < length) gaps += Span(cursor, length)
        return gaps
    }

    fun largest(length: Int, buffer: Int, cuts: List<Span>): Span =
        free(length, buffer, cuts).maxByOrNull { it.length }
            ?: free(length, 0, cuts).maxByOrNull { it.length }
            ?: Span(0, 0)
}
