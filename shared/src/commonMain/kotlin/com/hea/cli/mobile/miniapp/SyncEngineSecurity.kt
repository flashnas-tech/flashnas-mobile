package com.hea.cli.mobile.miniapp

import kotlinx.serialization.json.*

/** Pinned Syncthing policy; these values never cross the miniapp bridge. */
internal object SyncEngineSecurity {
    const val lockedUser = "internal-api-only"
    // Bcrypt-shaped verifier with invalid cost 99; REST must not hash it as plaintext.
    const val lockedPassword = "\$2b\$99\$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"

    fun inheritedVariableAllowed(name: String) = !name.startsWith("ST", ignoreCase = true)

    fun configuration(api: Int, port: Int, key: String, indexedFolders: Map<String, String> = emptyMap()): String {
        require(api in 1..65535 && port in 1..65535 && api != port)
        require(key.length in 32..256 && key.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' })
        val pausedFolders = indexedFolders.entries.joinToString("") { (id, path) ->
            require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")) && path.isNotBlank())
            val escaped = path.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
                .replace("\t", "&#9;").replace("\r", "&#13;").replace("\n", "&#10;")
            """<folder id="$id" path="$escaped" type="sendreceive"><paused>true</paused></folder>"""
        }
        return """<configuration version="52">$pausedFolders<gui enabled="true" tls="false" sendBasicAuthPrompt="false"><address>127.0.0.1:$api</address><user>$lockedUser</user><password>$lockedPassword</password><authMode>static</authMode><apikey>$key</apikey><insecureAdminAccess>false</insecureAdminAccess><insecureSkipHostcheck>false</insecureSkipHostcheck><insecureAllowFrameLoading>false</insecureAllowFrameLoading><metricsWithoutAuth>false</metricsWithoutAuth></gui><options><listenAddress>tcp://0.0.0.0:$port</listenAddress><listenAddress>quic://0.0.0.0:$port</listenAddress><listenAddress>dynamic+https://relays.syncthing.net/endpoint</listenAddress><globalAnnounceServer>default</globalAnnounceServer><globalAnnounceEnabled>true</globalAnnounceEnabled><localAnnounceEnabled>true</localAnnounceEnabled><relaysEnabled>true</relaysEnabled><natEnabled>true</natEnabled><startBrowser>false</startBrowser><urAccepted>-1</urAccepted><crashReportingEnabled>false</crashReportingEnabled><autoUpgradeIntervalH>0</autoUpgradeIntervalH><upgradeToPreReleases>false</upgradeToPreReleases></options></configuration>"""
    }

    fun harden(value: JsonObject, address: String, key: String): JsonObject {
        val gui = buildJsonObject {
            put("enabled", true); put("address", address); put("useTLS", false)
            put("user", lockedUser); put("password", lockedPassword); put("authMode", "static"); put("apiKey", key)
            for (flag in listOf("insecureAdminAccess", "insecureSkipHostcheck", "insecureAllowFrameLoading", "metricsWithoutAuth", "sendBasicAuthPrompt")) put(flag, false)
        }
        val options = JsonObject(value.getValue("options").jsonObject + buildJsonObject {
            put("urAccepted", -1); put("crashReportingEnabled", false); put("autoUpgradeIntervalH", 0)
            put("upgradeToPreReleases", false); put("startBrowser", false)
        })
        return JsonObject(value + mapOf("gui" to gui, "options" to options))
    }
}
