@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import com.hea.cli.mobile.miniapp.InstalledMiniApp
import com.hea.cli.mobile.miniapp.MINI_APP_IDS
import com.hea.cli.mobile.miniapp.MiniRelease
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import platform.Foundation.*

/** The signed host is the only source. Never consult installation records, source preferences or a catalog. */
object IosBundledMini {
    @Throws(Exception::class)
    fun descriptor(id: String): InstalledMiniApp = readIosMini(id, "open") { name ->
        val root = NSBundle.mainBundle.resourcePath ?: fail("service_unavailable")
        NSData.dataWithContentsOfFile("$root/MiniApps/$name/latest.json")?.bytesArray()
            ?: fail("service_unavailable")
    }
}

internal fun readIosMini(id: String, action: String, bundled: (String) -> ByteArray): InstalledMiniApp {
    if (id !in MINI_APP_IDS || action != "open") fail("invalid_params")
    val bytes = bundled(id)
    if (bytes.size !in 1..131_072) fail("invalid_response")
    val payload = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject.text("payload")
    val release = MiniRelease.parse(payload, id)
    if (release.preview) fail("invalid_response")
    return InstalledMiniApp(release, payload)
}
