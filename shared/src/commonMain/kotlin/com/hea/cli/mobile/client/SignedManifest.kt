package com.hea.cli.mobile.client

import com.hea.cli.mobile.miniapp.*
import kotlinx.serialization.json.*

internal const val ANDROID_SCOPE = "android-arm64"
internal const val MINI_SCOPE = "miniapps"
private val dottedVersion = Regex("""(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)""")
private val applicationId = Regex("[a-z][a-z0-9-]{0,31}")
private val commonFields = setOf("schemaVersion", "productId", "kind", "scope", "target", "group")
private val releaseFields = commonFields + setOf("unitKey", "version", "tag", "notes", "builtAt",
    "files", "requires", "minHostProtocol", "maxHostProtocol")

internal data class StaticAsset(val name: String, val sha: String, val size: Long)
internal data class StaticRelease(val id: String, val tag: String, val version: String, val notes: String,
    val files: List<StaticAsset>, val metadata: MiniCatalogMetadata? = null,
    val sharedVersion: String? = null, val inventory: String? = null, val embedded: Map<String, String> = emptyMap()) {
    fun entry(label: String) = MiniCatalogEntry(id, tag, version, label, requireNotNull(metadata))
    fun matches(query: String): Boolean {
        val meta = requireNotNull(metadata)
        return meta.discoverable && (query.isEmpty() ||
            (listOf(id, meta.name, meta.description) + meta.names.values + meta.descriptions.values +
                meta.keywords).any { it.contains(query, ignoreCase = true) })
    }
}

internal data class SignedManifest(val revision: Long, val digest: String, val releases: List<StaticRelease>)

private fun JsonElement.stringValue(): String = jsonPrimitive.also { require(it.isString) }.content
private fun JsonObject.string(key: String): String = getValue(key).stringValue()
private fun JsonObject.integer(key: String): Long = getValue(key).jsonPrimitive.also { require(!it.isString) }.long
private fun JsonObject.identity(scope: String, kind: String) {
    val android = scope == ANDROID_SCOPE
    require(integer("schemaVersion") == 1L && string("productId") == "flashnas" && string("kind") == kind &&
        string("scope") == scope && string("target") == (if (android) ANDROID_SCOPE else "any") &&
        string("group") == (if (android) "app" else "miniApp"))
}

private fun release(item: JsonObject, scope: String): StaticRelease = with(item) {
    identity(scope, "release")
    require(integer("minHostProtocol") == 1L && integer("maxHostProtocol") >= 1L &&
        getValue("requires").jsonArray.isEmpty())
    val version = string("version").also { require(it.length < 128 && dottedVersion.matches(it)) }
    val tag = string("tag").also { require(segment(it)) }
    val unit = string("unitKey")
    val notes = string("notes").also { require(it.isNotBlank() && it.length <= 10000) }
    kotlin.time.Instant.parse(string("builtAt"))
    val assets = rows("files").map { file ->
        require(file.keys == setOf("name", "size", "sha256"))
        StaticAsset(file.string("name"), file.string("sha256"), file.integer("size")).also {
            require(segment(it.name) && isSha256(it.sha) && it.size in 1..Int.MAX_VALUE.toLong())
        }
    }
    if (scope == ANDROID_SCOPE) {
        require(keys == releaseFields + setOf("buildNumber", "nativeApplicationId", "embedded"))
        require(unit == "application:android-client" && tag == "android-v$version" &&
            string("nativeApplicationId") == "tech.flashnas.client" &&
            integer("buildNumber") == appVersionCode(version) && assets.single().name.endsWith(".apk"))
        val embedded = obj("embedded").mapValues { (id, value) ->
            require(applicationId.matches(id) && id != "shared-ui")
            value.stringValue().also { require(isSha256(it)) }
        }
        require(embedded.isNotEmpty())
        return StaticRelease("android-client", tag, version, notes, assets, embedded = embedded)
    }
    require(keys == releaseFields + setOf("sharedUiVersion", "catalog", "inventorySha256"))
    val id = unit.removePrefix("mini-app:")
    require(unit == "mini-app:$id" && tag == "miniapp-$id-v$version")
    val ui = string("sharedUiVersion").also { require(it.length < 128 && dottedVersion.matches(it)) }
    val inventory = string("inventorySha256").also { require(isSha256(it)) }
    val metadata = MiniCatalogMetadata.parse(id, obj("catalog"))
    require(assets.size == 3 && assets.map { it.name }.toSet() == setOf("descriptor.json", "app.zip", "shared-ui.zip"))
    require(assets.all { it.size <= if (it.name == "descriptor.json") 131_072 else 16_777_216 })
    StaticRelease(id, tag, version, notes, assets, metadata, ui, inventory)
}

internal fun verifyManifest(bytes: ByteArray, scope: String, label: String, group: UpdateGroup,
    io: DistributionIO): SignedManifest {
    try {
        require(scope == ANDROID_SCOPE || scope == MINI_SCOPE)
        require(bytes.size in 1..MANIFEST_LIMIT)
        val envelope = uniqueObject(bytes.decodeToString(throwOnInvalidSequence = true))
        require(envelope.keys == setOf("algorithm", "keyId", "payload", "signature"))
        val key = checkedBase64(requireNotNull(group.publicKey), 32)
        require(envelope.string("algorithm") == "Ed25519" && io.sha256(key) == group.keyId &&
            envelope.string("keyId") == group.keyId)
        val signature = checkedBase64(envelope.string("signature"), 64)
        val payload = envelope.string("payload")
        val original = payload.encodeToByteArray(throwOnInvalidSequence = true)
        require(io.verify(key, "flashnas.distribution.v1\n".encodeToByteArray() + original, signature))
        val document = uniqueObject(payload)
        document.identity(scope, "manifest")
        require(document.keys == commonFields + setOf("revision", "label", "members") && document.string("label") == label)
        val revision = document.integer("revision").also { require(it > 0L) }
        val members = document.rows("members")
        require(members.size in 1..128 && (scope != ANDROID_SCOPE || members.size == 1))
        val releases = members.map { release(it, scope) }
        require(releases.distinctBy { it.id }.size == releases.size)
        val shared = mutableMapOf<String, String>()
        for (member in releases) {
            val ui = member.sharedVersion ?: continue
            val sha = member.files.single { it.name == "shared-ui.zip" }.sha
            require(shared.getOrPut(ui) { sha } == sha)
        }
        return SignedManifest(revision, io.sha256(original), releases)
    } catch (_: Exception) { fail("update_integrity") }
}

/** CI hashes the sorted file inventories only, never a re-encoded signature message. */
internal fun miniInventory(descriptor: ByteArray, id: String, sha256: (ByteArray) -> String): String {
    try {
        val envelope = uniqueObject(descriptor.decodeToString(throwOnInvalidSequence = true))
        val payload = uniqueObject(envelope.string("payload"))
        require(payload["preview"] == JsonPrimitive(false) && payload["bridge"] == JsonPrimitive(1))
        require(payload.obj("delivery") == fields("brandId" to "flashnas", "productId" to "flashnas",
            "target" to "any", "buildMode" to "release"))
        fun bundle(name: String, expected: String): JsonObject {
            val value = payload.obj(name)
            require(value.keys == setOf("files", "id", "version") && value.string("id") == expected)
            val files = value.rows("files").sortedBy { it.string("path") }.map {
                require(it.keys == setOf("path", "sha256", "size"))
                fields("path" to it.string("path"), "sha256" to it.string("sha256"), "size" to it.integer("size"))
            }
            return fields("files" to JsonArray(files), "id" to expected, "version" to value.string("version"))
        }
        return sha256(fields("app" to bundle("app", id), "ui" to bundle("ui", "shared-ui")).toString().encodeToByteArray())
    } catch (_: Exception) { fail("update_integrity") }
}
