package com.hea.cli.mobile.client
import kotlin.test.Test
import kotlin.test.assertEquals
class ClientAlbumPresentationTest {
    @Test fun pinchChangesOneLevelAndStopsAtEachEnd() = with(PhotoGridZoom) {
        assertEquals(month, afterPinch(month, 0.80))
        assertEquals(compact, afterPinch(-2, 3.0))
        assertEquals(day, afterPinch(photos, 1.25))
        assertEquals(photos, afterPinch(day, 0.2))
        assertEquals(compact, afterPinch(photos, .77))
        assertEquals(month, afterPinch(compact, .75))
        assertEquals(month, afterPinch(-2, 0.5))
        assertEquals(month, restored(-2))
        assertEquals(day, afterPinch(day, 1.8))
        for (scale in listOf(0.0, 0.81, 1.24, Double.NaN)) {
            assertEquals(month, afterPinch(month, scale))
        }
    }

    @Test fun densityFollowsAvailableWidth() = with(PhotoGridZoom) {
        assertEquals(listOf(13, 7, 3, 2), listOf(month, compact, photos, day).map { columns(it, 390) })
        assertEquals(listOf(28, 15, 6, 4), listOf(month, compact, photos, day).map { columns(it, 840) })
    }

    @Test fun uploadLocationPreservesServerDirectoryAndSpace() {
        val album = decodeClientAlbum(kotlinx.serialization.json.Json.parseToJsonElement("""{"albumId":"a1","name":"Trips","mediaCount":2,"uploadDirectory":{"spaceId":"sp_alice","path":"Pictures/a1"}}""") as kotlinx.serialization.json.JsonObject)
        val catalog=ClientSpaceCatalog(listOf(ClientSpaceDescriptor("sp_alice","Alice",ClientSpaceKind.PERSONAL,true,listOf(""))))
        val location=ClientAlbumPresentation.uploadLocation(album.uploadDirectory,catalog)
        assertEquals(listOf("Pictures","a1"), location?.directorySegments)
        assertEquals(ClientSpaceKind.PERSONAL,location?.kind)
        assertEquals(album.uploadDirectory,location?.directoryPath)
        assertEquals(null,ClientAlbumPresentation.uploadLocation(album.uploadDirectory,ClientSpaceCatalog(emptyList())))
    }

    @Test fun completeUnfilteredWindowReplacesStaleSummary() {
        assertEquals(1, ClientAlbumPresentation.totalCount(0, 1, true, false))
        assertEquals(0, ClientAlbumPresentation.totalCount(8, 0, true, false))
    }
    @Test fun filteredOrPartialWindowDoesNotOverwriteTotal() {
        assertEquals(8, ClientAlbumPresentation.totalCount(8, 0, false, false))
        assertEquals(80, ClientAlbumPresentation.totalCount(80, 20, true, true))
        assertEquals(-1, ClientAlbumPresentation.totalCount(-1, 20, true, true))
    }
}
