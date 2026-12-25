package com.hea.cli.mobile.ui

import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.app.OnlineLegalLinks
import com.hea.cli.mobile.testhost.BuildConfig

/** The same brand-scoped policy governs foreground UI and workers after a cold start. */
class ProductApplication : AndroidClientApplication() {
    override fun onCreate() {
        com.hea.cli.mobile.diagnostics.AndroidCrashDiagnostics.install(this, BuildConfig.DISCOVERY_BRAND_ID, if (BuildConfig.DEBUG) "debug" else "release")
        super.onCreate()
    }
    override val legalConfiguration get() = BuildConfig.LEGAL_MANIFEST_URL.takeIf { it.isNotBlank() }?.let {
        com.hea.cli.mobile.app.AndroidLegalConfiguration(BuildConfig.LEGAL_PRODUCT_ID, BuildConfig.LEGAL_VERSION, it, BuildConfig.LEGAL_TIMEOUT_MS)
    }
    override val legalRequirements get() = OnlineLegalLinks(BuildConfig.PRIVACY_URL, BuildConfig.TERMS_URL).requirements
}
