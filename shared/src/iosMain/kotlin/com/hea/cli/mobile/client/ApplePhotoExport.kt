@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.mobile.task.PhotoDownloadTarget
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import platform.Foundation.*
import platform.Photos.*

/** PhotoKit publication is a native capability; task admission/lifecycle remains in common. */
internal object ApplePhotoExport {
    // Serialize album lookup + publication, including two concurrent tasks for the same name.
    private val publishing = Mutex()

    private fun access() {
        if (IosPhotoBrowser.access() !in listOf("full", "limited")) fail("photo_album_access_denied")
    }

    private fun album(name: String): PHAssetCollection? {
        val options = PHFetchOptions().apply { predicate = NSPredicate.predicateWithFormat("title == %@", argumentArray = listOf(name)) }
        val albums = PHAssetCollection.fetchAssetCollectionsWithType(
            PHAssetCollectionTypeAlbum, PHAssetCollectionSubtypeAlbumRegular, options)
        return albums.firstObject as? PHAssetCollection
    }

    private fun member(asset: PHAsset, collection: PHAssetCollection): Boolean {
        val options = PHFetchOptions().apply {
            predicate = NSPredicate.predicateWithFormat("localIdentifier == %@", argumentArray = listOf(asset.localIdentifier))
        }
        return PHAsset.fetchAssetsInAssetCollection(collection, options).count > 0uL
    }

    private suspend fun changes(block: () -> Unit): Boolean = suspendCoroutine { continuation ->
        PHPhotoLibrary.sharedPhotoLibrary().performChanges(block, { ok, _ -> continuation.resume(ok) })
    }

    private fun request(existing: PHAssetCollection?, name: String) =
        if (existing != null) PHAssetCollectionChangeRequest.changeRequestForAssetCollection(existing)
        else PHAssetCollectionChangeRequest.creationRequestForAssetCollectionWithTitle(name)

    private fun asset(id: String) =
        PHAsset.fetchAssetsWithLocalIdentifiers(listOf(id), null).firstObject as? PHAsset

    private suspend fun verify(id: String, name: String) {
        access()
        val saved = asset(id) ?: fail("photo_receipt_unconfirmed")
        val existing = album(name)
        if (existing != null && member(saved,existing)) return
        // Recover an asset without membership by changing the collection only.
        val ok = changes {
            request(existing,name)?.addAssets(NSMutableArray().apply { addObject(saved) })
        }
        access()
        if (!ok || album(name)?.let { member(saved,it) } != true) fail("photo_group_failed")
    }

    suspend fun save(file: String, target: PhotoDownloadTarget, receipt: String) = publishing.withLock {
        withContext(Dispatchers.Main) {
            access()
            if (AppleIO.fm.fileExistsAtPath(receipt)) {
                // Missing access, an interrupted receipt, or an invisible limited-library asset
                // cannot prove a previous publication failed. Never recreate it speculatively.
                val saved = AppleIO.readPlist(receipt)?.get("asset") as? String ?: fail("photo_receipt_unconfirmed")
                withContext(NonCancellable) { verify(saved,target.albumName) }
                return@withContext
            }
            val live = if (target.mimeType.startsWith("image/")) prepareAppleLivePhoto(file,target.motionPhoto) else null
            try {
                currentCoroutineContext().ensureActive()
                access()
                withContext(NonCancellable) {
                    val existing = album(target.albumName)
                    var id: String? = null
                    AppleIO.writePlist(receipt,mapOf("state" to "pending"))
                    val ok = changes {
                        val collection = request(existing,target.albumName) ?: return@changes
                        val url = NSURL.fileURLWithPath(file)
                        val asset = when {
                            live != null -> PHAssetCreationRequest.creationRequestForAsset().apply {
                                val photoOptions = PHAssetResourceCreationOptions().apply { originalFilename = target.fileName }
                                val videoOptions = PHAssetResourceCreationOptions().apply {
                                    originalFilename = target.fileName.substringBeforeLast('.') + ".mov"
                                }
                                addResourceWithType(PHAssetResourceTypePhoto, NSURL.fileURLWithPath(live.image), photoOptions)
                                addResourceWithType(PHAssetResourceTypePairedVideo, NSURL.fileURLWithPath(live.video), videoOptions)
                            }
                            target.mimeType.startsWith("image/") -> PHAssetChangeRequest.creationRequestForAssetFromImageAtFileURL(url)
                            target.mimeType.startsWith("video/") -> PHAssetChangeRequest.creationRequestForAssetFromVideoAtFileURL(url)
                            else -> null
                        }
                        val placeholder = asset?.placeholderForCreatedAsset ?: return@changes
                        val local = placeholder.localIdentifier
                        id = local
                        // The intent remains if writing the identifier fails. Never throw through PhotoKit.
                        runCatching { AppleIO.writePlist(receipt,mapOf("asset" to local)) }
                        collection.addAssets(NSMutableArray().apply { addObject(placeholder) })
                    }
                    if (!ok) {
                        AppleIO.remove(receipt)
                        access()
                        fail("photo_export_failed")
                    }
                    val saved = id ?: fail("photo_receipt_unconfirmed")
                    AppleIO.writePlist(receipt,mapOf("asset" to saved))
                    verify(saved,target.albumName)
                }
            } finally {
                if (live != null) withContext(NonCancellable + Dispatchers.Default) { AppleIO.remove(live.work) }
            }
        }
    }
}
