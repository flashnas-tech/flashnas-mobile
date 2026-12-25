package com.hea.cli.mobile.client

/** Space identity is not a user ID, a host path, or a label. Shared by Android/iOS. */
object SpacePaths {
    fun personalId(userId: String): String = "sp_$userId"
    fun root(spaceId: String): String = "/spaces/$spaceId/files"
    fun personalRoot(userId: String): String = root(personalId(userId))
    fun publicRoot(): String = root("sp_public")

    /** Unindexed entries from storage use their full path as the node ID. */
    fun storageReference(path: String, nodeId: String): String? {
        if (nodeId == path) return path
        val target = runCatching { ServerContract.target(path) }.getOrNull() ?: return null
        val reference = "/spaces/${target.text("spaceId")}/items/$nodeId"
        return reference.takeIf { runCatching { ServerContract.target(it) }.isSuccess }
    }

    /** Resolve a file's containing logical directory, preserving its space identity. */
    fun parentFile(path: String): String? {
        val target = runCatching { ServerContract.target(path) }.getOrNull() ?: return null
        return if (target.text("path").isNotEmpty()) path.substringBeforeLast('/') else null
    }

    /** Pure containment inside an already selected logical directory; never grants access. */
    fun withinDirectory(path: String, directory: String): Boolean {
        val child = runCatching { ServerContract.target(path) }.getOrNull() ?: return false
        val parent = runCatching { ServerContract.target(directory) }.getOrNull() ?: return false
        if (!child.containsKey("path") || !parent.containsKey("path") || child.text("spaceId") != parent.text("spaceId")) return false
        val relative = child.text("path"); val root = parent.text("path")
        return root.isEmpty() || relative == root || relative.startsWith("$root/")
    }

    /** Pure catalog boundary matching. Does not infer object type, existence or write permission. */
    fun authorizedPath(path: String, catalog: ClientSpaceCatalog): ClientAuthorizedPath? {
        val target = runCatching { ServerContract.target(path) }.getOrNull() ?: return null
        if (!target.containsKey("path")) return null // An item ID does not reveal its containing directory.
        val space = catalog.spaces.singleOrNull { it.spaceId == target.text("spaceId") } ?: return null
        val kind = space.kind ?: return null
        if (kind == ClientSpaceKind.DIRECT && space.name.isBlank()) return null
        val relative = target.text("path")
        val roots = space.roots.distinct()
        if (roots.any { runCatching { ServerContract.path(fields("spaceId" to space.spaceId, "path" to it)) }.isFailure }) return null
        val authorized = roots.filter { it.isEmpty() || relative == it || relative.startsWith("$it/") }
            .maxByOrNull { it.length } ?: return null
        return ClientAuthorizedPath(kind, space.name, path,
            ServerContract.path(fields("spaceId" to space.spaceId, "path" to authorized)))
    }

    /** Freeze an explicit entry, or revalidate a retained window without widening its boundary.
     * The catalog remains the only grant matcher; boundary alone never grants access.
     */
    fun navigationPath(path: String, boundary: String, catalog: ClientSpaceCatalog): ClientAuthorizedPath? {
        if (!withinDirectory(path, boundary)) return null
        val target = authorizedPath(path, catalog) ?: return null
        return when {
            withinDirectory(target.authorizedRoot, boundary) -> target
            withinDirectory(boundary, target.authorizedRoot) -> target.copy(authorizedRoot = boundary)
            else -> null
        }
    }

    /** Pure display resolution. No IO, URL decoding, permission inference or current-folder fallback. */
    fun containingLocation(path: String, catalog: ClientSpaceCatalog): ClientFileLocation? {
        val objectPath = authorizedPath(path, catalog) ?: return null
        if (path == objectPath.authorizedRoot) return null
        val parent = parentFile(path) ?: return null
        if (!withinDirectory(parent, objectPath.authorizedRoot)) return null
        val parentRelative = ServerContract.target(parent).text("path")
        return ClientFileLocation(objectPath.kind, objectPath.spaceName,
            parentRelative.takeIf { it.isNotEmpty() }?.split('/') ?: emptyList(), parent,
            objectPath.authorizedRoot)
    }

    /** Decoded logical paths: do not URL-decode a literal filename such as %20.jpg. */
    fun relativeDisplay(path: String): String {
        if (!path.startsWith("/spaces/")) return path
        val parts = path.split('/')
        return if (parts.size >= 4 && parts[3] == "files") "/" + parts.drop(4).joinToString("/") else ""
    }

    /** Preserve the server's native spelling, never use the phone's Path implementation. */
    fun nativeDisplay(nativePath: String): String {
        val extended = "\\\\?\\"
        if (nativePath.startsWith(extended + "UNC\\", ignoreCase = true)) {
            val suffix = nativePath.substring(extended.length + 4)
            val parts = suffix.split('\\', limit = 3)
            return if (parts.size >= 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty())
                "\\\\" + suffix else nativePath
        }
        val local = nativePath.removePrefix(extended)
        return if (nativePath.startsWith(extended) && local.length >= 3 &&
            (local[0] in 'A'..'Z' || local[0] in 'a'..'z') && local[1] == ':' && local[2] == '\\') local else nativePath
    }
}
