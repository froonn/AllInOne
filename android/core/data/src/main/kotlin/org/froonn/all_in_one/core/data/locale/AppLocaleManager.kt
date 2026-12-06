package org.froonn.all_in_one.core.data.locale

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import org.froonn.all_in_one.core.model.AppLanguage

interface AppLocaleManager {
    fun getCurrentLanguage(): AppLanguage
    fun setLanguage(language: AppLanguage)
}

class AndroidAppLocaleManager(
    private val context: Context,
) : AppLocaleManager {

    private val localeManager: LocaleManager?
        get() = context.getSystemService(LocaleManager::class.java)

    override fun getCurrentLanguage(): AppLanguage {
        val locales = localeManager?.applicationLocales
        if (locales == null || locales.isEmpty) return AppLanguage.SYSTEM
        return AppLanguage.fromTag(locales.get(0)?.toLanguageTag())
    }

    override fun setLanguage(language: AppLanguage) {
        val target = if (language.languageTag == null) {
            LocaleList.getEmptyLocaleList()
        } else {
            LocaleList.forLanguageTags(language.languageTag)
        }
        localeManager?.applicationLocales = target
    }
}
