@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.mobile.media.inspectMotionPhoto
import kotlinx.coroutines.*
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** ImageIO/AVFoundation metadata adapter; downloaded bytes and task ownership stay in KMP. */
interface IosLivePhotoPreparer {
    fun prepare(image: String, video: String, outputImage: String, outputVideo: String, completion: (String?) -> Unit)
}
object IosLivePhotoSupport { var preparer: IosLivePhotoPreparer? = null }
internal data class AppleLivePhoto(val image: String,val video: String,val work: String)
internal suspend fun prepareAppleLivePhoto(file:String,required:Boolean):AppleLivePhoto? = withContext(Dispatchers.Default) {
    val parts=inspectAppleMotionFile(file,required)
    if(parts==null){if(required)fail("motion_photo_invalid");return@withContext null}
    val work="$file.live-${uuid()}"
    AppleIO.remove(work);AppleIO.mkdir(work)
    val image="$work/source.${if(parts.heic)"heic" else "jpg"}"
    val video="$work/source.mp4"
    val outputImage="$work/photo.${if(parts.heic)"heic" else "jpg"}"
    val outputVideo="$work/paired.mov"
    try {
        copyMotionRange(file,image,0,parts.imageBytes);copyMotionRange(file,video,parts.videoOffset,parts.videoBytes)
        currentCoroutineContext().ensureActive()
        // Await the bounded native operation before cleaning its files, even on cancellation.
        val error=withContext(NonCancellable) { suspendCoroutine<String?> { c ->
            val adapter=IosLivePhotoSupport.preparer
            if(adapter==null)c.resume("motion_photo_unavailable")
            else adapter.prepare(image,video,outputImage,outputVideo){c.resume(it)}
        } }
        currentCoroutineContext().ensureActive()
        if(error!=null)fail(error)
        AppleLivePhoto(outputImage,outputVideo,work)
    }catch(error:Throwable){AppleIO.remove(work);throw error}
}

internal suspend fun inspectAppleMotionFile(file: String, required: Boolean): com.hea.cli.mobile.media.MotionPhotoSplit? {
    val context=currentCoroutineContext()
    val input=AppleIO.openRead(file)
    return try {
        inspectMotionPhoto(AppleIO.size(file)) { at,count ->
            context.ensureActive()
            AppleIO.seek(input,at);AppleIO.read(input,count)
        }
    } catch(error:CancellationException){throw error}
    catch(error:Exception){if(required)fail("motion_photo_invalid") else null}
    finally {AppleIO.close(input)}
}

private suspend fun copyMotionRange(file:String,to:String,start:Long,size:Long) {
    val source=AppleIO.openRead(file)
    try {
        val output=AppleIO.openWrite(to)
        try {
            AppleIO.seek(source,start);var remaining=size
            while(remaining>0){currentCoroutineContext().ensureActive();val b=AppleIO.read(source,minOf(65536L,remaining).toInt());if(b.isEmpty())fail("invalid_source");AppleIO.write(output,b);remaining-=b.size}
            AppleIO.sync(output)
        } finally {AppleIO.close(output)}
    } finally {AppleIO.close(source)}
}

/** Resources for a single preview save. PhotoKit authorization and publication run in the host. */
class IosPreviewPhotoResources internal constructor(val image: String, val video: String?, private val work: String) {
    fun release() = AppleIO.remove(work)
}

object IosPreviewPhotoExport {
    @Throws(Exception::class)
    suspend fun prepare(file: String, stillOnly: Boolean): IosPreviewPhotoResources {
        if (!stillOnly) {
            val live = prepareAppleLivePhoto(file, true) ?: fail("motion_photo_invalid")
            return IosPreviewPhotoResources(live.image, live.video, live.work)
        }
        return withContext(Dispatchers.Default) {
            val parts = inspectAppleMotionFile(file, true) ?: fail("motion_photo_invalid")
            val work = "$file.still-${uuid()}"
            AppleIO.mkdir(work)
            try {
                val image = "$work/photo.${if (parts.heic) "heic" else "jpg"}"
                copyMotionRange(file, image, 0, parts.imageBytes)
                IosPreviewPhotoResources(image, null, work)
            } catch (error: Throwable) {
                AppleIO.remove(work)
                throw error
            }
        }
    }
}
