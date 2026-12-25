package com.hea.cli.mobile.client

import kotlinx.serialization.json.Json
import kotlin.test.*

class BrandSupportTest {
    @Test fun aliasesAndEnglishFallback() {
        assertEquals("zh-Hans", supportLocale("zh-Hans-HK"))
        assertEquals("zh-Hant", supportLocale("zh_Hant_MO"))
        assertEquals("pt-BR", supportLocale("pt_PT"))
        assertEquals("de", supportLocale("de_AT.UTF-8"))
        for (tag in listOf("nl_BE", "pl-PL", "sv-FI", "tr_TR", "uk-UA")) {
            assertEquals(tag.take(2), supportLocale(tag))
        }
        val raw = Json.parseToJsonElement("""{"labels":{"en":{"title":"Support"},"zh-Hans":{"title":"支持"}},
          "channels":[{"id":"community","type":"wechatOfficialAccount","accountName":"公众号",
          "qrMime":"image/jpeg","qrBase64":"YWJj","text":{"en":{"title":"Community","instructions":"Follow"},
          "zh-Hans":{"title":"交流群"}}}]}""")
        val zh = supportContent(raw,"zh-CN")!!
        assertEquals("支持", zh.labels["title"])
        assertEquals("交流群", zh.channels.single().title)
        assertEquals("Follow", zh.channels.single().instructions)
        assertEquals("Community", supportContent(raw,"fr")!!.channels.single().title)
        assertEquals("公众号", zh.channels.single().account)
        assertEquals("YWJj", zh.channels.single().qrBase64)
        assertNull(supportContent(Json.parseToJsonElement("null"),"en"))
    }
}
