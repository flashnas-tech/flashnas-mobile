package com.hea.cli

import com.hea.cli.mobile.storage.storageKey
import java.security.MessageDigest
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

class StorageKeyEncodingTest {
    @Test fun binaryTextRemainsExactlyCompatibleWithExistingContentAndNodeRecords() {
        val bytes = ByteArray(256) { it.toByte() }
        fun legacy(b: ByteArray) = b.joinToString("") { "%02x".format(Locale.ROOT, it) }
        assertEquals(legacy(bytes), bytes.toHexString())
        for (path in listOf("", "/", "/a/收藏/1.jpg", "/相册 (二)/résumé📱.jpg", "same\u0000user")) {
            for (suffix in listOf("", "\u0000THUMBNAIL", "\u0000ORIGINAL")) {
                val text = path + suffix
                val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
                assertEquals(legacy(digest), storageKey(text))
            }
        }
    }
}
