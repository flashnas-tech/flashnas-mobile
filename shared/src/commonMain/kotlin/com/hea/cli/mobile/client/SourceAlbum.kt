package com.hea.cli.mobile.client

import kotlinx.serialization.json.*

/** Source album facts survive independently of the NAS display name and album ID. */
data class SourceAlbum(
    val deviceId: String,
    val platform: String,
    val sourceAlbumId: String,
    val name: String,
    val volume: String? = null,
    val bucketId: String? = null,
    val relativePath: String? = null,
) {
    fun json(): JsonObject = buildJsonObject {
        put("deviceId", deviceId); put("platform", platform); put("sourceAlbumId", sourceAlbumId); put("name", name)
        volume?.let { put("volume", it) }; bucketId?.let { put("bucketId", it) }; relativePath?.let { put("relativePath", it) }
    }
    companion object {
        fun android(deviceId: String, volume: String, bucketId: String, name: String, relativePath: String?): SourceAlbum =
            SourceAlbum(deviceId, "android", JsonArray(listOf(JsonPrimitive(volume), JsonPrimitive(bucketId))).toString(), name, volume, bucketId, relativePath)
    }
}
