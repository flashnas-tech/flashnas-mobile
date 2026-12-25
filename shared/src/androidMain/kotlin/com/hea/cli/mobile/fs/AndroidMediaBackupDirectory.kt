package com.hea.cli.mobile.fs

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException

/** Resolve only roots reported by Android; volume identifiers never become NAS folders. */
internal class AndroidMediaBackupDirectory(context: Context, checkRead: () -> Unit = {}) {
    private val context = context.applicationContext
    private val spelling = SourceDirectorySpelling(checkRead)

    fun resolve(volume: String, relative: String): List<String>? = try {
        root(volume)?.let { spelling.resolve(it, volume, relative) }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun root(volume: String): File? {
        val storage = context.getSystemService(StorageManager::class.java) ?: return null
        if (Build.VERSION.SDK_INT >= 30) {
            return storage.storageVolumes.singleOrNull {
                it.mediaStoreVolumeName?.equals(volume, ignoreCase = true) == true
            }?.directory
        }
        @Suppress("DEPRECATION")
        val roots = context.getExternalFilesDirs(null).filterNotNull().mapNotNull {
            it.absolutePath.substringBefore("/Android/", "").takeIf(String::isNotEmpty)?.let(::File)
        } + Environment.getExternalStorageDirectory()
        return roots.distinct().singleOrNull { root ->
            val entry = storage.getStorageVolume(root)
            val name = if (entry?.isPrimary == true) "external_primary" else entry?.uuid
            name?.equals(volume, ignoreCase = true) == true
        }
    }
}
