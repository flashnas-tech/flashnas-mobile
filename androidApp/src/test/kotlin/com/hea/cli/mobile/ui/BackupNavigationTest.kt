package com.hea.cli.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupNavigationTest {
    private val saved = listOf("nas", "owner", "2", "1")
    private val empty = listOf("", "", "0", "0")
    @Test fun restorationWaitsForTheSameOwnerAndKeepsThePage() {
        assertEquals(BackupNavigation.WAIT_FOR_OWNER, backupNavigation(saved, empty, true, false))
        for (event in listOf(saved, listOf("nas","owner","0","0"), listOf("nas","owner","2","2")))
            assertEquals(BackupNavigation.KEEP, backupNavigation(saved, event, false, false))
    }
    @Test fun signedOutOrDifferentOwnerUsesNormalNavigation() {
        for (event in listOf(empty, listOf("nas","other","0","0"), listOf("other","owner","0","0")))
            assertEquals(BackupNavigation.NORMAL, backupNavigation(saved, event, false, false))
        assertEquals(BackupNavigation.NORMAL, backupNavigation(saved, listOf("","","3","0"), true, false))
        assertEquals(BackupNavigation.NORMAL, backupNavigation(saved, saved, false, true))
        assertEquals(BackupNavigation.NORMAL, backupNavigation(null, saved, true, false))
    }
}
