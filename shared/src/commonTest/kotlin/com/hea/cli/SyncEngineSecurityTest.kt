package com.hea.cli

import com.hea.cli.mobile.miniapp.SyncEngineSecurity
import kotlinx.serialization.json.*
import kotlin.test.*

class SyncEngineSecurityTest {
    @Test fun managementOverridesAreNotInherited() {
        for (name in listOf("STGUIADDRESS", "stguiapikey", "STGUIASSETS", "STPROFILER", "STUNPAUSED"))
            assertFalse(SyncEngineSecurity.inheritedVariableAllowed(name))
        for (name in listOf("SystemRoot", "PATH", "HOME", "TMPDIR")) assertTrue(SyncEngineSecurity.inheritedVariableAllowed(name))
    }
    @Test fun applyingFoldersKeepsControlLockedAndTransportUnchanged() {
        val input=buildJsonObject {
            put("gui", buildJsonObject { put("insecureAdminAccess", true); put("authMode", "ldap") })
            put("options", buildJsonObject { put("relaysEnabled", true); put("natEnabled", true); put("urAccepted", 3) })
            put("folders", JsonArray(emptyList()))
        }
        val output=SyncEngineSecurity.harden(input,"127.0.0.1:28384","a".repeat(64))
        val gui=output.getValue("gui").jsonObject
        assertEquals("static",gui.getValue("authMode").jsonPrimitive.content)
        assertEquals(SyncEngineSecurity.lockedPassword,gui.getValue("password").jsonPrimitive.content)
        for(flag in listOf("insecureAdminAccess","insecureSkipHostcheck","insecureAllowFrameLoading","metricsWithoutAuth","sendBasicAuthPrompt")) assertFalse(gui.getValue(flag).jsonPrimitive.boolean)
        val options=output.getValue("options").jsonObject
        assertTrue(options.getValue("relaysEnabled").jsonPrimitive.boolean)
        assertTrue(options.getValue("natEnabled").jsonPrimitive.boolean)
        assertEquals(-1, options.getValue("urAccepted").jsonPrimitive.int)
        assertEquals(input["folders"],output["folders"])
    }
    @Test fun startupConfigRejectsInjectedCredentials() {
        assertFailsWith<IllegalArgumentException> { SyncEngineSecurity.configuration(28384,22000,"x</apikey>".repeat(4)) }
        assertFailsWith<IllegalArgumentException> { SyncEngineSecurity.configuration(28384,28384,"a".repeat(64)) }
        assertContains(SyncEngineSecurity.configuration(28384,22000,"a".repeat(64)),"<insecureSkipHostcheck>false</insecureSkipHostcheck>")
    }
}
