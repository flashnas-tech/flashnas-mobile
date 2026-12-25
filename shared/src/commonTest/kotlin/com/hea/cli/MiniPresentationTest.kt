package com.hea.cli
import com.hea.cli.mobile.miniapp.*
import kotlin.test.*
import kotlinx.serialization.json.*
class MiniPresentationTest {
    @Test fun repairNeedsMatchingSupportedSourceAndCannotDowngrade() {
        val metadata = MiniCatalogMetadata("Camera", emptyMap(), "camera", "", emptyList(), true, 1, emptyList())
        val source = MiniCatalogEntry("nvr", "release", "4.5.6", "test", metadata)
        val local = MiniLocalVersion("4.5.6", null, true)
        assertFalse(canRepairMiniApp("nvr", local, null))
        assertFalse(canRepairMiniApp("sync", local, source))
        assertFalse(canRepairMiniApp("nvr", local, source.copy(hostSupported = false)))
        assertFalse(canRepairMiniApp("nvr", local, source.copy(version = "4.5.5")))
        assertTrue(canRepairMiniApp("nvr", local, source))
        assertTrue(canRepairMiniApp("nvr", local.copy(bundled = false), source.copy(version = "4.5.10")))
    }

    @Test fun installedAndCandidateFactsDoNotConfuseTestSelectionWithInstalledVersion() {
        assertEquals(MiniPrimaryAction.INSTALL,miniPrimaryAction(null,"1.0.0"))
        assertEquals(MiniPrimaryAction.INSTALL,miniPrimaryAction(MiniLocalVersion("1.0.0",null,true),"1.0.1"))
        val test=MiniLocalVersion("1.0.2","test",false)
        assertEquals(MiniPrimaryAction.OPEN,miniPrimaryAction(test,"1.0.1"))
        assertEquals("test",test.label)
        assertEquals(MiniPrimaryAction.OPEN,miniPrimaryAction(test,"1.0.2"))
        assertEquals(MiniPrimaryAction.UPDATE,miniPrimaryAction(test,"1.1.0"))
        assertEquals(MiniPrimaryAction.UPDATE,miniPrimaryAction(test,"10.0.0"))
        val reference=MiniCloudReference("release","a".repeat(64),"test")
        assertEquals(reference,MiniCloudReference.parse(Json.parseToJsonElement(reference.json().toString()).jsonObject))
        assertNull(MiniCloudReference("release","a".repeat(64)).label)
        assertFailsWith<IllegalArgumentException> {MiniCloudReference("release","a".repeat(64),"garbage")}
    }
}
