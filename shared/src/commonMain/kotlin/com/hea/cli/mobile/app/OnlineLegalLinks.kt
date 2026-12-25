package com.hea.cli.mobile.app

/** Brand-provided HTTPS pages or versioned bundled documents. Reading never grants consent. */
data class OnlineLegalLinks(val privacyUrl: String, val termsUrl: String) {
    init {
        require(listOf(privacyUrl, termsUrl).all {
            (it.startsWith("https://") && it.length > 8) ||
                Regex("bundled://[a-z0-9-]+/[A-Za-z0-9][A-Za-z0-9._-]*/(privacy|terms)").matches(it)
        })
        if (privacyUrl.startsWith("bundled:" ) || termsUrl.startsWith("bundled:")) {
            require(privacyUrl.endsWith("/privacy") && termsUrl.endsWith("/terms"))
            require(privacyUrl.substringBeforeLast('/') == termsUrl.substringBeforeLast('/'))
        }
    }

    fun url(document: LegalDocument): String = when (document) {
        LegalDocument.PRIVACY_POLICY -> privacyUrl
        LegalDocument.TERMS_OF_SERVICE -> termsUrl
    }

    val version: String get() = if (privacyUrl.startsWith("bundled:"))
        privacyUrl.substringBeforeLast('/').substringAfterLast('/') else "online:$privacyUrl|$termsUrl"
    val requirements: List<LegalRequirement> get() = LegalDocument.entries.map { LegalRequirement(it, version) }
}
