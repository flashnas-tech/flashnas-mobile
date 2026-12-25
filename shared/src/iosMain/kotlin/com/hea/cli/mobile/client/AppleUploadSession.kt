package com.hea.cli.mobile.client

import com.hea.cli.mobile.task.*
import kotlinx.serialization.json.JsonObject

internal fun decodeUploadSession(value:JsonObject):UploadSessionStatus = when(val state=value.text("state")) {
        "completed","preparationFailed" -> {val result=value.obj("result");val node=decodeServerNode(result.obj("file"));val album=result["album"] as? JsonObject
            UploadSessionStatus.Published(UploadPublication(result.text("uploadId"),node.id,node.path.value,node.sizeBytes ?: fail("invalid_response"),album?.text("albumId"),album?.text("state"),state=="completed"))}
        "receiving" -> value.obj("progress").let {UploadSessionStatus.Receiving(it.text("uploadId"),it.number("offsetBytes") ?: fail("invalid_response"),it.number("totalBytes") ?: fail("invalid_response"),it.number("prefixBytes") ?: 0,it.text("prefixSha256").takeIf(String::isNotBlank))}
        "finalizing","unavailable" -> UploadSessionStatus.Deferred("upload_$state")
        else -> UploadSessionStatus.Rejected("upload_$state")
    }
