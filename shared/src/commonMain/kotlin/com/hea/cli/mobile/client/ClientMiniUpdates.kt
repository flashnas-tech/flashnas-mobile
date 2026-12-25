package com.hea.cli.mobile.client

import com.hea.cli.mobile.miniapp.MINI_APP_IDS
import com.hea.cli.mobile.miniapp.MiniRelease
import com.hea.cli.mobile.miniapp.MiniRepositoryUnavailable
import com.hea.cli.mobile.miniapp.MiniCatalogEntry
import com.hea.cli.mobile.miniapp.MiniCatalogPage
import com.hea.cli.mobile.miniapp.MiniCatalogMetadata
import com.hea.cli.mobile.miniapp.safeMiniPath
import com.hea.cli.mobile.miniapp.isNewerMiniVersion
import kotlinx.serialization.json.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Platforms send the proof supplied by the shared Cloud client; never forward on redirect. */
fun interface MiniObjectTransport {
    suspend fun download(url: String, limit: Int, proof: String): ByteArray
}

data class MiniDownloadObject internal constructor(val name: String, val url: String, val sha256: String, val sizeBytes: Int)

/** Runtime-only plan. Digests come from the signed manifest or the other product’s authenticated query. */
class ClientMiniPlan internal constructor(
    val packageId: String,
    val componentId: String,
    val version: String,
    val objects: List<MiniDownloadObject>,
    private val platform: FeedbackPlatform,
    private val cloud: ClientCloud?,
    private val checkContext: suspend () -> Unit,
    val label: String,
    private val member: StaticRelease? = null,
    private val readStatic: (suspend (String) -> ByteArray)? = null,
) {
    suspend fun checkCurrent() {
        currentCoroutineContext().ensureActive()
        checkContext()
    }
    suspend fun read(name: String, transport: MiniObjectTransport): ByteArray {
        checkCurrent()
        val objectInfo = objects.singleOrNull { it.name == name } ?: fail("invalid_response")
        readStatic?.let { read ->
            try { return read(name) }
            catch (error: ClientException) {
                if (error.code == "source_unavailable") throw MiniRepositoryUnavailable(error)
                throw error
            }
        }
        val bytes = transport.download(objectInfo.url, objectInfo.sizeBytes, requireNotNull(cloud).downloadProof(objectInfo.url))
        currentCoroutineContext().ensureActive()
        checkContext()
        if (bytes.size != objectInfo.sizeBytes || platform.sha256(bytes) != objectInfo.sha256) fail("invalid_response")
        return bytes
    }

    /** The descriptor must match the catalog that drove search and NAS preflight. */
    fun validateRelease(release: MiniRelease) {
        if (member != null && (release.preview || release.catalog != member.metadata ||
            release.ui.version != member.sharedVersion)) fail("identity_mismatch")
        if (release.catalog == null || release.app.id != componentId || release.app.version != version || release.bridge != 1 ||
            objects.map { it.name }.toSet() != setOf("$componentId/descriptor.json",
                "$componentId/$version/bundle.zip", "${release.ui.id}/${release.ui.version}/bundle.zip")) fail("identity_mismatch")
    }
}

/** Only legacy products have a Cloud target. Static plans never create a proof. */
class ClientMiniUpdates private constructor(
    private val platform: FeedbackPlatform,
    private val target: RuntimeCloudEndpoint.Snapshot?,
    private val testUpdates: Boolean,
    private val distribution: StaticDistribution?,
    private val checkContext: suspend () -> Unit,
) {
    constructor(platform: FeedbackPlatform, target: RuntimeCloudEndpoint.Snapshot,
        testUpdates: Boolean = false, checkContext: suspend () -> Unit = {}) :
        this(platform, target, testUpdates, null, checkContext)
    internal constructor(platform: FeedbackPlatform, distribution: StaticDistribution) :
        this(platform, null, distribution.test, distribution, distribution::checkCurrent)

    val originHash: String = distribution?.originHash ?: platform.sha256(requireNotNull(target).address.encodeToByteArray())
    private suspend fun checkCurrent() {
        currentCoroutineContext().ensureActive()
        target?.checkCurrent()
        checkContext()
    }
    private suspend fun directoryCall(method: String, params: JsonObject): JsonObject {
        checkCurrent()
        val cloud = ClientCloud(platform, requireNotNull(target).address, platform.material()) { checkCurrent() }
        val response = cloud.distribution(method, params)
        checkCurrent()
        return response
    }
    suspend fun search(query: String, page: Int = 1, perPage: Int = 20): MiniCatalogPage {
        if (query.length > 200 || page < 1 || perPage !in 1..1000) fail("invalid_params")
        if (distribution != null) {
            val entries = distribution.resolve(MINI_SCOPE).manifest.releases.filter { it.id in MINI_APP_IDS && it.matches(query.trim()) }
            val offset = ((page - 1L) * perPage).coerceAtMost(entries.size.toLong()).toInt()
            return MiniCatalogPage(entries.drop(offset).take(perPage).map { it.entry(distribution.label) }, entries.size.toLong())
        }
        val response = directoryCall("catalog.searchMiniApps", fields("query" to query, "page" to page,
            "perPage" to perPage, "test" to testUpdates, "hostProtocol" to 1))
        val total = response.number("total")?.takeIf { it >= 0 } ?: fail("invalid_response")
        val entries = response.rows("items").map(::decodeCatalogEntry)
        if (entries.size > perPage || entries.size > total || entries.map { it.id }.distinct().size != entries.size) fail("invalid_response")
        val visible = entries.filter { it.id in MINI_APP_IDS }
        return MiniCatalogPage(visible, total - (entries.size - visible.size))
    }
    suspend fun detail(id: String): MiniCatalogEntry {
        if (id !in MINI_APP_IDS) fail("invalid_params")
        if (distribution != null) {
            val member = distribution.resolve(MINI_SCOPE).manifest.releases.singleOrNull {
                it.id == id && it.metadata?.discoverable == true
            } ?: fail("mini_not_found")
            return member.entry(distribution.label)
        }
        val entry = decodeCatalogEntry(directoryCall("catalog.getMiniApp", fields("id" to id,
            "test" to testUpdates, "hostProtocol" to 1)))
        if (entry.id != id) fail("identity_mismatch")
        return entry
    }
    private fun validCatalogId(id: String) = id != "shared-ui" && id.matches(Regex("[a-z][a-z0-9-]{0,31}"))
    private fun decodeCatalogEntry(value: JsonObject): MiniCatalogEntry {
        val id = value.text("id")
        if (!validCatalogId(id) || value.text("label") != if(testUpdates) "test" else "main") fail("identity_mismatch")
        val releaseId = value.text("releaseId").also(::requireIdentifier)
        val version = value.text("version")
        if (!version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) fail("invalid_response")
        val metadata = try { MiniCatalogMetadata.parse(id, value.obj("metadata")) }
            catch(e: IllegalArgumentException) { fail("invalid_response") }
        if (!metadata.discoverable) fail("invalid_response")
        return MiniCatalogEntry(id,releaseId,version,value.text("label"),metadata)
    }
    suspend fun query(id: String, currentPackageId: String?, currentVersion: String? = null): ClientMiniPlan? {
        if (id !in MINI_APP_IDS) fail("invalid_params")
        currentPackageId?.let(::requireIdentifier)
        if (currentVersion != null && !currentVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) fail("invalid_params")
        checkCurrent()
        if (distribution != null) {
            val selection = distribution.resolve(MINI_SCOPE)
            val release = selection.manifest.releases.singleOrNull { it.id == id } ?: return null
            if (currentVersion != null && !isNewerMiniVersion(release.version, currentVersion)) return null
            val names = mapOf("descriptor.json" to "$id/descriptor.json", "app.zip" to "$id/${release.version}/bundle.zip",
                "shared-ui.zip" to "shared-ui/${release.sharedVersion}/bundle.zip")
            val files = release.files.associateBy { names.getValue(it.name) }
            val objects = files.map { (path, asset) ->
                MiniDownloadObject(path, selection.sources.first().asset(release.tag, asset.name), asset.sha, asset.size.toInt())
            }
            return ClientMiniPlan(release.tag, id, release.version, objects, platform, null,
                { distribution.stillSelected(MINI_SCOPE, selection) }, distribution.label, release) { path ->
                distribution.miniBytes(selection, release, files.getValue(path))
            }
        }
        val raw = platform.material()
        val material = Json.parseToJsonElement(raw).jsonObject
        val cloud = ClientCloud(platform, requireNotNull(target).address, raw) { checkCurrent() }
        val result = cloud.distribution("catalog.checkUpdate", fields("kind" to "miniApp", "componentId" to id,
            "currentPackageId" to currentPackageId, "currentVersion" to currentVersion, "hostProtocol" to 1, "test" to testUpdates))
        checkCurrent()
        if (result.text("assignment") != if (testUpdates) "test" else "stable") fail("identity_mismatch")
        return decodeMiniPlan(result, id, material, platform, cloud) { checkCurrent() }
    }
}

internal fun decodeMiniPlan(result: JsonObject, id: String, material: JsonObject,
    platform: FeedbackPlatform, cloud: ClientCloud, checkContext: suspend () -> Unit): ClientMiniPlan? {
    val label = when (result.text("assignment")) { "stable" -> "main"; "test" -> "test"; else -> fail("invalid_response") }
    val rows = result.rows("objects")
    if (result["recommendation"] == JsonNull) {
        if (rows.isNotEmpty() || result["downloadUrl"] != JsonNull) fail("invalid_response")
        return null
    }
    val p = result.obj("recommendation")
    if (p.text("kind") != "miniApp" || p.text("componentId") != id ||
        p.text("product") != material.text("product") || p.text("platform") != "any" ||
        p.text("architecture") != "any" || p.text("label") != label ||
        p.text("state") != "published" || p.number("minHostProtocol")?.let { it <= 1 } != true ||
        p.number("maxHostProtocol")?.let { it >= 1 } != true) fail("identity_mismatch")
    val packageId = p.text("id").also(::requireIdentifier)
    val version = p.text("version")
    if (!version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) || rows.size != 3) fail("invalid_response")
    val objects = rows.map { row ->
        val name = row.text("name")
        val digest = row.text("sha256")
        val size = row.number("sizeBytes") ?: fail("invalid_response")
        val url = row.text("url")
        if (!safeMiniPath(name) || !digest.matches(Regex("[a-f0-9]{64}")) || size !in 1..16_777_216 ||
            !validMiniObjectUrl(url)) fail("invalid_response")
        MiniDownloadObject(name, url, digest, size.toInt())
    }
    if (objects.map { it.name }.toSet().size != 3) fail("invalid_response")
    val primary = objects.singleOrNull { it.name == "$id/$version/bundle.zip" } ?: fail("invalid_response")
    if (primary.sha256 != p.text("sha256") || primary.sizeBytes.toLong() != p.number("sizeBytes") ||
        objects.none { it.name == "$id/descriptor.json" } ||
        objects.count { it.name.matches(Regex("shared-ui/[0-9]+\\.[0-9]+\\.[0-9]+/bundle\\.zip")) } != 1) fail("invalid_response")
    if (objects.any { it.name.endsWith("descriptor.json") && it.sizeBytes > 131_072 }) fail("invalid_response")
    return ClientMiniPlan(packageId, id, version, objects, platform, cloud, checkContext, label)
}

private fun validMiniObjectUrl(url: String): Boolean {
    // Signed query strings are allowed; credentials, fragments and ambiguous authority are not.
    val match = Regex("https?://([^/?#]+)(/[^#]*)?").matchEntire(url) ?: return false
    return match.groupValues[1].none { it == '@' || it == '%' || it == '\\' } &&
        url.none { it.isWhitespace() || it.code < 32 || it == '\\' }
}

/** Missing candidate is not invalidation of an already verified local package. */
internal fun ClientException.miniCandidateUnavailable(): Boolean =
    code in setOf("mini_not_found", "source_unavailable", "source_disabled") ||
        code == "feedback_cloud_failed" && detail in setOf("NOT_FOUND", "UNAVAILABLE")
