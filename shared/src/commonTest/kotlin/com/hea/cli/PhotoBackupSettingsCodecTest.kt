package com.hea.cli
import com.hea.cli.mobile.backup.*
import kotlin.test.*
class PhotoBackupSettingsCodecTest {
    @Test fun onlyExplicitFalseInTheSelectedLegacyProfileAllowsCellular() {
        fun decode(field: String) = PhotoBackupSettingsCodec.decode(
            """{"albums":["a"],"automatic":true,"chargingOnly":true$field}""")
        for (field in listOf("", ""","wifiOnly":null""", ""","wifiOnly":"false"""", ""","wifiOnly":0""",
            ""","wifiOnly":{}""", ""","wifiOnly":true""")) {
            assertEquals(PhotoBackupSettings(setOf("a"), true, true, true), decode(field))
        }
        assertFalse(decode(""","wifiOnly":false""").wifiOnly)
    }

    @Test fun sourceIdentityAndConditionsSurvivePersistence() {
        val input=PhotoBackupSettings(setOf("same-name-id-a","same-name-id-b"),false,true,true)
        assertEquals(input,PhotoBackupSettingsCodec.decode(PhotoBackupSettingsCodec.encode(input)))
        assertFails {PhotoBackupSettingsCodec.decode("{}")}
    }
}
