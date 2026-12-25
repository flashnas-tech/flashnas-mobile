package com.hea.cli.mobile.client

import kotlinx.serialization.json.*
import kotlin.test.*

/** iOS consumes the shared transfer contract; never duplicate its business rules in Swift. */
class AppleFileTransferContractTest {
    private val source = "/spaces/sp_fixture/files/source.txt"
    private val destination = "/spaces/sp_fixture/files/target"
    private fun result(outcome: String) = Json.parseToJsonElement("""{"status":"completed","outcomes":[$outcome]}""").jsonObject
    private fun completed(path: String) = """{"status":"completed","source":{"spaceId":"sp_fixture","path":"source.txt"},"file":{"location":{"spaceId":"sp_fixture","path":"$path"}}}"""

    @Test fun directoryBoundariesAndSameParentDifferBetweenCopyAndMove() {
        val root = "/spaces/sp_fixture/files"
        val directory = "$root/folder"
        assertTrue(FileTransferRules.destinationAllowed(source, root, false))
        assertFalse(FileTransferRules.destinationAllowed(source, root, true))
        assertFalse(FileTransferRules.destinationAllowed(directory, directory, false))
        assertFalse(FileTransferRules.destinationAllowed(directory, "$directory/child", true))
        assertTrue(FileTransferRules.destinationAllowed(directory, "$root/folder-other", true))
    }
    @Test fun overwriteIsNeverRequestedAndKeepBothRequiresExplicitChoice() {
        for (moving in listOf(false,true)) {
            assertEquals("fail", FileTransferRules.params(source,destination,moving,false).text("conflict"))
            assertEquals("autoRename", FileTransferRules.params(source,destination,moving,true).text("conflict"))
        }
    }
    @Test fun actualRenamedPathIsReturnedAndWrongDestinationIsRejected() {
        assertEquals("$destination/source (1).txt", FileTransferRules.completedPath(result(completed("target/source (1).txt")),source,destination))
        assertEquals("invalid_response", assertFailsWith<ClientException> {
            FileTransferRules.completedPath(result(completed("elsewhere/source.txt")),source,destination)
        }.code)
    }
    @Test fun conflictRemainsRecoverableAndPendingNeverBecomesSuccess() {
        val conflict = result("""{"status":"failed","source":{"spaceId":"sp_fixture","path":"source.txt"},"error":{"code":"ALREADY_EXISTS"}}""")
        assertEquals("already_exists", assertFailsWith<ClientException> {FileTransferRules.completedPath(conflict,source,destination)}.code)
        val accepted = Json.parseToJsonElement("""{"status":"accepted","job":{"id":"fixture"}}""").jsonObject
        assertEquals("operation_pending", assertFailsWith<ClientException> {FileTransferRules.completedPath(accepted,source,destination)}.code)
    }
    @Test fun foreignSourceAndPartialOutcomesCannotBeShownAsSuccess() {
        val foreign = result(completed("target/source.txt").replace("sp_fixture","sp_other"))
        val two = result(completed("target/source.txt")+","+completed("target/other.txt"))
        for (value in listOf(foreign,two)) assertEquals("invalid_response", assertFailsWith<ClientException> {
            FileTransferRules.completedPath(value,source,destination)
        }.code)
    }
}
