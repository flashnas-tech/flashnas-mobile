package com.hea.cli

import com.hea.cli.mobile.miniapp.MiniExternalLinks
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MiniExternalLinksTest {
    @Test fun onlyTheAccessProviderPublicSiteMayLeaveTheContainer() {
        assertTrue(MiniExternalLinks.isAllowed("access", "https://www.zeronews.cc/"))
        for(url in listOf("https://docs.zeronews.cc/faq/subscription/plan", "https://github.com/tailscale/tailcat",
            "https://ngrok.com/docs/pricing-limits/free-plan-limits/")) {
            assertTrue(MiniExternalLinks.isAllowed("access",url))
            assertFalse(MiniExternalLinks.isAllowed("access",url+"?token=secret"))
            assertFalse(MiniExternalLinks.isAllowed("download",url))
        }
        for(app in listOf("nvr", "management", "download"))
            assertFalse(MiniExternalLinks.isAllowed(app, "https://www.zeronews.cc/"))
        for(url in listOf("http://www.zeronews.cc/", "https://www.zeronews.cc.evil.invalid/",
            "https://www.zeronews.cc/?token=secret", "https://user:pass@www.zeronews.cc/",
            "https://dash.cloudflare.com/?to=/:account/tunnels",
            "https://developers.cloudflare.com/tunnel/get-started/",
            "javascript:alert(1)", "file:///etc/passwd", "https://www.zeronews.cc/private"))
            assertFalse(MiniExternalLinks.isAllowed("access", url))
    }
}
