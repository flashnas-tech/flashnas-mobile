package com.hea.cli.mobile.storage

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

class OriginalMediaPermissionRequired : SecurityException("original_media_permission_required")

/** Original bytes and metadata must use the same provider URI. Never silently accept redaction. */
fun isOriginalMediaItem(uri: Uri): Boolean {
    if (Build.VERSION.SDK_INT < 29 || uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return false
    val segments = uri.pathSegments
    val mediaItem = segments.size == 4 && segments[1] in setOf("images", "video") && segments[2] == "media" && segments[3].toLongOrNull() != null
    val fileItem = segments.size == 3 && segments[1] == "file" && segments[2].toLongOrNull() != null
    return mediaItem || fileItem
}

internal fun originalMediaUri(context: Context, uri: Uri): Uri {
    if (!isOriginalMediaItem(uri)) return uri
    if (context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) throw OriginalMediaPermissionRequired()
    return MediaStore.setRequireOriginal(uri)
}
