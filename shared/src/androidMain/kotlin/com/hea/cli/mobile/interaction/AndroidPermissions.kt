package com.hea.cli.mobile.interaction

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.hea.cli.mobile.media.MediaGrant
import com.hea.cli.mobile.media.MediaLibraryAccess

enum class AndroidCapability { PHOTO_BACKUP, ORIGINAL_MEDIA, NOTIFICATIONS, CAMERA, MICROPHONE, WIFI_NAME, LEGACY_MEDIA_EXPORT }
data class AndroidPermissionState(val granted: Boolean, val needsRationale: Boolean, val permissions: List<String>)

/** System permission and the transfer channel must both permit delivery. */
enum class NotificationAccess {
    NOT_REQUESTED, ALLOWED, DISABLED;

    companion object {
        internal fun resolve(runtimePermission: Boolean, permissionGranted: Boolean, enabled: Boolean,
                             needsRationale: Boolean, hasResult: Boolean): NotificationAccess = when {
            enabled -> ALLOWED
            runtimePermission && !permissionGranted && !needsRationale && !hasResult -> NOT_REQUESTED
            else -> DISABLED
        }
    }
}

/** Produces explicit request plans. The foreground host launches them on user action. */
class AndroidPermissions(private val context: Context) {
    /** Permission snapshot only: no MediaStore queries, account activation or permission request. */
    fun mediaAccess(): MediaLibraryAccess {
        fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT <= 32) {
            val grant = if (has(Manifest.permission.READ_EXTERNAL_STORAGE)) MediaGrant.FULL else MediaGrant.DENIED
            return MediaLibraryAccess(grant, grant, legacy = true)
        }
        val selected = Build.VERSION.SDK_INT >= 34 && has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        fun grant(permission: String) = when {
            has(permission) -> MediaGrant.FULL
            selected -> MediaGrant.SELECTED
            else -> MediaGrant.DENIED
        }
        return MediaLibraryAccess(grant(Manifest.permission.READ_MEDIA_IMAGES), grant(Manifest.permission.READ_MEDIA_VIDEO))
    }

    fun required(capability: AndroidCapability): List<String> = when (capability) {
        AndroidCapability.PHOTO_BACKUP -> when {
            Build.VERSION.SDK_INT >= 34 -> listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT >= 33 -> listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        AndroidCapability.ORIGINAL_MEDIA -> if (Build.VERSION.SDK_INT >= 29) listOf(Manifest.permission.ACCESS_MEDIA_LOCATION) else emptyList()
        AndroidCapability.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        AndroidCapability.WIFI_NAME -> listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        AndroidCapability.CAMERA -> listOf(Manifest.permission.CAMERA)
        AndroidCapability.MICROPHONE -> listOf(Manifest.permission.RECORD_AUDIO)
        AndroidCapability.LEGACY_MEDIA_EXPORT -> if (Build.VERSION.SDK_INT <= 28) listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) else emptyList()
    }

    fun state(capability: AndroidCapability, activity: Activity? = null): AndroidPermissionState {
        val list = required(capability)
        val missing = when {
            capability == AndroidCapability.PHOTO_BACKUP && Build.VERSION.SDK_INT >= 34 -> {
                // Android 14 may grant only READ_MEDIA_VISUAL_USER_SELECTED. That is
                // a usable partial library and must not be reported as denied. The
                // caller still inspects the per-kind access state before full backup.
                val images = context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                val videos = context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                val selected = context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
                if (images || videos || selected) emptyList() else list
            }
            else -> list.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        }
        return AndroidPermissionState(missing.isEmpty(), missing.any { activity?.shouldShowRequestPermissionRationale(it) == true }, list)
    }

    fun settingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}
