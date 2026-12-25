package com.hea.cli.mobile.media

import com.hea.cli.protocol.filecenter.MotionPhotoMetadata
import org.json.JSONObject

/** A known merged artifact supplies authoritative media facts, not a server detection request. */
internal fun JSONObject.putMotionPhoto(value: MotionPhotoMetadata) {
    val media = optJSONObject("media") ?: JSONObject().also { put("media", it) }
    media.put("isMotionPhoto", true)
    val offset = value.videoOffsetBytes
    val length = value.videoSizeBytes
    if (offset != null && length != null) {
        require(length >= 16)
        media.put("motionPhoto", JSONObject().put("videoOffset", offset)
            .put("videoLength", length).put("videoMimeType", value.videoMimeType))
    }
    put("parseSource", "client")
    put("parseStatus", "ready")
}
