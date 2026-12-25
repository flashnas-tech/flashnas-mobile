package com.hea.cli

import com.hea.cli.common.logging.DiagnosticLogs
import com.hea.cli.common.logging.LogEvent
import com.hea.cli.common.logging.LogReport
import com.hea.cli.common.storage.StorageLocation
import com.hea.cli.mobile.interaction.MediaKind
import com.hea.cli.mobile.media.DeviceMedia
import com.hea.cli.mobile.media.MediaCollection
import com.hea.cli.mobile.media.MediaGrant
import com.hea.cli.mobile.media.MediaLibraryAccess
import com.hea.cli.mobile.media.MediaLibraryScanner
import com.hea.cli.mobile.media.MediaLibrarySource
import com.hea.cli.mobile.media.MediaLibraryState
import com.hea.cli.mobile.media.MediaVolumeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MediaLibraryScannerTest {
    @Test
    fun scansEveryRecordBeyondOldUiLimitAndPublishesOnlyValidatedReport() {
        val logs = RecordingLogs()
        val result = MediaLibraryScanner(FakeSource(), logs).scan("scan-full")
        assertEquals(1203L, result.records)
        assertEquals(2, result.albums.size)
        assertEquals(1203, logs.report.events.count { it.event == "media.record" })
        assertTrue(logs.report.completed)
        assertTrue(logs.report.closed)
    }

    @Test
    fun countMismatchLeavesIncompleteReport() {
        val logs = RecordingLogs()
        assertFailsWith<IllegalStateException> {
            MediaLibraryScanner(FakeSource(reportedCountOffset = 1), logs).scan("scan-mismatch")
        }
        assertTrue(!logs.report.completed)
        assertTrue(logs.report.closed)
        assertTrue(logs.report.events.any { it.event == "media.scan.failed" })
    }

    @Test
    fun chooserDoesNotRequireStableGlobalCounts() {
        val result=MediaLibraryScanner(FakeSource(reportedCountOffset=1),RecordingLogs()).listAlbums()
        assertEquals(1203L,result.sumOf {it.images+it.videos})
        assertEquals(2,result.size)
    }

    @Test
    fun chooserGroupsIdentityWhenProviderDisplayNamesDiffer() {
        val source=object:MediaLibrarySource {
            override fun state()=MediaLibraryState(MediaLibraryAccess(MediaGrant.FULL,MediaGrant.FULL),listOf(MediaVolumeState("external")))
            override fun count(collection:MediaCollection):Long=error("chooser must not run global count audit")
            override fun forEach(collection:MediaCollection,consume:(DeviceMedia)->Unit):Long {
                consume(DeviceMedia(1,"external",collection.kind,"content://fixture/1","external:bucket",collection.kind.name,"fixture",null,null,null,null))
                return 1
            }
        }
        val result=MediaLibraryScanner(source,RecordingLogs()).listAlbums().single()
        assertEquals(1L,result.images);assertEquals(1L,result.videos)
    }

    @Test
    fun chooserUsesGrantedCollectionsAndDoesNotHideProviderErrors() {
        val source=object:MediaLibrarySource by FakeSource() {
            override fun albumState()=MediaLibraryState(MediaLibraryAccess(MediaGrant.SELECTED,MediaGrant.DENIED),listOf(MediaVolumeState("external_primary")))
            override fun count(collection:MediaCollection):Long=error("global count must not be queried")
        }
        val albums=MediaLibraryScanner(source,RecordingLogs()).listAlbums()
        assertEquals(1201L,albums.sumOf {it.images})
        assertEquals(0L,albums.sumOf {it.videos})
        val denied=object:MediaLibrarySource by source {
            override fun albumState()=MediaLibraryState(MediaLibraryAccess(MediaGrant.DENIED,MediaGrant.DENIED),emptyList())
        }
        assertFailsWith<IllegalStateException> {MediaLibraryScanner(denied,RecordingLogs()).listAlbums()}
        val broken=object:MediaLibrarySource by source {
            override fun forEach(collection:MediaCollection,consume:(DeviceMedia)->Unit):Long=throw IllegalStateException("provider failed")
        }
        val logs=RecordingLogs()
        assertFailsWith<IllegalStateException> {MediaLibraryScanner(broken,logs).listAlbums()}
        assertTrue(logs.events.any {it.event=="media.albums.failed" && it.fields["code"]=="MEDIA_ALBUM_ENUMERATION_FAILED"})
    }

    private class FakeSource(private val reportedCountOffset: Long = 0) : MediaLibrarySource {
        private val state = MediaLibraryState(
            MediaLibraryAccess(MediaGrant.FULL, MediaGrant.FULL),
            listOf(MediaVolumeState("external_primary", "v1", 42)),
        )

        override fun state() = state

        override fun count(collection: MediaCollection): Long =
            if (collection.kind == MediaKind.IMAGE) 1201 + reportedCountOffset else 2 + reportedCountOffset

        override fun forEach(collection: MediaCollection, consume: (DeviceMedia) -> Unit): Long {
            val total = if (collection.kind == MediaKind.IMAGE) 1201 else 2
            repeat(total) { index ->
                consume(DeviceMedia(
                    id = index.toLong() + 1, volume = collection.volume, kind = collection.kind,
                    sourceRef = "content://test/${collection.kind}/$index",
                    albumId = if (collection.kind == MediaKind.IMAGE) "album:images" else "album:videos",
                    albumName = if (collection.kind == MediaKind.IMAGE) "Images" else "Videos",
                    name = "record-$index", mimeType = null, sizeBytes = null,
                    modifiedEpochSeconds = null, takenAtEpochMillis = null,
                ))
            }
            return total.toLong()
        }
    }

    private class RecordingLogs : DiagnosticLogs {
        val report = RecordingReport()
        val events = mutableListOf<LogEvent>()
        override fun write(event: LogEvent) { events.add(event) }
        override fun openReport(reportId: String): LogReport = report
    }

    private class RecordingReport : LogReport {
        val events = mutableListOf<LogEvent>()
        var completed = false
        var closed = false
        override val location = StorageLocation("test-report")
        override fun write(event: LogEvent) { events.add(event) }
        override fun complete() { completed = true }
        override fun close() { closed = true }
    }
}
