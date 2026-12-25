package com.hea.cli.mobile.client

/** Disk capacities use decimal SI units on every client, independently of file-size labels. */
object ClientStorageCapacity {
    fun format(bytes: Long): String {
        val value = bytes.coerceAtLeast(0)
        val units = listOf("B", "KB", "MB", "GB", "TB", "PB", "EB")
        var divisor = 1L
        var unit = 0
        while (unit < units.lastIndex && value / divisor >= 1000) {
            divisor *= 1000
            unit++
        }
        // Avoid multiplying the entire byte count, including Long.MAX_VALUE, by 100.
        val hundredths = (value / divisor) * 100 +
            ((value % divisor).toDouble() / divisor * 100 + 0.5).toLong()
        val fraction = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
        val number = (hundredths / 100).toString() + if (fraction.isEmpty()) "" else ".$fraction"
        return "$number ${units[unit]}"
    }

    fun used(totalBytes: Long, availableBytes: Long): String =
        format(totalBytes.coerceAtLeast(0) - availableBytes.coerceIn(0, totalBytes.coerceAtLeast(0)))
}
