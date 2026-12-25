package com.hea.cli.mobile.app

import com.hea.cli.protocol.common.Outcome
import com.hea.cli.protocol.common.ProtocolFailure

/** Persist the existing preference tags. The resource spelling, order and names
 * follow deployment/locales.json, checked by check_product_locales.py. */
data class AppLanguage(val tag: String, val resourceId: String, val nativeName: String)

object AppLanguages {
    val options = listOf(
        AppLanguage("zh-CN", "zh-Hans", "简体中文"),
        AppLanguage("zh-TW", "zh-Hant", "繁體中文"),
        AppLanguage("en-US", "en", "English"),
        AppLanguage("de-DE", "de", "Deutsch"),
        AppLanguage("fr-FR", "fr", "Français"),
        AppLanguage("es-ES", "es", "Español"),
        AppLanguage("pt-BR", "pt-BR", "Português (Brasil)"),
        AppLanguage("it-IT", "it", "Italiano"),
        AppLanguage("ru-RU", "ru", "Русский"),
        AppLanguage("ja-JP", "ja", "日本語"),
        AppLanguage("ko-KR", "ko", "한국어"),
        AppLanguage("nl-NL", "nl", "Nederlands"),
        AppLanguage("pl-PL", "pl", "Polski"),
        AppLanguage("sv-SE", "sv", "Svenska"),
        AppLanguage("tr-TR", "tr", "Türkçe"),
        AppLanguage("uk-UA", "uk", "Українська"),
    )
    internal val tags = options.map { it.tag }.toSet()

    fun selected(tag: String?): AppLanguage? = options.firstOrNull { it.tag == tag }

    /** Match language/script first. Keep an unsupported system language visible
     * to the user, but resolve its product strings to English. */
    fun match(identifier: String): AppLanguage? {
        val parts = identifier.substringBefore('@').replace('_', '-').lowercase().split('-')
        val language = parts.first()
        if (language == "zh") {
            val traditional = "hant" in parts || ("hans" !in parts && parts.any { it in setOf("hk", "mo", "tw") })
            return selected(if (traditional) "zh-TW" else "zh-CN")
        }
        return options.firstOrNull { it.tag.substringBefore('-') == language }
    }
}

/** Re-read on a revision conflict so a concurrent consent or appearance change survives. */
internal suspend fun AppStore.selectAppLanguage(tag: String?): Outcome<Unit> {
    if (tag != null && tag !in AppLanguages.tags) return Outcome.Failure(ProtocolFailure.InvalidInput)
    repeat(8) {
        val current = when (val result = load()) {
            is Outcome.Success -> result.value
            is Outcome.Failure -> return result
        }
        if (current.localeTag == tag) return Outcome.Success(Unit)
        when (val saved = save(current.copy(localeTag = tag), current.revision)) {
            is Outcome.Success -> return Outcome.Success(Unit)
            is Outcome.Failure -> if (saved.reason != ProtocolFailure.Conflict) return saved
        }
    }
    return Outcome.Failure(ProtocolFailure.Conflict)
}
