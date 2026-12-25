package com.hea.cli.mobile.app

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*

/** Binary plist object references require stable Foundation objects, including nested keys. */
@OptIn(ExperimentalForeignApi::class)
internal fun binaryPropertyList(value: Map<*, *>): NSData? {
    // Kotlin's collection bridge can create new NSString/NSNumber wrappers on each lookup.
    // The binary encoder's reference table then contains dangling/root references. XML has
    // no reference table; parsing it materializes one native tree before binary encoding.
    val xml = NSPropertyListSerialization.dataWithPropertyList(
        value, NSPropertyListXMLFormat_v1_0, 0u, null,
    ) ?: return null
    val native = NSPropertyListSerialization.propertyListWithData(
        xml, NSPropertyListImmutable, null, null,
    ) ?: return null
    return NSPropertyListSerialization.dataWithPropertyList(
        native, NSPropertyListBinaryFormat_v1_0, 0u, null,
    )
}
