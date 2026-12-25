package com.hea.cli

import com.hea.cli.mobile.client.ClientMediaRules
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClientPreviewPresentationTest {
    @Test fun ordinaryDocumentOutsideMediaSequenceHasNoNavigation() {
        assertFalse(ClientMediaRules.showPreviewNavigation(-1, 0, false))
        assertFalse(ClientMediaRules.showPreviewNavigation(-1, 3, true))
    }
    @Test fun singleMediaHidesControlsButPagedMediaCanContinue() {
        assertFalse(ClientMediaRules.showPreviewNavigation(0, 1, false))
        assertTrue(ClientMediaRules.showPreviewNavigation(0, 1, true))
        assertTrue(ClientMediaRules.showPreviewNavigation(1, 2, false))
    }
}
