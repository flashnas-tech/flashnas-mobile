package com.hea.cli.mobile.media

import android.net.Uri
import com.hea.cli.mobile.fs.AndroidPhotoLibrary
import com.hea.cli.mobile.interaction.LocalMedia
import com.hea.cli.mobile.interaction.MediaKind
import com.hea.cli.mobile.storage.androidIo
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure

/** Shared production adapter for the picker and backup; no task/endpoint state lives here. */
class AndroidMotionPhotoSources(
    private val photos: AndroidPhotoLibrary,
    private val codec: MotionPhotoCodec,
) {
    suspend fun resolve(albumId: String, page: List<LocalMedia>): Outcome<List<MotionPhotoSource>> {
        val candidates = when (val loaded = androidIo { photos.read { motionNeighbors(albumId, page) } }) {
            is Outcome.Failure -> return loaded
            is Outcome.Success -> loaded.value
        }
        val selected = page.mapNotNull { it.sourceRef }.toSet()
        val confirmed = mutableListOf<MotionPhotoSource>()
        for (pair in resolveMotionPhotoPairs(candidates).pairs) {
            if (pair.image.content.id !in selected && pair.video?.content?.id !in selected) continue
            // Embedded files take precedence; never suppress the adjacent video
            // if this image already contains its own video, or cannot be classified.
            when (val embedded = codec.inspect(pair.image.content)) {
                is Outcome.Success -> if (embedded.value == null) confirmed += pair
                is Outcome.Failure -> if (embedded.reason == ProtocolFailure.PermissionDenied) return embedded
            }
        }
        return Outcome.Success(confirmed)
    }

    suspend fun confirmedRemoved(refs: List<com.hea.cli.fs.ContentRef>): Outcome<Boolean> = androidIo {
        photos.read { refs.isNotEmpty() && refs.all { confirmedRemoved(Uri.parse(it.id)) } }
    }

    suspend fun matchesRevision(ref:com.hea.cli.fs.ContentRef, revision:String):Outcome<Boolean> = androidIo {
        photos.read {selectedMedia(Uri.parse(ref.id))}?.media?.sourceRevision == revision
    }

    suspend fun forImage(uri: Uri): Outcome<MotionPhotoSource?> {
        val selected = when (val loaded = androidIo { photos.read { selectedMedia(uri) } }) {
            is Outcome.Failure -> return loaded
            is Outcome.Success -> loaded.value ?: return Outcome.Success(null)
        }
        if (selected.media.kind != MediaKind.IMAGE) return Outcome.Success(null)
        return when (val result = resolve(selected.albumId, listOf(selected.media))) {
            is Outcome.Failure -> result
            is Outcome.Success -> Outcome.Success(result.value.singleOrNull { it.image.content.id == selected.media.sourceRef })
        }
    }

    suspend fun validate(source: MotionPhotoSource): Outcome<Unit> {
        for (part in listOfNotNull(source.image, source.video)) {
            // Account work references are immutable snapshots produced at admission.
            if (part.content.id.startsWith("hea-private:")) continue
            val current = when (val loaded = androidIo { photos.read { selectedMedia(Uri.parse(part.content.id)) } }) {
                is Outcome.Failure -> return loaded
                is Outcome.Success -> loaded.value?.media ?: return Outcome.Failure(ProtocolFailure.NotFound)
            }
            val revision = if (part.sourceRevision?.startsWith("motion-candidate-v1:") == true)
                current.motionCandidate?.part?.sourceRevision else current.sourceRevision
            if (current.sourceRef != part.content.id || revision != part.sourceRevision || current.sizeBytes != part.sizeBytes)
                return Outcome.Failure(ProtocolFailure.Conflict)
        }
        return Outcome.Success(Unit)
    }
}
