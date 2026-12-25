package com.hea.cli.mobile.client

/** Opening a web document always hands off the original. Never parse it as app text. */
object ExternalDocument {
    fun isWebFile(name: String, mime: String?): Boolean =
        name.substringAfterLast('.', "").lowercase() in setOf("htm", "html", "xhtml") ||
            mime?.substringBefore(';')?.trim()?.lowercase() in setOf("text/html", "application/xhtml+xml")

    fun contentType(name: String, mime: String?, inferred: String?): String {
        val declared = mime?.substringBefore(';')?.trim()?.lowercase()
        return when {
            name.endsWith(".xhtml", true) -> "application/xhtml+xml"
            name.endsWith(".html", true) || name.endsWith(".htm", true) -> "text/html"
            else -> declared?.takeIf { it.contains('/') && it != "application/octet-stream" }
                ?: inferred?.takeIf { it.contains('/') } ?: "application/octet-stream"
        }
    }
}

/** A foreground receipt represents one accepted transfer, never the most recent unrelated task. */
object DownloadFeedback {
    fun phase(state: String): String = when (state) {
        "SUCCEEDED" -> "saved"
        "FAILED", "RECONCILIATION_REQUIRED", "ORPHANED" -> "failed"
        "CANCELLED" -> "cancelled"
        else -> "queued"
    }
}
