@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class,
    kotlin.ExperimentalUnsignedTypes::class,
)

package com.hea.cli.mobile.client

import com.hea.cli.protocol.common.*
import com.hea.cli.mobile.app.binaryPropertyList
import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.CoreCrypto.*
import platform.Foundation.*
import kotlinx.coroutines.ensureActive
import platform.posix.memcpy

internal fun nowMillis() = (NSDate().timeIntervalSince1970 * 1000).toLong()

internal fun uuid() = NSUUID().UUIDString

internal fun NSData.bytesArray(): ByteArray =
    ByteArray(length.toInt()).also {
        if (it.isNotEmpty()) it.usePinned { p -> memcpy(p.addressOf(0), bytes, length) }
    }

internal fun ByteArray.data(): NSData =
    if (isEmpty()) NSData()
    else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

internal fun sha256(bytes: ByteArray): String {
    val result = UByteArray(32)
    bytes.usePinned { input ->
        result.usePinned { output ->
            CC_SHA256(
                if (bytes.isEmpty()) null else input.addressOf(0),
                bytes.size.toUInt(),
                output.addressOf(0),
            )
        }
    }
    return result.joinToString("") { it.toString(16).padStart(2, '0') }
}

internal object AppleIO {
    val fm = NSFileManager.defaultManager

    fun mkdir(path: String) {
        if (!fm.createDirectoryAtPath(path, true, null, null)) fail("storage_unavailable")
    }

    fun remove(path: String) {
        if (fm.fileExistsAtPath(path) && !fm.removeItemAtPath(path, null))
            fail("storage_write_failed")
    }

    fun move(from: String, to: String) {
        if (!fm.moveItemAtPath(from, to, null)) fail("storage_write_failed")
    }

    fun size(path: String): Long =
        (fm.attributesOfItemAtPath(path, null)?.get(NSFileSize) as? NSNumber)?.longLongValue
            ?: fail("invalid_source")

    fun modified(path: String): Double? =
        (fm.attributesOfItemAtPath(path, null)?.get(NSFileModificationDate) as? NSDate)
            ?.timeIntervalSince1970

    fun regular(path: String) =
        fm.attributesOfItemAtPath(path, null)?.get(NSFileType) == NSFileTypeRegular

    fun names(path: String) =
        fm.contentsOfDirectoryAtPath(path, null)?.filterIsInstance<String>().orEmpty()

    fun readPlist(path: String): Map<*, *>? =
        NSData.dataWithContentsOfFile(path)?.let {
            NSPropertyListSerialization.propertyListWithData(
                it,
                NSPropertyListImmutable,
                null,
                null,
            ) as? Map<*, *>
        }

    fun writePlist(path: String, value: Map<String, Any>) {
        val data = binaryPropertyList(value) ?: fail("storage_write_failed")
        if (!data.writeToFile(path, true)) fail("storage_write_failed")
    }

    fun json(value: Any): NSData =
        NSJSONSerialization.dataWithJSONObject(value, 0u, null) ?: fail("invalid_request")

    fun openRead(path: String): NSFileHandle =
        NSFileHandle.fileHandleForReadingAtPath(path) ?: fail("invalid_source")

    fun openWrite(path: String): NSFileHandle {
        if (!fm.createFileAtPath(path, null, null)) fail("storage_write_failed")
        return NSFileHandle.fileHandleForWritingAtPath(path) ?: fail("storage_write_failed")
    }

    fun read(file: NSFileHandle, count: Int): ByteArray =
        autoreleasepool { file.readDataUpToLength(count.toULong(), null)?.bytesArray() ?: fail("storage_read_failed") }

    fun write(file: NSFileHandle, bytes: ByteArray) {
        autoreleasepool { if (!file.writeData(bytes.data(), null)) fail("storage_write_failed") }
    }

    fun seek(file: NSFileHandle, offset: Long) {
        if (!file.seekToOffset(offset.toULong(), null)) fail("invalid_range")
    }

    fun sync(file: NSFileHandle) {
        if (!file.synchronizeAndReturnError(null)) fail("storage_write_failed")
    }

    fun close(file: NSFileHandle) {
        file.closeAndReturnError(null)
    }

    suspend fun copy(from: String, to: String) =
        withContext(Dispatchers.Default) {
            val input = openRead(from)
            try {
                val output = openWrite(to)
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val bytes = read(input, 65536)
                        if (bytes.isEmpty()) break
                        write(output, bytes)
                    }
                    sync(output)
                } finally {
                    close(output)
                }
            } finally {
                close(input)
            }
        }
}

internal fun Map<*, *>.text(key: String) = get(key) as? String ?: ""

internal fun Map<*, *>.long(key: String): Long =
    (get(key) as? Number)?.toLong() ?: (get(key) as? NSNumber)?.longLongValue ?: 0

internal fun Map<*, *>.bool(key: String): Boolean =
    get(key) as? Boolean ?: (get(key) as? NSNumber)?.boolValue ?: false

internal class AppleFileSource(private val path: String, private val owner: Any? = null) :
    BinarySource {
    init {
        if (!AppleIO.regular(path)) fail("invalid_source")
    }

    override val sizeBytes = AppleIO.size(path)
    private val modified = AppleIO.modified(path)

    override suspend fun open(offset: Long): BinaryReader =
        withContext(Dispatchers.Default) {
            if (offset !in 0..sizeBytes) fail("invalid_range")
            if (AppleIO.size(path) != sizeBytes || AppleIO.modified(path) != modified)
                fail("source_changed")
            val file = AppleIO.openRead(path)
            try {
                AppleIO.seek(file, offset)
            } catch (e: Exception) {
                AppleIO.close(file)
                throw e
            }
            object : BinaryReader {
                private val retainedOwner = owner
                private val mutex = kotlinx.coroutines.sync.Mutex()
                private var closed = false

                override suspend fun read(maxBytes: Int): ByteArray? =
                    withContext(Dispatchers.Default) {
                        mutex.lock()
                        try {
                            if (closed || maxBytes <= 0) fail("invalid_range")
                            AppleIO.read(file, minOf(maxBytes, 65536)).takeIf { it.isNotEmpty() }
                        } finally {
                            mutex.unlock()
                        }
                    }

                override suspend fun close() {
                    mutex.lock()
                    try {
                        if (!closed) {
                            closed = true
                            AppleIO.close(file)
                        }
                    } finally {
                        mutex.unlock()
                    }
                }
            }
        }
}

internal suspend fun sha256File(path: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
    memScoped {
        val state = alloc<platform.CoreCrypto.CC_SHA256_CTX>()
        platform.CoreCrypto.CC_SHA256_Init(state.ptr)
        val handle = NSFileHandle.fileHandleForReadingAtPath(path) ?: fail("source_missing")
        try {
            while (true) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val bytes = AppleIO.read(handle, 65536)
                if(bytes.isEmpty()) break
                bytes.usePinned { platform.CoreCrypto.CC_SHA256_Update(state.ptr,it.addressOf(0),bytes.size.toUInt()) }
            }
        } finally {handle.closeFile()}
        val result=UByteArray(32)
        result.usePinned { platform.CoreCrypto.CC_SHA256_Final(it.addressOf(0),state.ptr) }
        result.joinToString("") {it.toString(16).padStart(2,'0')}
    }
}
