package com.hea.cli.mobile.miniapp

import android.content.Context
import android.os.storage.StorageManager
import java.io.File

/** Mount device numbers are only meaningful within a boot. Keep volume UUID + inode. */
internal object AndroidSyncIdentity {
    fun read(context: Context, file: File): Pair<String, String> {
        check(file.isDirectory && file.canonicalFile == file.absoluteFile) { "sync_root_missing" }
        val stat = android.system.Os.stat(file.path)
        val volume = context.getSystemService(StorageManager::class.java).getUuidForPath(file)
        return "volume:$volume:${stat.st_ino}" to "${stat.st_dev}:${stat.st_ino}"
    }
    fun verified(context: Context, file: File, expected: String, marker: String?): String {
        val (stable, legacy) = read(context, file)
        if (expected == stable) return stable
        val old = expected.split(':')
        check(old.size == 2 && old.all { it.toLongOrNull() != null } && old[1] == legacy.substringAfter(':')) { "sync_root_changed" }
        // An uninitialized intent has no private marker proof, so it still needs
        // the complete old identity. Never adopt an arbitrary existing .stfolder.
        if (marker == null) check(expected == legacy) { "sync_root_changed" }
        else {
            val proof = File(file, ".stfolder/flashnas-root")
            check(proof.canonicalFile == proof.absoluteFile && proof.isFile && proof.length() <= 64 && proof.readText() == marker) { "sync_root_missing" }
        }
        return stable
    }
}
