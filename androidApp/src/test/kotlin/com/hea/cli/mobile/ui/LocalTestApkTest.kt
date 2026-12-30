package com.hea.cli.mobile.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTestApkTest {
    private val installed = LocalApkIdentity("tech.flashnas.client", 506, setOf("signer"))

    @Test fun sameBuildOrUpgradeCanProceedToSystemConfirmation() {
        assertTrue(installed.permitsReplacement(installed))
        assertTrue(installed.permitsReplacement(installed.copy(code = 507)))
    }

    @Test fun downgradeDifferentAppAndMissingOrChangedSignersAreRejected() {
        assertFalse(installed.permitsReplacement(installed.copy(code = 505)))
        assertFalse(installed.permitsReplacement(installed.copy(name = "another.app")))
        assertFalse(installed.permitsReplacement(installed.copy(signers = setOf("other"))))
        assertFalse(installed.permitsReplacement(installed.copy(signers = setOf("signer", "other"))))
        val unsigned = installed.copy(signers = emptySet())
        assertFalse(unsigned.permitsReplacement(unsigned))
    }
}
