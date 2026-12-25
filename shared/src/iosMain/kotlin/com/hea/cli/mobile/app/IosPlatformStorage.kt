package com.hea.cli.mobile.app

import com.hea.cli.mobile.client.ClientConfigurationRules
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*

/** Apple filesystem/preferences implementation; no Swift host storage implementation required. */
@OptIn(ExperimentalForeignApi::class)
class IosPlatformStorage(namespace: String) {
    init {
        require(ClientConfigurationRules.validNamespace(namespace)) { "invalid_storage_namespace" }
    }

    val legalNetwork = LegalNetworkPolicy()

    private val files = NSFileManager.defaultManager
    private val cacheFilesLock = NSLock()

    /** Shared by catalog IO and cache removal. Blocks must not call back into an owner. */
    internal fun <T> withCacheFiles(block: () -> T): T {
        cacheFilesLock.lock()
        try { return block() } finally { cacheFilesLock.unlock() }
    }

    private fun root(directory: NSSearchPathDirectory): String =
        (files.URLsForDirectory(directory, NSUserDomainMask).first() as NSURL).path!!

    val durable = "${root(NSApplicationSupportDirectory)}/$namespace"
    val cache = "${root(NSCachesDirectory)}/$namespace"
    val temporary = "${NSTemporaryDirectory().trimEnd('/')}/$namespace"
    val logs = "$durable/diagnostics/logs"
    val reports = "$durable/diagnostics/reports"
    private val preferences = "$durable/preferences.plist"

    fun storage() = IosStorageInfo(durable, cache, temporary, logs)

    @Throws(Exception::class)
    fun prepare() {
        for (path in listOf(durable, cache, temporary, logs, reports)) {
            check(
                files.createDirectoryAtPath(
                    path,
                    withIntermediateDirectories = true,
                    attributes = null,
                    error = null,
                )
            ) {
                "storage_unavailable"
            }
        }
        for (path in listOf(logs, reports)) {
            check(
                NSURL.fileURLWithPath(path)
                    .setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
            ) {
                "storage_unavailable"
            }
        }
    }

    /**
     * Retains the Swift Codable plist keys and binary format so existing installations keep state.
     */
    fun readPreferences(): IosPreferences {
        val empty = IosPreferences(null, false, 0)
        val data = NSData.dataWithContentsOfFile(preferences) ?: return empty
        val values =
            NSPropertyListSerialization.propertyListWithData(
                data,
                options = NSPropertyListImmutable,
                format = null,
                error = null,
            ) as? Map<*, *> ?: return empty
        val locale = values["localeTag"]?.let { it as? String ?: return empty }
        val completed =
            (values["onboardingCompleted"] as? Boolean)
                ?: (values["onboardingCompleted"] as? NSNumber)?.boolValue
                ?: return empty
        val revision =
            (values["revision"] as? Number)?.toLong()
                ?: (values["revision"] as? NSNumber)?.longLongValue
                ?: return empty
        val decision = values["legalConsent"] as? Map<*, *>
        val consent = if (decision != null) {
            val version = decision["version"] as? String ?: return empty
            val accepted = (decision["accepted"] as? Boolean) ?: (decision["accepted"] as? NSNumber)?.boolValue ?: return empty
            if (accepted && version.isBlank()) return empty
            ConsentState(version, accepted)
        } else legacyConsent((values["consentRecords"] as? List<*>)?.mapNotNull { raw ->
            val row = raw as? Map<*, *> ?: return@mapNotNull null
            val document = LegalDocument.entries.firstOrNull { it.name == row["document"] } ?: return@mapNotNull null
            val version = (row["version"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            document to version
        }?.toMap().orEmpty())
        return IosPreferences(locale, completed, revision, consent)
    }

    fun writePreferences(value: IosPreferences): Boolean {
        if (
            !files.createDirectoryAtPath(
                durable,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        )
            return false
        val values =
            mutableMapOf<Any?, Any?>(
                "onboardingCompleted" to NSNumber(bool = value.onboardingCompleted),
                "revision" to NSNumber(longLong = value.revision),
            )
        value.localeTag?.let { values["localeTag"] = it }
        values["legalConsent"] = mapOf("version" to value.consent.version, "accepted" to NSNumber(bool = value.consent.accepted))
        val data = binaryPropertyList(values) ?: return false
        return data.writeToFile(preferences, atomically = true)
    }
}
