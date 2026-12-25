package com.hea.cli.fs

import com.hea.cli.common.scope.AccountScope

/** A version within the existing (device, user, normalized logical path, variant) index. */
data class PreviewVersion(val name: String, val bytes: Long?, val modified: String?) {
    fun matches(other: PreviewVersion): Boolean =
        name == other.name && bytes == other.bytes && modified == other.modified
}

data class PreviewPart(
    val scope: AccountScope, val path: AccessPath, val variant: FsContentVariant,
    val ref: ContentRef, val bytes: Long, val savedAt: Long, val modified: String? = null,
)
data class CachedPreview(val path: AccessPath, val name: String, val bytes: Long, val parts: List<PreviewPart>)

/** Platforms own file handles and reader leases. Ordinary cache only, excluding pinned downloads. */
interface PreviewCacheIndex {
    suspend fun previewParts(path: AccessPath? = null): List<PreviewPart>
    suspend fun removePreviewPart(part: PreviewPart): Boolean
    suspend fun originalVersion(path: AccessPath): PreviewVersion?
}

object PreviewFiles {
    fun version(node: FsNode) = PreviewVersion(node.name,node.sizeBytes,node.modifiedAt)
    fun isPdf(name: String, mime: String) =
        mime.substringBefore(';').equals("application/pdf", true) || name.endsWith(".pdf", true)
    fun isAudio(name: String, mime: String) =
        mime.startsWith("audio/", true) || name.substringAfterLast('.', "").lowercase() in
            setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "aiff", "wma")
    fun automatic(name: String, mime: String): Boolean {
        val type = mime.substringBefore(';').lowercase()
        return isAudio(name, mime) || isPdf(name, mime) || type == "application/msword" ||
            type.startsWith("application/vnd.openxmlformats-officedocument.") ||
            name.substringAfterLast('.', "").lowercase() in setOf(
                "doc", "docx", "rtf", "ppt", "pptx", "xls", "xlsx", "odt", "ods", "odp")
    }
    fun group(scope: AccountScope, records: List<PreviewPart>): List<CachedPreview> =
        records.filter { it.scope == scope && it.bytes >= 0 }
            .distinctBy { it.ref }.sortedByDescending { it.savedAt }
            .groupBy { it.path.normalized() }.map { (path, parts) ->
                CachedPreview(path, path.value.substringAfterLast('/'), parts.sumOf { it.bytes }, parts)
            }
    suspend fun entries(local: FsLocalStore, path: AccessPath? = null): List<CachedPreview> {
        val index = local as? PreviewCacheIndex ?: return emptyList()
        return group(local.scope, index.previewParts(path?.normalized()))
    }
    suspend fun remove(local: FsLocalStore, item: CachedPreview): Long {
        val index = local as? PreviewCacheIndex ?: return 0L
        require(item.parts.all { it.scope == local.scope && it.path.normalized() == item.path })
        var removed = 0L
        for (part in item.parts) if (index.removePreviewPart(part)) removed += part.bytes
        return removed
    }
}
