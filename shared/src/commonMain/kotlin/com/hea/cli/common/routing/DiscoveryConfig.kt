package com.hea.cli.common.routing

/** Matches core-app APP_MDNS_SERVICE_TYPE. App composition supplies an explicit brand. */
data class DiscoveryConfig(val brandId: String) {
    init {
        // DNS-SD service labels allow at most 15 characters, excluding the underscore.
        require(brandId.matches(Regex("[a-z][a-z0-9-]{0,14}")) && !brandId.endsWith('-'))
    }
    val serviceType: String get() = "_${brandId}._tcp"
}
