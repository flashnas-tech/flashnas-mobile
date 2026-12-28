package com.hea.cli.mobile.client

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only an unavailable HTTP object or an unreachable server can advance the source list. */
internal class SourceUnavailable : Exception()
internal interface DistributionIO {
    fun sha256(value: ByteArray): String
    fun verify(key: ByteArray, message: ByteArray, signature: ByteArray): Boolean
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String)
    suspend fun get(url: String, limit: Int, timeoutMs: Long, githubAsset: Boolean): ByteArray
}

internal fun githubAssetRedirect(location: String?): String {
    val url = location ?: fail("update_integrity")
    if (!url.startsWith("https://release-assets.githubusercontent.com/") ||
        url.any { it.isWhitespace() || it.code < 32 || it == '#' || it == '\\' }) fail("update_integrity")
    return url
}

internal data class StaticSelection(val manifest: SignedManifest, val sources: List<UpdateSite>) {
    fun urls(release: StaticRelease, asset: StaticAsset) = sources.map { it.asset(release.tag, asset.name) }
}

/** One capture per check. Revisions are shared across mirrors, preferences are not shared with a NAS. */
internal class StaticDistribution(private val policy: UpdatePolicy, private val io: DistributionIO,
    val test: Boolean, selected: String, private val current: suspend () -> Unit) {
    val label = if (test) "test" else "main"
    private val group = policy.group(test)
    private val sites = group.order(selected)
    val originHash = io.sha256("flashnas:$label:$selected:${group.keyId}:${sites.map { it.root }}".encodeToByteArray())

    suspend fun checkCurrent() {
        currentCoroutineContext().ensureActive()
        current()
        currentCoroutineContext().ensureActive()
    }

    private fun key(scope: String) = "flashnas-manifest-$scope-$label"

    private suspend fun remember(scope: String, manifest: SignedManifest, installing: Boolean) {
        revisionLock.withLock {
            val key = key(scope)
            val accepted = io.read(key)
            val next = "${manifest.revision}:${manifest.digest}"
            checkCurrent()
            if (accepted == next) return
            if (installing) fail("operation_cancelled")
            if (accepted != null) {
                val old = accepted.substringBefore(':').toLongOrNull()
                if (old == null || old < 1 || old >= manifest.revision ||
                    !isSha256(accepted.substringAfter(':'))) fail("update_integrity")
            }
            io.write(key, next)
        }
    }

    suspend fun resolve(scope: String): StaticSelection {
        checkCurrent()
        if (sites.isEmpty()) fail("source_disabled")
        // The legacy Android test track has an incompatible application signer.
        // Only its location changes. Keep the signed scope and revision history intact.
        val file = if (test && scope == "android-arm64") "android-arm64-v5" else scope
        for (site in sites) {
            checkCurrent()
            val bytes = try {
                io.get("${site.root}manifests/$label/$file.json", MANIFEST_LIMIT, policy.manifestTimeoutMs, false)
            } catch (_: SourceUnavailable) { continue }
            checkCurrent()
            val manifest = withContext(Dispatchers.Default) { verifyManifest(bytes, scope, label, group, io) }
            remember(scope, manifest, false)
            checkCurrent()
            return StaticSelection(manifest, listOf(site) + sites.filterNot { it == site })
        }
        checkCurrent()
        fail("source_unavailable")
    }

    suspend fun stillSelected(scope: String, selection: StaticSelection) {
        remember(scope, selection.manifest, true)
        checkCurrent()
    }

    suspend fun miniBytes(selection: StaticSelection, release: StaticRelease, file: StaticAsset): ByteArray {
        for (site in selection.sources) {
            stillSelected(MINI_SCOPE, selection)
            val bytes = try {
                io.get(site.asset(release.tag, file.name), file.size.toInt(), 60_000, site.id == "github")
            } catch (_: SourceUnavailable) { continue }
            withContext(Dispatchers.Default) {
                if (bytes.size.toLong() != file.size || io.sha256(bytes) != file.sha) fail("update_integrity")
                if (file.name == "descriptor.json" &&
                    miniInventory(bytes, release.id, io::sha256) != release.inventory) fail("update_integrity")
            }
            stillSelected(MINI_SCOPE, selection)
            return bytes
        }
        checkCurrent()
        fail("source_unavailable")
    }

    private companion object { val revisionLock = Mutex() }
}
