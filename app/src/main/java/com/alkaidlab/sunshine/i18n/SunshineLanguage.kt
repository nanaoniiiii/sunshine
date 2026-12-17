package com.alkaidlab.sunshine.i18n

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class AppLanguage(val tag: String) {
    SYSTEM(""), CHINESE("zh-Hans"), ENGLISH("en");

    internal fun usesEnglish(systemLanguage: String?): Boolean = when (this) {
        CHINESE -> false
        ENGLISH -> true
        SYSTEM -> !systemLanguage.equals("zh", ignoreCase = true)
    }

    companion object {
        internal fun fromTag(tag: String?): AppLanguage = when (tag?.substringBefore('-')?.lowercase()) {
            "zh" -> CHINESE
            "en" -> ENGLISH
            else -> SYSTEM
        }
    }
}

data class LanguageState(val choice: AppLanguage, val english: Boolean)

object SunshineLanguage {
    private val value = MutableStateFlow(LanguageState(AppLanguage.SYSTEM, false))
    val state: StateFlow<LanguageState> = value
    fun isEnglish(): Boolean = value.value.english

    private fun prefs(context: Context) = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun initialize(context: Context) {
        val manager = if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java) else null
        val selected = if (Build.VERSION.SDK_INT >= 33 && manager != null) {
            // Android's own App language screen and Sunshine's setting share the same value.
            AppLanguage.fromTag(manager.applicationLocales[0]?.toLanguageTag())
        } else AppLanguage.fromTag(prefs(context).getString("language", null))
        val system = if (Build.VERSION.SDK_INT >= 33 && manager != null) manager.systemLocales
            else android.content.res.Resources.getSystem().configuration.locales
        value.value = LanguageState(selected, selected.usesEnglish(system[0]?.language))
    }

    /** Returns true when the caller must recreate its older Android Activity. */
    fun select(context: Context, selection: AppLanguage): Boolean {
        if (selection == value.value.choice) return false
        val manager = if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java) else null
        if (Build.VERSION.SDK_INT >= 33 && manager != null) {
            manager.applicationLocales = if (selection == AppLanguage.SYSTEM) LocaleList.getEmptyLocaleList()
                else LocaleList.forLanguageTags(selection.tag)
            initialize(context)
            return false
        }
        prefs(context).edit().putString("language", selection.tag).apply()
        initialize(context)
        return true
    }

    /** Privileged user services run outside the app; their owning app supplies only this display preference. */
    fun setServiceLanguage(english: Boolean) {
        value.value = LanguageState(if (english) AppLanguage.ENGLISH else AppLanguage.CHINESE, english)
    }
}

fun tr(chinese: String, english: String): String = if (SunshineLanguage.isEnglish()) english else chinese
