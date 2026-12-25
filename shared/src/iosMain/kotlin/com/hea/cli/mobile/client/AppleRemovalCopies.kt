@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.hea.cli.mobile.client

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.*
import platform.Foundation.*

// The Files picker and Foundation can spell the same system volume /private/var or /var.
// Only fold that prefix. A redirected component within either tree must still fail.
private fun String.volumePath() = if (startsWith("/private/var/")) removePrefix("/private") else this

internal fun NSURL.checkedRemovalPath(): String {
    val resolved = checkNotNull(URLByResolvingSymlinksInPath?.path)
    check(checkNotNull(path).volumePath() == resolved.volumePath())
    return resolved
}

/** A proof lives only for this confirmation. No persistent grant or public path in the UI/log. */
internal class AppleRemovalCopies {
    private data class Proof(val folder: NSURL, val file: String, val receipt: String)
    private val saved = mutableMapOf<Pair<AccountScope, String>, Proof>()

    private fun outside(folder: NSURL): String {
        val root = folder.checkedRemovalPath()
        val home = NSURL.fileURLWithPath(NSHomeDirectory()).checkedRemovalPath().volumePath()
        check(root.volumePath() != home && !root.volumePath().startsWith("$home/"))
        check(AppleIO.fm.attributesOfItemAtPath(root, null)?.get(NSFileType) == NSFileTypeDirectory)
        return root
    }

    private fun sameBytes(entry: LocalOriginal, source: String, proof: Proof, context: kotlin.coroutines.CoroutineContext): Boolean {
        val root = outside(proof.folder)
        val target = "$root/${proof.file}"
        val file = NSURL.fileURLWithPath(target)
        var verified = false
        NSFileCoordinator(null).coordinateReadingItemAtURL(file, 0u, null) { url ->
            verified = runCatching {
                check(url?.checkedRemovalPath() == target)
                NSURL.fileURLWithPath(source).checkedRemovalPath()
                check(AppleIO.regular(source) && AppleIO.regular(target))
                check(AppleIO.size(source) == entry.size && AppleIO.size(target) == entry.size)
                val a = AppleIO.openRead(source)
                try {
                    val b = AppleIO.openRead(target)
                    try {
                        var total = 0L
                        while (true) {
                            context.ensureActive()
                            val bytes = AppleIO.read(a, 65536)
                            check(bytes.contentEquals(AppleIO.read(b, 65536)))
                            if (bytes.isEmpty()) break
                            total += bytes.size
                            check(total <= entry.size)
                        }
                        total == entry.size && (checkNotNull(AppleIO.modified(source)) * 1_000_000).toLong() == entry.modified
                    } finally { AppleIO.close(b) }
                } finally { AppleIO.close(a) }
            }.getOrDefault(false)
        }
        context.ensureActive()
        return verified
    }

    suspend fun verify(scope: AccountScope, entry: LocalOriginal, source: String): String? {
        val proof = saved[scope to entry.id] ?: return null
        if (!proof.folder.startAccessingSecurityScopedResource()) return null
        return try {
            proof.receipt.takeIf { sameBytes(entry, source, proof, currentCoroutineContext()) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        finally { proof.folder.stopAccessingSecurityScopedResource() }
    }

    suspend fun save(scope: AccountScope, originals: Set<LocalOriginal>, root: String, folder: NSURL) =
        withContext(Dispatchers.Default) {
            check(folder.isFileURL() && folder.startAccessingSecurityScopedResource())
            try {
                val destination = outside(folder)
                for (entry in originals) {
                    ensureActive()
                    if (entry.verifiedCopy != null) continue
                    val path = "$root/${entry.id}"
                    val source = NSURL.fileURLWithPath(path).checkedRemovalPath()
                    check(source == "${NSURL.fileURLWithPath(root).checkedRemovalPath()}/${entry.id}")
                    val original = entry.displayName.takeIf { it.isNotBlank() && !it.startsWith('.') &&
                        it.none { c -> c == '/' || c == '\\' || c.code < 32 } } ?: "FlashNAS-${uuid()}"
                    val name = if (AppleIO.fm.fileExistsAtPath("$destination/$original")) "${uuid().take(8)}-$original" else original
                    AppleSyncCopy.copy(NSURL.fileURLWithPath(source), NSURL.fileURLWithPath(destination), name) { ensureActive() }
                    val proof = Proof(folder, name, uuid())
                    check(sameBytes(entry, path, proof, currentCoroutineContext()))
                    saved[scope to entry.id] = proof
                }
            } finally { folder.stopAccessingSecurityScopedResource() }
        }
}
