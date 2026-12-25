package com.hea.cli.mobile.client

import com.hea.cli.mobile.backup.*
import com.hea.cli.protocol.common.*
import kotlinx.serialization.json.*

internal const val BACKUP_VERIFY_BATCH_SIZE = 100

/** Both native platforms use the same bounded protocol and identity/repair decisions. */
internal suspend fun verifyBackupBatch(
    api: ServerAccountApi,
    policy: BackupPolicy,
    items: List<BackupItem>,
    catalog: BackupCatalog,
    albumFor: suspend (BackupItem) -> String?,
): Outcome<List<RemoteBackupProbe>> {
    if (catalog.scope != policy.scope || items.any { it.source.id.isBlank() }) return Outcome.Failure(ProtocolFailure.InvalidInput)
    val results = mutableListOf<RemoteBackupProbe>()
    for (batch in items.chunked(BACKUP_VERIFY_BATCH_SIZE)) {
        val mappings = mutableListOf<BackupMapping?>()
        val albums = mutableListOf<String?>()
        val inputs = batch.map { item ->
            val mapping = when (val loaded = catalog.find(policy.id, item.source)) {
                is Outcome.Failure -> return loaded
                is Outcome.Success -> loaded.value
            }
            mappings += mapping
            val album = albumFor(item)
            albums += album
            buildJsonObject {
                album?.let { put("albumId", it) }
                mapping?.remoteFileId?.let { put("mappedItemId", it) }
                put("expectedPath", ServerContract.target(policy.destinationFor(item).value.trimEnd('/') + "/" + item.fileName))
            }
        }
        val response = api.verifyBackup(JsonArray(inputs))
        val rows = response["items"] as? JsonArray ?: fail("invalid_response")
        if (rows.size != batch.size) fail("invalid_response")
        for ((index, raw) in rows.withIndex()) {
            val row = raw as? JsonObject ?: fail("invalid_response")
            val member = (row["member"] as? JsonPrimitive)?.booleanOrNull ?: fail("invalid_response")
            if (!row.containsKey("file")) fail("invalid_response")
            val file = row["file"]
            if (file == JsonNull) {
                if (member) fail("invalid_response")
                results += RemoteBackupProbe(false, false)
            } else {
                val value = file as? JsonObject ?: fail("invalid_response")
                val node = decodeServerNode(value)
                if (value.text("itemId").isBlank() || node.kind != com.hea.cli.fs.FsNodeKind.FILE || node.sizeBytes == null || node.sizeBytes < 0) fail("invalid_response")
                if (!member && albums[index] != null) {
                    // Only an exact persisted mapping may repair membership.
                    if (mappings[index]?.remoteFileId != node.id) fail("invalid_response")
                    api.ensureAlbumMember(requireNotNull(albums[index]), value.obj("location").text("spaceId"), node.id)
                }
                results += RemoteBackupProbe(true, true, node.id, node.revision, node.sizeBytes, mapping = mappings[index])
            }
        }
    }
    return Outcome.Success(results)
}
