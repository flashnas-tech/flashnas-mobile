package com.hea.cli
import com.hea.cli.mobile.backup.*
import kotlin.test.*
class PhotoBackupSettingsCodecTest {
    @Test fun sourceIdentityAndConditionsSurvivePersistence() {
        val input=PhotoBackupSettings(setOf("same-name-id-a","same-name-id-b"),false,true,true)
        assertEquals(input,PhotoBackupSettingsCodec.decode(PhotoBackupSettingsCodec.encode(input)))
        assertFails {PhotoBackupSettingsCodec.decode("{}")}
    }
}
