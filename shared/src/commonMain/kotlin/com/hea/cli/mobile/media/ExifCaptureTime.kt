package com.hea.cli.mobile.media

import kotlin.time.Instant

/** EXIF wall time is not an instant without its matching offset. Never consult the device zone. */
data class ExifCaptureTime(
    val dateTag: String,
    val rawDate: String,
    val offsetTag: String,
    val rawOffset: String?,
    val epochMillis: Long?,
    val utcOffsetMinutes: Int?,
) {
    companion object {
        private val datePattern = Regex("[0-9]{4}:[0-9]{2}:[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")
        private val offsetPattern = Regex("[+-][0-9]{2}:[0-9]{2}")
        private val digits = Regex("[0-9]+")

        fun fromTags(tags: Map<String, String>): ExifCaptureTime? {
            val suffix = when {
                !tags["DateTimeOriginal"].isNullOrBlank() -> "Original"
                !tags["DateTimeDigitized"].isNullOrBlank() -> "Digitized"
                else -> return null
            }
            val dateTag = "DateTime$suffix"
            val offsetTag = "OffsetTime$suffix"
            val rawDate = tags.getValue(dateTag)
            val rawOffset = tags[offsetTag]
            val date = rawDate.trim()
            val offset = rawOffset?.trim()
            val minutes = offset?.takeIf(offsetPattern::matches)?.let {
                val hours = it.substring(1, 3).toInt()
                val mins = it.substring(4, 6).toInt()
                if (hours > 18 || mins > 59 || (hours == 18 && mins != 0)) null
                else (hours * 60 + mins) * if (it[0] == '-') -1 else 1
            }
            val epochMillis = if (minutes != null && datePattern.matches(date) &&
                date.substring(11, 13).toInt() < 24 && date.substring(14, 16).toInt() < 60 &&
                date.substring(17, 19).toInt() < 60) {
                // Preserve fractional seconds down to milliseconds; no rounding into the next second.
                val sub = tags["SubSecTime$suffix"]?.trim()?.takeIf(digits::matches)
                val fraction = sub?.let { "." + it.take(3).padEnd(3, '0') }.orEmpty()
                val iso = date.take(10).replace(':', '-') + "T" + date.substring(11) + fraction + offset
                runCatching { Instant.parse(iso).toEpochMilliseconds() }.getOrNull()?.takeIf { it > 0 }
            } else null
            return ExifCaptureTime(dateTag, rawDate, offsetTag, rawOffset, epochMillis,
                minutes.takeIf { epochMillis != null })
        }
    }
}

/** Local-only evidence; the upload protocol receives just the selected capturedAt value. */
data class PhotoCaptureTime(val epochMillis: Long?, val evidence: Map<String, String>) {
    companion object {
        val exifTags = listOf("DateTimeOriginal", "DateTimeDigitized", "OffsetTimeOriginal",
            "OffsetTimeDigitized", "SubSecTimeOriginal", "SubSecTimeDigitized", "GPSDateStamp", "GPSTimeStamp")

        fun resolve(tags: Map<String, String>, providerEpochMillis: Long?): PhotoCaptureTime {
            val evidence = tags.filterKeys { it in exifTags }.mapKeys { "exif:${it.key}" }.toMutableMap()
            val explicit = ExifCaptureTime.fromTags(tags)
            val gps = gpsUtcMillis(tags["GPSDateStamp"], tags["GPSTimeStamp"])
            val provider = providerEpochMillis?.takeIf { it > 0 }
            provider?.let { evidence["providerEpochMillis"] = it.toString() }
            val epoch = when {
                explicit?.epochMillis != null -> {
                    evidence["source"] = "exif:${explicit.dateTag}"
                    evidence["timezoneSource"] = "exif:${explicit.offsetTag}"
                    explicit.epochMillis
                }
                gps != null -> {
                    evidence["source"] = "exif:gps"
                    evidence["timezoneSource"] = "gps_utc"
                    gps
                }
                provider != null -> {
                    evidence["source"] = "system_photo_library"
                    evidence["timezoneSource"] = "provider_unspecified"
                    provider
                }
                else -> {
                    evidence["source"] = "unresolved"
                    evidence["timezoneSource"] = "unknown"
                    null
                }
            }
            return PhotoCaptureTime(epoch, evidence)
        }

        // Android returns HH:mm:ss; raw EXIF readers may return three rational numbers.
        private fun gpsUtcMillis(rawDate: String?, rawTime: String?): Long? {
            val date = rawDate?.trim() ?: return null
            val time = rawTime?.trim() ?: return null
            if (!Regex("[0-9]{4}:[0-9]{2}:[0-9]{2}").matches(date)) return null
            val parts = if (':' in time) time.split(':') else time.split(',')
            if (parts.size != 3) return null
            val values = parts.map { part ->
                val ratio = part.trim().split('/')
                if (ratio.size !in 1..2) return null
                val numerator = ratio[0].toDoubleOrNull() ?: return null
                val denominator = if (ratio.size == 2) ratio[1].toDoubleOrNull() ?: return null else 1.0
                if (numerator < 0 || !numerator.isFinite() || denominator <= 0 || !denominator.isFinite()) return null
                (numerator / denominator).takeIf { it.isFinite() } ?: return null
            }
            if (values[0] >= 24 || values[1] >= 60 || values[2] >= 60 ||
                values[0] != values[0].toInt().toDouble() || values[1] != values[1].toInt().toDouble()) return null
            val midnight = runCatching { Instant.parse(date.replace(':', '-') + "T00:00:00Z").toEpochMilliseconds() }.getOrNull() ?: return null
            return (midnight + values[0].toLong() * 3_600_000 + values[1].toLong() * 60_000 +
                (values[2] * 1000).toLong()).takeIf { it > 0 }
        }
    }
}
