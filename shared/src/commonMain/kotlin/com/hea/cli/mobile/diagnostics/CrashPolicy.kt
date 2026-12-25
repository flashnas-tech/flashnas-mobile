package com.hea.cli.mobile.diagnostics

import kotlinx.serialization.json.*

/** Local-only crash contract. No account identity, arbitrary attributes or transport. */
object CrashPolicy {
    const val retentionMillis = 7L * 24 * 60 * 60 * 1000
    const val maxFrames = 128
    private val kinds = setOf("jvm_uncaught", "native_crash", "anr", "system_crash")
    private val sources = setOf("android_handler", "android_exit_info", "ios_metrickit", "ios_native")
    private val word = Regex("[A-Za-z0-9_.+$<>,() -]{1,160}")
    private val uuid = Regex("[A-Fa-f0-9-]{32,36}")

    /** Imported platform data is untrusted. Never retain free text or original payloads. */
    fun normalize(input: String): String? = try {
        normalizeObject(Json.parseToJsonElement(input).jsonObject).toString()
    } catch (_: Exception) { null }

    private fun normalizeObject(o: JsonObject): JsonObject {
        fun text(key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun number(key: String): Long? = (o[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }
        val platform = text("platform"); require(platform in setOf("android", "ios"))
        val source = text("source"); require(source in sources)
        require((platform == "android") == source!!.startsWith("android_"))
        val kind = text("kind"); require(kind in kinds)
        val id = text("reportId"); require(id != null && Regex("[a-fA-F0-9-]{16,64}").matches(id))
        val received = number("receivedAtMs"); require(received != null)
        val frames = (o["frames"] as? JsonArray).orEmpty().take(maxFrames).mapNotNull { value ->
            val frame = value as? JsonObject ?: return@mapNotNull null
            buildJsonObject {
                for (key in listOf("class", "method", "file")) {
                    val v = (frame[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (v != null && word.matches(v) && (key != "file" || (!v.contains('/') && !v.contains('\\')))) put(key, v)
                }
                val image = (frame["imageUuid"] as? JsonPrimitive)?.content
                if (image != null && uuid.matches(image)) put("imageUuid", image)
                for (key in listOf("line", "offset")) {
                    val n = (frame[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                    if (n != null && n >= 0) put(key, n)
                }
            }.takeIf { it.isNotEmpty() }
        }
        return buildJsonObject {
            put("schemaVersion", 1); put("reportId", id); put("platform", platform!!)
            put("source", source); put("kind", kind!!); put("receivedAtMs", received)
            for (key in listOf("occurredAtMs", "periodStartMs", "periodEndMs")) number(key)?.let { put(key, it) }
            for (key in listOf("appVersion", "build", "brand", "buildMode", "manufacturer", "model", "osVersion", "architecture", "errorType")) {
                text(key)?.takeIf { word.matches(it) }?.let { put(key, it) }
            }
            number("signal")?.let { put("signal", it) }
            if ((o["testFixture"] as? JsonPrimitive)?.booleanOrNull == true) put("testFixture", true)
            put("frames", JsonArray(frames))
            // No promise that an OS report or bounded crash handler captured a full stack.
            put("completeness", if (frames.isEmpty()) "metadata_only" else "bounded_stack")
        }
    }

    /** Same retention semantics on both platforms. Only owned crash files are supplied. */
    fun keep(files: List<CrashFile>, nowMs: Long): List<String> {
        return files.filter { it.receivedAtMs >= nowMs - retentionMillis }
            .sortedWith(compareByDescending<CrashFile> { it.receivedAtMs }.thenBy { it.name })
            .map { it.name }
    }
}

data class CrashFile(val name: String, val bytes: Long, val receivedAtMs: Long)
