package com.hea.cli.mobile.client

/** Display only. Never parse this text back into a file reference or an authorization boundary. */
object ClientPathDisplay {
    fun format(root: String, segments: List<String>, nativeRoot: Boolean): String {
        val label = if (nativeRoot) SpacePaths.nativeDisplay(root) else root
        if (segments.isEmpty()) return label
        val drive = label.length >= 2 && (label[0] in 'A'..'Z' || label[0] in 'a'..'z') && label[1] == ':' &&
            (label.length == 2 || label[2] == '/' || label[2] == '\\')
        val unc = label.startsWith("\\\\") && label.drop(2).split('\\').take(2).let {
            it.size == 2 && it.all(String::isNotEmpty)
        }
        val separator = when {
            !nativeRoot -> null
            label.startsWith('/') && !label.startsWith("//") -> "/"
            drive -> if (label.getOrNull(2) == '/') "/" else "\\"
            unc -> "\\"
            else -> null
        }
        return if (separator == null) (listOf(label) + segments).joinToString(" / ")
        else label + (if (label.endsWith(separator)) "" else separator) + segments.joinToString(separator)
    }

    fun location(value: ClientFileLocation, scopeLabel: String): String =
        format(scopeLabel, value.directorySegments, value.kind == ClientSpaceKind.DIRECT)

    fun boundary(value: ClientAuthorizedPath, scopeLabel: String, descendants: List<String>): String {
        val relative = SpacePaths.relativeDisplay(value.authorizedRoot).removePrefix("/")
        val segments = if (relative.isEmpty()) emptyList() else relative.split('/')
        return format(scopeLabel, segments + descendants, value.kind == ClientSpaceKind.DIRECT)
    }
}
