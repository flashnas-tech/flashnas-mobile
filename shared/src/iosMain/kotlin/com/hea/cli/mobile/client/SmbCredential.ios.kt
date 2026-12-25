@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.hea.cli.mobile.client

import kotlinx.cinterop.*
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Security.*

internal actual fun encryptSmbCredential(publicKey: ByteArray, payload: ByteArray): ByteArray {
    val attrs = CFDictionaryCreateMutable(null, 0, null, null) ?: fail("credential_unavailable")
    val keyData = CFBridgingRetain(publicKey.data()) ?: fail("credential_unavailable")
    val message = CFBridgingRetain(payload.data()) ?: fail("credential_unavailable")
    try {
        CFDictionarySetValue(attrs, kSecAttrKeyType, kSecAttrKeyTypeRSA)
        CFDictionarySetValue(attrs, kSecAttrKeyClass, kSecAttrKeyClassPublic)
        val key = SecKeyCreateWithData(keyData.reinterpret(), attrs, null) ?: fail("credential_unavailable")
        try {
            val encrypted = SecKeyCreateEncryptedData(key, kSecKeyAlgorithmRSAEncryptionOAEPSHA256, message.reinterpret(), null)
                ?: fail("credential_unavailable")
            return (CFBridgingRelease(encrypted) as NSData).bytesArray()
        } finally { CFRelease(key) }
    } finally { CFRelease(message); CFRelease(keyData); CFRelease(attrs) }
}
