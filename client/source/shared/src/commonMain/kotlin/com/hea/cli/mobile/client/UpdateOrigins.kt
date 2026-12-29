package com.hea.cli.mobile.client

import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal const val MANIFEST_LIMIT = 700 * 1024
private const val R2 = "https://download.flashnas.tech/"
private const val GITHUB = "https://raw.githubusercontent.com/flashnas-tech/flashnas-releases/main/"
private const val GITHUB_RELEASES = "https://github.com/flashnas-tech/flashnas-releases/releases/download/"
private const val VPS = "https://cloud.flashnas.tech/"

/** The only data exposed to the picker are the IDs enabled for the current label. */
object UpdateOrigins {
    internal val policy by lazy {
        embeddedUpdatePolicy.takeIf(String::isNotEmpty)?.let { UpdatePolicy.parse(it) }
    }
    fun available(test: Boolean): List<String> = policy?.group(test)?.sources.orEmpty()
        .filter { it.enabled }.map { it.id }
    fun selected(test: Boolean, saved: String): String = saved.takeIf { it in available(test) } ?: "auto"
}

@Serializable
internal data class UpdateSite(val id: String, val enabled: Boolean, val root: String?) {
    fun asset(tag: String, name: String): String {
        require(segment(tag) && segment(name))
        if (id == "github") return "$GITHUB_RELEASES$tag/$name"
        val file = if (tag.startsWith("miniapp-")) "$tag-$name" else name
        return "${requireNotNull(root)}releases/$file"
    }
    fun validate(test: Boolean) {
        when (id) {
            "r2" -> require(root == R2)
            "github" -> require(!test && root == GITHUB)
            "vps" -> require(test && (root == null || root == VPS))
            else -> error("Unknown update source")
        }
    }
}

internal fun segment(value: String) = value.length in 1..180 && !value.contains("..") &&
    !value.endsWith('.') && value.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*"))

@Serializable
internal data class UpdateGroup(val keyId: String?, val publicKey: String?, val sources: List<UpdateSite>) {
    fun validate(test: Boolean) {
        require(sources.size <= 2 && sources.distinctBy { it.id }.size == sources.size)
        require((keyId == null) == (publicKey == null))
        if (keyId != null) {
            require(isSha256(keyId))
            checkedBase64(requireNotNull(publicKey), 32)
        }
        for (site in sources) {
            site.validate(test)
            require(!site.enabled || (keyId != null && site.root != null))
        }
    }
    fun order(selected: String) = sources.filter { it.enabled && (selected == "auto" || it.id == selected) }
}

@Serializable
internal data class UpdatePolicy(val schemaVersion: Int, val productId: String, val manifestTimeoutMs: Long,
    val main: UpdateGroup, val test: UpdateGroup) {
    fun group(test: Boolean) = if (test) this.test else main
    companion object {
        fun parse(text: String): UpdatePolicy = Json.decodeFromJsonElement<UpdatePolicy>(uniqueObject(text)).also {
            require(it.schemaVersion == 1 && it.productId == "flashnas" && it.manifestTimeoutMs in 1000..30000)
            it.main.validate(false)
            it.test.validate(true)
            // Only the enrolled release key may be shared. Keep label and source checks separate.
            if (it.main.keyId != null && it.main.keyId == it.test.keyId) {
                require(it.main.keyId == "912cd26c9329705f2a270e8bb79f3fd53295e2a057fe9ab20a579922c7dda961")
                require(it.main.publicKey == "6BwLP8Suq2IcPHWX1vuU6hpOjwwFxmkExD2h3TOMGgg=" && it.test.publicKey == it.main.publicKey)
            }
        }
    }
}

internal fun isSha256(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
internal fun checkedBase64(value: String, length: Int): ByteArray {
    require(value.length == 4 * ((length + 2) / 3))
    return Base64.decode(value).also { require(it.size == length && Base64.encode(it) == value) }
}

/** kotlinx.serialization otherwise keeps the last value for duplicate keys. Check before
 * materialising the tree. Decode escaped keys, but never normalise the signed payload. */
internal fun uniqueObject(text: String): JsonObject {
    val stack = mutableListOf<MutableSet<String>?>()
    var at = 0
    while (at < text.length) {
        when (text[at++]) {
            '{', '[' -> {
                require(stack.size < 32)
                stack.add(if (text[at - 1] == '{') mutableSetOf() else null)
            }
            '}', ']' -> { require(stack.isNotEmpty()); stack.removeAt(stack.lastIndex) }
            '"' -> {
                val start = at - 1
                while (at < text.length && text[at] != '"') {
                    require(text[at].code >= 32)
                    if (text[at++] == '\\') at++
                }
                require(at < text.length)
                val end = ++at
                while (at < text.length && text[at].isWhitespace()) at++
                if (text.getOrNull(at) == ':') {
                    val key = Json.decodeFromString<String>(text.substring(start, end))
                    require(stack.lastOrNull()?.add(key) == true)
                }
            }
        }
    }
    require(stack.isEmpty())
    return Json.parseToJsonElement(text).jsonObject
}
