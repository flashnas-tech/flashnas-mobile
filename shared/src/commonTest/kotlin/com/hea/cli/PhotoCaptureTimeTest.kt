package com.hea.cli

import com.hea.cli.mobile.media.ExifCaptureTime
import com.hea.cli.mobile.media.PhotoCaptureTime
import kotlin.test.*

class PhotoCaptureTimeTest {
    private val local = mapOf("DateTimeOriginal" to "2020:01:01 08:00:00")

    @Test fun explicitOffsetPreservesMillisecondsAndWinsOverProviderAndGps() {
        val result = PhotoCaptureTime.resolve(local + mapOf("OffsetTimeOriginal" to "+08:00",
            "SubSecTimeOriginal" to "1234", "GPSDateStamp" to "2021:01:01", "GPSTimeStamp" to "00:00:00"), 1234)
        assertEquals(1_577_836_800_123L, result.epochMillis)
        assertEquals("exif:OffsetTimeOriginal", result.evidence["timezoneSource"])
    }

    @Test fun missingOffsetNeverReinterpretsWallTimeInDeviceZone() {
        assertNull(PhotoCaptureTime.resolve(local, null).epochMillis)
        val result = PhotoCaptureTime.resolve(local, 1_577_836_800_000)
        assertEquals(1_577_836_800_000L, result.epochMillis)
        assertEquals("provider_unspecified", result.evidence["timezoneSource"])
        assertEquals(local.getValue("DateTimeOriginal"), result.evidence["exif:DateTimeOriginal"])
    }

    @Test fun offsetsSupportNegativeAndNonWholeHours() {
        assertEquals(1_577_836_800_000L, ExifCaptureTime.fromTags(mapOf(
            "DateTimeOriginal" to "2019:12:31 20:30:00", "OffsetTimeOriginal" to "-03:30"))?.epochMillis)
        assertEquals(1_577_836_800_000L, ExifCaptureTime.fromTags(mapOf(
            "DateTimeOriginal" to "2020:01:01 05:45:00", "OffsetTimeOriginal" to "+05:45"))?.epochMillis)
    }

    @Test fun digitizedDateUsesOnlyItsOwnOffsetAndFraction() {
        val tags = mapOf("DateTimeDigitized" to "2020:01:01 08:00:00", "OffsetTimeOriginal" to "+01:00")
        assertNull(ExifCaptureTime.fromTags(tags)?.epochMillis)
        assertEquals(1_577_836_800_900L, ExifCaptureTime.fromTags(tags + mapOf(
            "OffsetTimeDigitized" to "+08:00", "SubSecTimeDigitized" to "9"))?.epochMillis)
    }

    @Test fun malformedDatesAndOffsetsKeepProviderFallback() {
        for (date in listOf("2020:02:30 08:00:00", "2020:01:01 24:00:00", "2020:01:01 08:00:60", "2020:01:01 08:00:00junk")) {
            assertEquals(1234L, PhotoCaptureTime.resolve(mapOf("DateTimeOriginal" to date,
                "OffsetTimeOriginal" to "+08:00"), 1234).epochMillis)
        }
        for (offset in listOf("+08:99", "+19:00", "junk"))
            assertEquals(1234L, PhotoCaptureTime.resolve(local + ("OffsetTimeOriginal" to offset), 1234).epochMillis)
    }

    @Test fun gpsRequiresDateAndTimeAndSupportsRationalSeconds() {
        for (time in listOf("00:00:00.125", "0/1,0/1,125/1000")) {
            val result = PhotoCaptureTime.resolve(local + mapOf("GPSDateStamp" to "2020:01:01", "GPSTimeStamp" to time), null)
            assertEquals(1_577_836_800_125L, result.epochMillis)
            assertEquals("gps_utc", result.evidence["timezoneSource"])
        }
        assertNull(PhotoCaptureTime.resolve(local + ("GPSTimeStamp" to "00:00:00"), null).epochMillis)
        for (time in listOf("24:00:00", "00:00:60", "0/0,0/1,0/1", "NaN:0:0"))
            assertNull(PhotoCaptureTime.resolve(mapOf("GPSDateStamp" to "2020:01:01", "GPSTimeStamp" to time), null).epochMillis)
    }
}
