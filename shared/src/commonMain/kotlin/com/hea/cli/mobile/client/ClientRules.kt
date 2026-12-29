package com.hea.cli.mobile.client

/** Presentation-independent classification; preserves the existing file-browser fallback rules. */
object ClientMediaRules {
    /** An absent current item must never produce 0/0 or dead adjacent controls. */
    fun showPreviewNavigation(index: Int, count: Int, hasMore: Boolean): Boolean =
        index >= 0 && index < count && (count > 1 || hasMore)

    internal fun extension(name: String): String {
        val leaf = name.substringAfterLast('/')
        val dot = leaf.lastIndexOf('.')
        return if (dot > 0) leaf.substring(dot + 1).lowercase() else ""
    }

    fun image(name: String, mime: String): Boolean =
        mime.startsWith("image/") ||
            extension(name) in setOf("jpg", "jpeg", "png", "heic", "webp", "gif")

    fun video(name: String, mime: String): Boolean =
        mime.startsWith("video/") ||
            extension(name) in setOf("mp4", "mov", "m4v", "mkv", "webm", "avi")

    fun playable(name: String, mime: String): Boolean =
        mime.startsWith("video/") ||
            mime.startsWith("audio/") ||
            extension(name) in setOf("mp4", "mov", "m4v", "mp3", "m4a", "wav")
}

/** Display only. Never use the returned label for decoding, permissions or upload MIME. */
object ClientFileFormat {
    /** null is unknown; directory labels are localized by the native UI. */
    fun label(name: String, mime: String?): String? {
        ClientMediaRules.extension(name).takeIf { it.isNotEmpty() }?.let { return it.uppercase() }
        return when (mime?.substringBefore(';')?.trim()?.lowercase()) {
            "image/jpeg", "image/jpg" -> "JPEG"
            "image/png" -> "PNG"
            "image/gif" -> "GIF"
            "image/webp" -> "WEBP"
            "image/heic" -> "HEIC"
            "image/heif" -> "HEIF"
            "image/avif" -> "AVIF"
            "image/bmp" -> "BMP"
            "image/tiff" -> "TIFF"
            "image/svg+xml" -> "SVG"
            "video/mp4", "audio/mp4" -> "MP4"
            "video/quicktime" -> "MOV"
            "video/webm", "audio/webm" -> "WEBM"
            "video/x-matroska", "audio/x-matroska" -> "MATROSKA"
            "video/x-msvideo" -> "AVI"
            "audio/mpeg" -> "MPEG AUDIO"
            "audio/aac" -> "AAC"
            "audio/flac", "audio/x-flac" -> "FLAC"
            "audio/wav", "audio/x-wav", "audio/vnd.wave" -> "WAV"
            "audio/ogg", "video/ogg", "application/ogg" -> "OGG"
            "audio/opus" -> "OPUS"
            else -> null
        }
    }
}

/** Platforms parse URLs/bundles; shared rules determine whether configuration is acceptable. */
object ClientConfigurationRules {
    fun validBrand(
        id: String,
        serviceType: String,
        scheme: String?,
        host: String?,
        hasCredentials: Boolean,
    ): Boolean =
        id == "flashnas" &&
            serviceType == "_flashnas._tcp" &&
            ((scheme == null && host == null) ||
                (scheme == "http" || scheme == "https") && !host.isNullOrEmpty()) &&
            !hasCredentials

    fun validNamespace(value: String): Boolean =
        value.isNotEmpty() &&
            value.split('/').all {
                it.isNotEmpty() &&
                    it.all { c ->
                        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'
                    }
            }
}
