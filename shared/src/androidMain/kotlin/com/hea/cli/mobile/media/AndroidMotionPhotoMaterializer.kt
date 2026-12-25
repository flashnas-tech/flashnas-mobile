package com.hea.cli.mobile.media

import com.hea.cli.mobile.interaction.AndroidFileExports
import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure

/** OEM association writer is optional and must be verified for the device/provider. */
interface AndroidMotionPairWriter {
    suspend fun save(parts: MotionPhotoParts, albumName: String?): Outcome<NativeMotionPhotoRef>
}
class AndroidMotionPhotoMaterializer(
    private val exports: AndroidFileExports,
    private val verifiedCapability: () -> MotionPhotoCapability,
    private val pairWriter: AndroidMotionPairWriter? = null,
    private val codec: MotionPhotoCodec? = null,
) : MotionPhotoMaterializer {
    override val capability: MotionPhotoCapability get() = verifiedCapability().also { require(it.platform == MotionPhotoPlatform.ANDROID) }
    override suspend fun saveNative(input: MotionPhotoNativeInput, albumName: String?): Outcome<NativeMotionPhotoRef> {
        val current = capability
        if (!current.canWriteNative) return Outcome.Failure(ProtocolFailure.Unavailable)
        return when (input) {
            is MotionPhotoNativeInput.Embedded -> {
                if (current.importLayout != MotionPhotoImportLayout.ANDROID_EMBEDDED_FILE) return Outcome.Failure(ProtocolFailure.InvalidInput)
                // MediaStore preserves merged bytes; native animation capability comes from the verified OEM provider.
                val inspected = codec?.inspect(input.merged) ?: return Outcome.Failure(ProtocolFailure.Unavailable)
                val metadata = when (inspected) { is Outcome.Failure -> return inspected; is Outcome.Success -> inspected.value ?: return Outcome.Failure(ProtocolFailure.InvalidInput) }
                val heic = metadata.imageFormat == com.hea.cli.protocol.filecenter.MotionPhotoImageFormat.HEIC
                when (val exported = exports.media(input.merged, "motion-${java.util.UUID.randomUUID()}.${if (heic) "heic" else "jpg"}", if (heic) "image/heic" else "image/jpeg", albumName)) {
                    is Outcome.Failure -> exported
                    is Outcome.Success -> Outcome.Success(NativeMotionPhotoRef(MotionPhotoOutput.ANDROID_EMBEDDED_FILE, exported.value))
                }
            }
            is MotionPhotoNativeInput.Pair -> {
                if (current.importLayout != MotionPhotoImportLayout.ANDROID_SEPARATE_MEDIASTORE_PAIR) return Outcome.Failure(ProtocolFailure.InvalidInput)
                pairWriter?.save(input.parts, albumName) ?: Outcome.Failure(ProtocolFailure.Unavailable)
            }
        }
    }
}
