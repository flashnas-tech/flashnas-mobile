package com.hea.cli

import com.hea.cli.mobile.miniapp.MiniCatalogMetadata
import kotlinx.serialization.json.*
import kotlin.test.*

class MiniCatalogLocalizationTest {
    private val metadata=Json.parseToJsonElement("""{"name":"Sync","names":{"en":"Sync","zh":"同步","zh-Hant":"同步"},"description":"Default","icon":"refresh","keywords":[],"discoverable":true,"serverApiVersion":1,"modules":[]}""").jsonObject
    @Test fun localesAndMissingTranslationUseSharedFallback() {
        val descriptions=Json.parseToJsonElement("""{"en":"English","zh":"简体","zh-Hant":"繁體","pt-BR":"Português","de":"  "}""")
        val catalog=MiniCatalogMetadata.parse("sync",JsonObject(metadata+("descriptions" to descriptions)))
        for(tag in listOf("zh-Hant","ZH_hant","zh-TW","zh_HK","zh-MO"))assertEquals("繁體",catalog.displayDescription(tag))
        for(tag in listOf("zh","zh-Hans-CN","zh_CN","zh-Hans-HK"))assertEquals("简体",catalog.displayDescription(tag))
        for(tag in listOf("PT_br","pt","pt-PT")) assertEquals("Português",catalog.displayDescription(tag))
        assertEquals("English",catalog.displayDescription("de-DE"))
        assertEquals("English",catalog.displayDescription("xx"))
        assertEquals("同步",catalog.displayName("zh-TW"))
        assertEquals("Default",MiniCatalogMetadata.parse("sync",metadata).displayDescription("zh"))
    }
    @Test fun regionalTagsUseTheProductCatalog() {
        val names = mapOf("nl" to "Synchronisatie", "pl" to "Synchronizacja", "sv" to "Synkronisering",
            "tr" to "Eşitleme", "uk" to "Синхронізація")
        val catalog = MiniCatalogMetadata.parse("sync", JsonObject(metadata + ("names" to
            buildJsonObject { names.forEach { (code, label) -> put(code, label) } })))
        for (tag in listOf("nl-NL", "pl-PL", "sv-SE", "tr-TR", "uk-UA")) {
            assertEquals(names.getValue(tag.take(2)), catalog.displayName(tag))
        }
        assertEquals("Sync", catalog.displayName("zz"))
    }
    @Test fun downloadedDescriptorUsesTheSameTranslations() {
        fun bundle(id:String,file:String)=buildJsonObject {
            put("id",id);put("version","3.0.0")
            put("files",buildJsonArray{add(buildJsonObject{put("path",file);put("size",1);put("sha256","a".repeat(64))})})
        }
        val payload=buildJsonObject {
            put("app",bundle("sync","index.html"));put("ui",bundle("shared-ui","theme.css"));put("bridge",1);put("preview",false)
            put("catalog",JsonObject(metadata+("descriptions" to buildJsonObject{put("zh","同步介绍")})))
        }
        val release=com.hea.cli.mobile.miniapp.MiniRelease.parse(payload.toString(),"sync")
        assertEquals("同步介绍",release.catalog!!.displayDescription("zh-CN"))
    }
    @Test fun badTranslationsAreRejected() {
        assertEquals(8,metadata.size)
        assertFails {MiniCatalogMetadata.parse("sync",JsonObject(metadata+("url" to JsonPrimitive("unexpected"))))}
        for(raw in listOf("null","[]","{\"zh\":1}","{\"zh/invalid\":\"text\"}")) {
            assertFails { MiniCatalogMetadata.parse("sync",JsonObject(metadata+("descriptions" to Json.parseToJsonElement(raw)))) }
        }
        assertFails {MiniCatalogMetadata.parse("sync",JsonObject(metadata+("descriptions" to buildJsonObject{put("en","a".repeat(2001))})))}
        assertFails {MiniCatalogMetadata.parse("sync",JsonObject(metadata+("descriptions" to buildJsonObject{repeat(33){put("x$it","text")}})))}
    }
}
