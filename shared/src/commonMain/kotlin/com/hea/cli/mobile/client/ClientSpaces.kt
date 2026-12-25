package com.hea.cli.mobile.client

import kotlinx.serialization.json.*

enum class ClientSpaceKind { PERSONAL, PUBLIC, DIRECT }

/** Server facts, not per-root write permissions or a substitute for account ownership. */
data class ClientSpaceDescriptor(
    val spaceId: String,
    val name: String,
    val kind: ClientSpaceKind?,
    val writable: Boolean,
    val roots: List<String>,
)

data class ClientSpaceCatalog(val spaces: List<ClientSpaceDescriptor>) {
    /** Preserve the existing navigation/target-picker projection from the same response. */
    fun roots(): List<ClientSpaceRoot> = spaces.flatMap { space ->
        space.roots.map { relative ->
            ClientSpaceRoot(ServerContract.path(fields("spaceId" to space.spaceId, "path" to relative)),
                ClientPathDisplay.format(space.name, if (relative.isEmpty()) emptyList() else relative.split('/'),
                    space.kind == ClientSpaceKind.DIRECT), space.writable,
                space.kind == ClientSpaceKind.DIRECT)
        }
    }
}

/** A logical object within a catalog grant, not proof of its existence or current permissions. */
data class ClientAuthorizedPath(
    val kind: ClientSpaceKind,
    val spaceName: String,
    val path: String,
    val authorizedRoot: String,
)

/** A containing directory known within one catalog; callers still own scope and freshness. */
data class ClientFileLocation(
    val kind: ClientSpaceKind,
    val spaceName: String,
    val directorySegments: List<String>,
    val directoryPath: String,
    val authorizedRoot: String,
)

internal fun decodeSpaceCatalog(value: JsonObject): ClientSpaceCatalog {
    fun string(row: JsonObject, key: String): String =
        (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("invalid_response")
    val rows = value["spaces"] as? JsonArray ?: fail("invalid_response")
    val ids = mutableSetOf<String>()
    return ClientSpaceCatalog(rows.map { element ->
        val row = element as? JsonObject ?: fail("invalid_response")
        val id = string(row, "spaceId")
        if (!ids.add(id)) fail("invalid_response")
        // Validate identity even if this space has no authorized roots.
        val identity = runCatching { ServerContract.target(SpacePaths.root(id)) }.getOrNull()
            ?: fail("invalid_response")
        if (identity.text("spaceId") != id || !identity.containsKey("path") || identity.text("path").isNotEmpty())
            fail("invalid_response")
        val name = string(row, "name")
        val kind = when (string(row, "kind")) {
            "personal" -> ClientSpaceKind.PERSONAL
            "public" -> ClientSpaceKind.PUBLIC
            "direct" -> ClientSpaceKind.DIRECT
            else -> null
        }
        val writable = (row["writable"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            ?: fail("invalid_response")
        val roots = (row["roots"] as? JsonArray ?: fail("invalid_response")).map { root ->
            val relative = (root as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("invalid_response")
            if (runCatching { ServerContract.path(fields("spaceId" to id, "path" to relative)) }.isFailure)
                fail("invalid_response")
            relative
        }
        ClientSpaceDescriptor(id, name, kind, writable, roots)
    })
}
