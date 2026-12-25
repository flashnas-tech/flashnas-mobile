package com.hea.cli.mobile.backup

/** Validate relative directory segments (Android resolves actual spelling); volume belongs to source identity, never the NAS path. */
fun androidBackupDirectory(volume: String, relativePath: String): List<String> {
    require(volume.matches(Regex("[A-Za-z0-9_-]+"))) { "invalid_media_volume" }
    require(!relativePath.startsWith('/')) { "invalid_media_directory" }
    val path = relativePath.trimEnd('/')
    val segments = if (path.isEmpty()) emptyList() else path.split('/')
    require(segments.all { segment -> segment.isNotBlank() && segment !in setOf(".", "..") &&
        segment.none { it == '\\' || it.code < 32 || it.code in 127..159 } }) { "invalid_media_directory" }
    return segments
}
