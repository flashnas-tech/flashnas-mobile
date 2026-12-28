package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.mobile.media.androidBackupId
import kotlin.test.*

class AndroidBackupIdentityTest {
    private val owner = AccountScope(ServerIdentity("nas"), "user")

    @Test fun stableWithoutAppDataAndSeparatedByPhoneNasAndUser() {
        val id = androidBackupId("bcd1234a", owner)
        assertEquals(id, androidBackupId("BCD1234A", owner))
        assertFalse(id.contains("bcd1234a"))
        assertNotEquals(id, androidBackupId("bcd1234b", owner))
        assertNotEquals(id, androidBackupId("bcd1234a", owner.copy(userId = "other")))
        assertNotEquals(id, androidBackupId("bcd1234a", owner.copy(server = ServerIdentity("other"))))
    }

    @Test fun unavailableIdentifierDoesNotMintAnotherDevice() {
        for (id in listOf(null, "", "0", "9774d56d682e549c", "invalid")) {
            assertFailsWith<java.io.IOException> { androidBackupId(id, owner) }
        }
    }
}
