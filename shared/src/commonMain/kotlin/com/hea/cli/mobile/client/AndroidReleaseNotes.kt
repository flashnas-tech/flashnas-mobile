package com.hea.cli.mobile.client

import com.hea.cli.mobile.app.AppLanguages

/** Presentation only. Keep the signed notes intact across language changes. A
 * null result asks the UI to show its own localized missing-translation text. */
fun androidReleaseNotes(notes: String, locale: String): String? {
    val tag = AppLanguages.match(locale)?.resourceId ?: "en"
    val text = notes.trim()
    if (text.isEmpty() || notes.length > 10_000) return null
    val languages = AppLanguages.options.associate { it.nativeName to it.resourceId }
    val first = text.substringBefore('\n').trim()
    if (first !in languages) {
        // Old manifests had no language tag. Preserve the existing Chinese
        // copy for Simplified Chinese and Latin-only copy for English.
        if (text.lineSequence().any { it.trim() in languages }) return null
        return when (tag) {
            "zh-Hans" -> text.takeIf { it.any(::isHan) && it.none { c -> c in '\u3040'..'\u30ff' || c in '\uac00'..'\ud7af' } }
            "en" -> text.takeIf { it.any(::isLatinLetter) && it.none { c -> c.isLetter() && !isLatinLetter(c) } }
            else -> null
        }
    }
    if (languages[first] != "en" || '\r' in text) return null
    val sections = mutableMapOf<String, String>()
    for (part in text.split("\n\n")) {
        val id = languages[part.substringBefore('\n')] ?: return null
        val body = part.substringAfter('\n', "").trim()
        if (id in sections || body.isEmpty() || body.lineSequence().any { it.trim() in languages }) return null
        if (id == "en" && (body.none(::isLatinLetter) || body.any(::isHan))) return null
        sections[id] = body
    }
    return sections[tag] ?: sections["en"]
}

private fun isHan(c: Char) = c in '\u3400'..'\u9fff'
private fun isLatinLetter(c: Char) = c in 'A'..'Z' || c in 'a'..'z'
