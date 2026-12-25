package com.hea.cli.mobile.miniapp

/** Public provider links only; never turn the authenticated mini-app into a general browser. */
object MiniExternalLinks {
    const val ZERO_NEWS_OFFICIAL_SITE = "https://www.zeronews.cc/"
    private val providerHelp = setOf(ZERO_NEWS_OFFICIAL_SITE,
        "https://docs.zeronews.cc/faq/subscription/plan",
        "https://github.com/tailscale/tailcat",
        "https://dash.cloudflare.com/?to=/:account/tunnels",
        "https://developers.cloudflare.com/tunnel/get-started/",
        "https://ngrok.com/docs/pricing-limits/free-plan-limits/")
    fun isAllowed(appId: String, url: String): Boolean =
        appId == "access" && url in providerHelp
}
