package com.hea.cli

import com.hea.cli.common.scope.*
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.client.*
import com.hea.cli.mobile.task.*
import com.hea.cli.protocol.common.RemotePath
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class BackupRecoveryApiTest {
    private val owner = AccountScope(ServerIdentity("nas"), "user")
    private val root = "/spaces/sp_user/files/Pictures"
    private val path = "$root/p 1.jpg"
    private val source = SourceAlbum.android("phone", "external", "1", "Photos", "Pictures/").json()
    private val task = TaskRecord(TaskRef(owner, "job"), TaskRequest(owner,
        TaskPayload.Backup(BackupKind.PHOTO_BACKUP, "p", ContentRef("photo"), "v", RemotePath(root),
            "p 1.jpg", backupRoot = RemotePath(root)), "key"), TaskState.RUNNING, 3)
    private val file = fields("itemId" to "id", "kind" to "file", "size" to 4, "location" to ServerContract.target(path))
    private fun response(vararg rows: JsonObject) = fields("items" to JsonArray(rows.toList()))
    private val present = fields("file" to file, "member" to true)
    private suspend fun probe(api: ServerAccountApi) = BackupAlbumRecovery.Window(owner)
        .forTask(owner, api) { mapOf(root to setOf("default")) }.resolve(source, task, 4)

    @Test fun onlyExplicitAbsenceCanStartAnUpload() = runTest {
        for (bad in listOf(fields(), response(), response(present, present), response(fields("member" to false)),
            response(fields("file" to JsonNull, "member" to true)), response(fields("file" to file)),
            response(fields("file" to file, "member" to false)), response(fields("file" to file, "member" to "true")),
            response(fields("file" to JsonObject(file - "itemId"), "member" to true)),
            response(fields("file" to JsonObject(file + fields("size" to -1)), "member" to true)),
            response(fields("file" to JsonObject(file + fields("kind" to "directory")), "member" to true)),
            response(fields("file" to JsonObject(file + fields("location" to ServerContract.target("$root/other"))), "member" to true)))) {
            val api = ServerAccountApi { method, _, _ ->
                assertEquals("gallery.verifyBackup", method)
                bad
            }
            assertFailsWith<ClientException> { probe(api) }
        }
        for (code in listOf("permission_denied", "offline", "invalid_response")) {
            assertEquals(code, assertFailsWith<ClientException> {
                probe(ServerAccountApi { _, _, _ -> throw ClientException(code) })
            }.code)
        }
    }

    @Test fun changesBetweenPathAndMembershipChecksCannotTriggerRepairOrUpload() = runTest {
        val alternatives = listOf(fields("itemId" to "new"), fields("size" to 8),
            fields("location" to ServerContract.target("/spaces/sp_other/files/Pictures/p 1.jpg")))
        for (changed in alternatives.map { JsonObject(file + it) } + JsonNull) {
            val api = ServerAccountApi { method, params, _ ->
                when (method) {
                    "gallery.list" -> fields("pagination" to fields("hasMore" to false),
                        "albums" to JsonArray(listOf(fields("albumId" to "a", "source" to source,
                            "uploadDirectory" to ServerContract.target(root)))))
                    "gallery.verifyBackup" -> {
                        val item = params.rows("items").single()
                        assertEquals(ServerContract.target(path), item.obj("expectedPath"))
                        if ("mappedItemId" in item) response(fields("file" to changed, "member" to false))
                        else response(present)
                    }
                    else -> error("Unexpected write $method")
                }
            }
            assertEquals("backup_gallery_changed", assertFailsWith<ClientException> { probe(api) }.code)
        }
    }
}
