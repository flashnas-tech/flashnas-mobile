package com.hea.cli.protocol.filecenter

/** Evidence about the original source, never the mtime of a generated upload artifact. */
enum class FileTimeOrigin { CAPTURED, MEDIA_ADDED, FILE_MODIFIED }

data class FileTime(val epochMillis: Long, val origin: FileTimeOrigin) {
    init { require(epochMillis > 0) }
}
