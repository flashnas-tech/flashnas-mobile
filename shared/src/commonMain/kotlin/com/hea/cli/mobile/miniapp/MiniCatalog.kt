package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

data class MiniModuleRequirement(val moduleId: String, val minVersion: String, val apiVersion: Int)
data class MiniCatalogMetadata(val name: String, val names: Map<String,String>, val icon: String,
    val description: String, val keywords: List<String>, val discoverable: Boolean,
    val serverApiVersion: Int, val modules: List<MiniModuleRequirement>, val descriptions: Map<String,String> = emptyMap()) {
    fun displayName(locale: String): String = localized(names, locale, name)
    fun displayDescription(locale: String): String = localized(descriptions, locale, description)
    companion object {
        private fun normalized(locale: String): String = locale.replace('_','-').lowercase()
        private fun localized(values: Map<String,String>, locale: String, fallback: String): String {
            val tag=normalized(locale)
            val parts=tag.split('-')
            val keys=mutableListOf(tag)
            if (parts.first()=="zh" && "hans" !in parts &&
                ("hant" in parts || parts.any { it in setOf("tw","hk","mo") })) keys.add("zh-hant")
            if (parts.first()=="pt") keys.add("pt-br")
            keys.add(parts.first());keys.add("en")
            val normalized=values.entries.associate { normalized(it.key) to it.value }
            return keys.firstNotNullOfOrNull { normalized[it]?.takeIf(String::isNotBlank) } ?: fallback
        }
        private fun parseDescriptions(value: JsonElement?): Map<String,String> {
            if(value==null)return emptyMap()
            val descriptions=value.jsonObject.mapValues { (_,v)->v.jsonPrimitive.also {require(it.isString){"invalid_catalog"}}.content }
            require(descriptions.size<=32 && descriptions.all { (locale,text)->locale.matches(Regex("[A-Za-z0-9_-]+")) && text.length<=2000 }) { "invalid_catalog" }
            return descriptions
        }
        fun parse(id: String, value: JsonObject): MiniCatalogMetadata {
            require(id.matches(Regex("[a-z][a-z0-9-]{0,31}")) && id != "shared-ui" && (value.keys - "descriptions") == setOf("name","names","icon","description","keywords","discoverable","serverApiVersion","modules")) { "invalid_catalog" }
            fun text(key: String) = value.getValue(key).jsonPrimitive.also { require(it.isString) }.content
            val names = value.getValue("names").jsonObject.mapValues { (_,v) -> v.jsonPrimitive.also { require(it.isString) }.content }
            val keywords = value.getValue("keywords").jsonArray.map { it.jsonPrimitive.also { p -> require(p.isString) }.content }
            val modules = value.getValue("modules").jsonArray.map { item ->
                val module = item.jsonObject
                require(module.keys == setOf("moduleId","minVersion","apiVersion")) { "invalid_catalog" }
                MiniModuleRequirement(module.getValue("moduleId").jsonPrimitive.content,
                    module.getValue("minVersion").jsonPrimitive.content,module.getValue("apiVersion").jsonPrimitive.int).also {
                    require(it.moduleId.length <= 128 && it.moduleId.matches(Regex("[A-Za-z0-9_-]+")) && it.apiVersion > 0 && it.minVersion.matches(Regex("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)"))) { "invalid_catalog" }
                }
            }
            require(modules.map { it.moduleId }.distinct().size == modules.size) { "invalid_catalog" }
            val result = MiniCatalogMetadata(text("name"),names,text("icon"),text("description"),keywords,
                value.getValue("discoverable").jsonPrimitive.boolean,value.getValue("serverApiVersion").jsonPrimitive.int,modules)
            require(result.name.isNotBlank() && result.name.length <= 120 && result.description.length <= 2000 &&
                result.icon.matches(Regex("[A-Za-z0-9_-]+")) && names.size <= 32 && keywords.size <= 32 &&
                names.all { (key,name) -> key.matches(Regex("[A-Za-z0-9_-]+")) && name.length <= 120 } &&
                keywords.all { it.length <= 120 } && result.serverApiVersion > 0) { "invalid_catalog" }
            return result.copy(descriptions = parseDescriptions(value["descriptions"]))
        }
    }
}
data class MiniCatalogEntry(val id: String, val releaseId: String, val version: String, val label: String,
    val metadata: MiniCatalogMetadata, val hostSupported: Boolean = id in MINI_APP_IDS)
data class MiniCatalogPage(val items: List<MiniCatalogEntry>, val total: Long)
