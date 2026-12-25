package com.hea.cli.mobile.client

import kotlinx.serialization.json.*

data class BrandSupportContact(
    val id: String,
    val type: String,
    val title: String,
    val instructions: String,
    val account: String,
    val qrLabel: String?,
    val qrMime: String?,
    val qrBase64: String?,
)

data class BrandSupportContent(val labels: Map<String, String>, val channels: List<BrandSupportContact>)

object BrandSupport {
    private val config by lazy { Json.parseToJsonElement(embeddedSupportJson) }
    fun content(language: String): BrandSupportContent? = supportContent(config, language)
}

internal fun supportLocale(language: String): String {
    val parts = language.replace('_', '-').lowercase().substringBefore('.').substringBefore('@').split('-')
    if (parts.first() == "zh") {
        if ("hans" in parts) return "zh-Hans"
        return if (parts.any { it in setOf("hant", "tw", "hk", "mo") }) "zh-Hant" else "zh-Hans"
    }
    return if (parts.first() == "pt") "pt-BR" else parts.first()
}

internal fun supportContent(config: JsonElement, language: String): BrandSupportContent? {
    if (config is JsonNull) return null
    val root = config.jsonObject
    fun text(value: JsonElement): Map<String, String> {
        val translations = value.jsonObject
        val english = translations.getValue("en").jsonObject
        val localized = translations[supportLocale(language)]?.jsonObject.orEmpty()
        return (english + localized).mapValues { it.value.jsonPrimitive.content }
    }
    val labels = text(root.getValue("labels"))
    val channels = root.getValue("channels").jsonArray.map { value ->
        val c = value.jsonObject
        fun field(name: String) = c[name]?.jsonPrimitive?.content
        val copy = text(c.getValue("text"))
        BrandSupportContact(field("id")!!, field("type")!!, copy.getValue("title"),
            copy.getValue("instructions"), field("accountName") ?: field("address")!!,
            copy["qrLabel"], field("qrMime"), field("qrBase64"))
    }
    return BrandSupportContent(labels, channels)
}
