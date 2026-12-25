package com.hea.cli.common.storage

import com.hea.cli.common.scope.AccountScope
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** Ownership is durable before creating bytes. File identifiers are interpreted only by the platform. */
data class StagedContent(
    val id: String,
    val owner: String,
    val scope: AccountScope,
    val ref: String,
    val files: List<String>,
)

object StagedContentCodec {
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    fun validId(value: String) = uuid.matches(value)
    fun encode(value: StagedContent): String = buildJsonObject {
        put("version", 1); put("id", value.id); put("owner", value.owner)
        put("device", value.scope.server.deviceId); put("user", value.scope.userId)
        put("ref", value.ref); put("files", JsonArray(value.files.map(::JsonPrimitive)))
    }.toString()
    fun decode(json: String, scope: AccountScope): StagedContent {
        val row = Json.parseToJsonElement(json).jsonObject
        require(row.getValue("version").jsonPrimitive.int == 1)
        require(row.getValue("device").jsonPrimitive.content == scope.server.deviceId && row.getValue("user").jsonPrimitive.content == scope.userId)
        return StagedContent(row.getValue("id").jsonPrimitive.content, row.getValue("owner").jsonPrimitive.content,
            scope, row.getValue("ref").jsonPrimitive.content, row.getValue("files").jsonArray.map { it.jsonPrimitive.content }).also {
            require(validId(it.id) && validId(it.owner) && it.ref.isNotBlank() && it.files.size in 1..3 && it.files.distinct().size == it.files.size)
        }
    }
    /** Exact nested string references, including persisted task checkpoints/results. Corrupt JSON throws. */
    fun references(json: String): Set<String> = buildSet {
        fun visit(value: JsonElement) {
            when (value) {
                is JsonObject -> value.values.forEach(::visit)
                is JsonArray -> value.forEach(::visit)
                is JsonPrimitive -> if (value.isString) add(value.content)
            }
        }
        visit(Json.parseToJsonElement(json).jsonObject)
    }
}

interface StagingRecoveryStore {
    suspend fun entries(): Map<String, String>
    /** Complete, fail-closed snapshot. Never return an empty set after an IO/parse failure. */
    suspend fun references(): Set<String>
    /** Validate every candidate before deleting any. Must not follow symlinks out of the account. */
    suspend fun deleteFiles(record: StagedContent)
    suspend fun forget(id: String)
}

data class StagingRecoveryResult(val deleted: Int = 0, val preserved: Int = 0, val deferred: Int = 0)

/** Called under the platform's account publication lock, before exposing a newly opened account. */
suspend fun recoverStagedContent(scope: AccountScope, owner: String, store: StagingRecoveryStore): StagingRecoveryResult {
    val entries = try { store.entries() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { return StagingRecoveryResult(deferred = 1) }
    if (entries.isEmpty()) return StagingRecoveryResult()
    var deferred = 0
    val abandoned = entries.mapNotNull { (id, json) ->
        try { StagedContentCodec.decode(json, scope).also { require(it.id == id) }.takeUnless { it.owner == owner } }
        catch (_: Exception) { deferred++; null }
    }
    if (abandoned.isEmpty()) return StagingRecoveryResult(deferred = deferred)
    val references = try { store.references() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { return StagingRecoveryResult(deferred = deferred + abandoned.size) }
    var deleted = 0; var preserved = 0
    for (entry in abandoned) {
        try {
            val keep = entry.ref in references || entry.files.any { it in references }
            if (!keep) store.deleteFiles(entry)
            store.forget(entry.id)
            if (keep) preserved++ else deleted++
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { deferred++ }
    }
    return StagingRecoveryResult(deleted, preserved, deferred)
}

/** Explicit ownership plus a complete reference snapshot; task state alone never grants deletion.
 * Paused, waiting and failed tasks are included by the store just like running tasks.
 * The current process may still publish a newly staged file, even before a task references it.
 */
suspend fun reviewAbandonedContent(scope: AccountScope, owner: String, store: StagingRecoveryStore): List<StagedContent> {
    val entries = store.entries().map { (id, json) ->
        StagedContentCodec.decode(json, scope).also { require(it.id == id) }
    }.filter { it.owner != owner }
    if (entries.isEmpty()) return emptyList()
    val references = store.references()
    return entries.filter { it.ref !in references && it.files.none(references::contains) }
}
