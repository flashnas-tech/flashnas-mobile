package com.hea.cli

import com.hea.cli.mobile.media.*
import kotlin.test.*

class MotionPhotoSplitTest {
    private fun box(type:String,body:ByteArray):ByteArray {
        val n=body.size+8
        return byteArrayOf((n ushr 24).toByte(),(n ushr 16).toByte(),(n ushr 8).toByte(),n.toByte())+type.encodeToByteArray()+body
    }
    private val movie=box("ftyp","isom0000".encodeToByteArray())+box("moov",byteArrayOf(1))+box("mdat",byteArrayOf(2,3))
    private val jpeg=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xda.toByte(),0,2,8,0xff.toByte(),0,9,0xff.toByte(),0xd9.toByte())
    private fun inspect(data:ByteArray)=inspectMotionPhoto(data.size.toLong()){at,count->assertTrue(count<=65536);data.copyOfRange(at.toInt(),at.toInt()+count)}
    @Test fun jpegPaddingAndOemTrailerAreExcluded() {
        val padding=byteArrayOf(0,0,0)
        val data=jpeg+padding+movie+"OEM-trailer".encodeToByteArray()
        assertEquals(MotionPhotoSplit(jpeg.size.toLong(),(jpeg.size+3).toLong(),movie.size.toLong(),false),inspect(data))
    }
    @Test fun heicMpvdHeaderIsNotPartOfVideo() {
        val image=box("ftyp","heic0000".encodeToByteArray())+box("mdat",byteArrayOf(7))
        val data=image+box("mpvd",movie)
        assertEquals(MotionPhotoSplit(image.size.toLong(),image.size+8L,movie.size.toLong(),true),inspect(data))
    }
    @Test fun ordinaryImagesAndTruncatedMoviesDoNotBecomeLivePhotos() {
        assertNull(inspect(jpeg))
        assertNull(inspect(jpeg+movie.copyOf(movie.size-2)))
        assertNull(inspect("GIF89a000000000000".encodeToByteArray()))
    }
    @Test fun ftypInsideJpegMetadataIsNotACompanion() {
        val header=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte(),0xe1.toByte(),0,(movie.size+2).toByte())+movie
        val image=header+jpeg.copyOfRange(2,jpeg.size)
        assertNull(inspect(image))
    }
    @Test fun largeMovieDoesNotRequireWholeFileBuffer() {
        val data=jpeg+box("ftyp","isom0000".encodeToByteArray())+box("mdat",ByteArray(200000))+box("moov",byteArrayOf(1))
        assertEquals((data.size-jpeg.size).toLong(),inspect(data)?.videoBytes)
    }
}
