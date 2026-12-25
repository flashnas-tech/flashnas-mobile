@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.IosPlatformStorage

/**
 * Synchronous so NSItemProvider's temporary file is copied before its callback returns. The Swift
 * bridge holds security-scoped access and schedules this IO off the main actor.
 */
fun interface IosCopyCancellation {
    fun isCancelled(): Boolean
}

object IosSelectedFiles {
    const val maximumBytes: Long = 2L * 1024 * 1024 * 1024

    @Throws(Exception::class)
    fun copy(source: String, storage: IosPlatformStorage, cancelled: IosCopyCancellation): String {
        fun check() {
            if (cancelled.isCancelled()) fail("operation_cancelled")
        }
        check()
        storage.prepare()
        if (!AppleIO.regular(source)) fail("media_unavailable")
        if (AppleIO.size(source) > maximumBytes) fail("file_too_large")
        val root = "${storage.temporary}/selected"
        AppleIO.mkdir(root)
        val extension =
            source.substringAfterLast('/', "").substringAfterLast('.', "").lowercase().takeIf {
                it.isNotEmpty() && it.length <= 12 && it.all { c -> c in 'a'..'z' || c in '0'..'9' }
            }
        val destination = "$root/${uuid()}" + extension?.let { ".$it" }.orEmpty()
        var complete = false
        try {
            val input = AppleIO.openRead(source)
            try {
                val output = AppleIO.openWrite(destination)
                try {
                    var total = 0L
                    while (true) {
                        check()
                        val bytes = AppleIO.read(input, 65536)
                        if (bytes.isEmpty()) break
                        total += bytes.size
                        if (total > maximumBytes) fail("file_too_large")
                        AppleIO.write(output, bytes)
                    }
                    check()
                    AppleIO.sync(output)
                } finally {
                    AppleIO.close(output)
                }
            } finally {
                AppleIO.close(input)
            }
            complete = true
            return destination
        } finally {
            if (!complete) runCatching { AppleIO.remove(destination) }
        }
    }
}
