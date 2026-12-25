package com.hea.cli.mobile.client

import kotlinx.serialization.json.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** App-host release selection; independent of NAS accounts and mini-app installation. */
data class ClientAppRelease(val id: String, val version: String, val description: String,
    val url: String, val size: Long, val sha256: String, val test: Boolean,
    val alternateUrls: List<String> = emptyList(), val embedded: Map<String, String> = emptyMap())

internal fun appVersionCode(version: String): Long {
    val parts = version.split('.')
    if (parts.size != 3 || parts.any { !it.matches(Regex("0|[1-9][0-9]*")) }) fail("invalid_version")
    val major = parts[0].toLongOrNull() ?: fail("invalid_version")
    val minor = parts[1].toIntOrNull() ?: fail("invalid_version")
    val patch = parts[2].toIntOrNull() ?: fail("invalid_version")
    if (major > 21000000L || minor !in 0..9 || patch !in 0..9) fail("invalid_version")
    val code = major * 100 + minor * 10 + patch
    if (code !in 1L..2100000000L) fail("invalid_version")
    return code
}

class ClientAppUpdates internal constructor(private val platform: FeedbackPlatform,
    private val target: RuntimeCloudEndpoint.Snapshot?, val test: Boolean,
    private val distribution: StaticDistribution? = null,
    private val current: suspend () -> Unit) {
    private var selected: StaticSelection? = null
    val contextKey: String get() = distribution?.originHash ?:
        (platform.sha256(requireNotNull(target).address.encodeToByteArray()) + if (test) ":test" else ":main")
    val resolvedSource: String? get() = sourceAt(0)
    internal fun sourceAt(index: Int): String? = selected?.sources?.get(index)?.id
    suspend fun checkCurrent() {
        if (distribution != null) {
            selected?.let { distribution.stillSelected(ANDROID_SCOPE, it) } ?: distribution.checkCurrent()
            return
        }
        requireNotNull(target).checkCurrent()
        current()
        currentCoroutineContext().ensureActive()
        target.checkCurrent()
    }
    suspend fun query(version: String): ClientAppRelease? {
        val installed = appVersionCode(version)
        if (distribution != null) {
            val selection = distribution.resolve(ANDROID_SCOPE)
            selected = selection
            val member = selection.manifest.releases.single()
            if (appVersionCode(member.version) <= installed) return null
            val asset = member.files.single()
            val urls = selection.urls(member, asset)
            return ClientAppRelease(member.tag, member.version, member.notes, urls.first(), asset.size,
                asset.sha, test, urls.drop(1), member.embedded)
        }
        checkCurrent()
        val target = requireNotNull(target)
        val raw = platform.material()
        val material = Json.parseToJsonElement(raw).jsonObject
        val cloud = ClientCloud(platform, target.address, raw) { checkCurrent() }
        val result = cloud.distribution("catalog.checkUpdate", fields("kind" to "mobileHost", "componentId" to "android-client",
            "currentVersion" to version, "test" to test, "hostProtocol" to 1))
        checkCurrent()
        return decodeAppRelease(result, material, version, test, target.address)
    }
}

internal fun decodeAppRelease(result: JsonObject, material: JsonObject, installed: String, test: Boolean, rpc: String): ClientAppRelease? {
    if (result.text("assignment") != if(test) "test" else "stable") fail("identity_mismatch")
    if (result["recommendation"] == JsonNull) {
        if (result.rows("objects").isNotEmpty() || result["downloadUrl"] != JsonNull) fail("invalid_response")
        if (result.text("reason") == "paused") fail("updates_paused")
        if (result.text("reason") != "noCompatibleRelease") fail("invalid_response")
        return null
    }
    val p = result.obj("recommendation")
    if(material.text("platform") != "android" || p.text("product") != material.text("product") || p.text("platform") != "android" ||
        p.text("architecture") != material.text("architecture") || p.text("kind") != "mobileHost" ||
        p.text("componentId") != "android-client" || p.text("state") != "published" ||
        p.number("minHostProtocol")?.let { it <= 1 } != true ||
        p.number("maxHostProtocol")?.let { it >= 1 } != true ||
        p.text("label") != (if(test) "test" else "main")) fail("identity_mismatch")
    val version=p.text("version")
    if(appVersionCode(version) <= appVersionCode(installed)) return null
    val id=p.text("id").also(::requireIdentifier)
    val objects=result.rows("objects")
    val apk=objects.singleOrNull() ?: fail("invalid_response")
    val url=apk.text("url")
    val origin=rpc.substringBefore("://")+"://"+rpc.substringAfter("://").substringBefore('/')
    if(!url.startsWith("$origin/") || !url.endsWith("/pub/app-version-$id") || url.contains('?') || url.contains('#') || url.contains('\\') || url.contains("..")) fail("invalid_address")
    val size=apk.number("sizeBytes")?.takeIf {it>0} ?: fail("invalid_response")
    val sha=apk.text("sha256").takeIf {it.matches(Regex("[a-f0-9]{64}"))} ?: fail("invalid_response")
    if(!apk.text("name").endsWith(".apk")) fail("invalid_response")
    return ClientAppRelease(id,version,p.text("description"),url,size,sha,test)
}
