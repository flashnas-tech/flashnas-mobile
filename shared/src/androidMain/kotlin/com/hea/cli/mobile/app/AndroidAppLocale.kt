package com.hea.cli.mobile.app

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.hea.cli.protocol.common.Outcome
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Same supported languages as web; native notifications follow the app preference. */
class AndroidAppLocale(context: Context, private val store: AppStore) {
    private val base = context.applicationContext
    private val selection = MutableStateFlow<String?>(null)
    val selectedTag = selection.asStateFlow()
    fun context(): Context {
        val selected = selection.value ?: return base
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(Locale.forLanguageTag(selected)))
        return base.createConfigurationContext(config)
    }
    internal fun apply(tag: String?) { selection.value = tag?.takeIf { it in supported } }
    suspend fun select(tag: String?): Outcome<Unit> = store.selectAppLanguage(tag).also {
        if (it is Outcome.Success) apply(tag)
    }
    companion object {
        val supported = AppLanguages.tags
    }
}
