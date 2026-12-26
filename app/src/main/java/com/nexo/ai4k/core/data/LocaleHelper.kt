package com.nexo.ai4k.core.data

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import java.util.Locale

object LocaleHelper {
    private const val PREF_NAME = "nexo4k_locale"
    private const val KEY_LANG_TAG = "lang_tag"

    fun saveLanguageTag(context: Context, tag: String?) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (tag == null) remove(KEY_LANG_TAG) else putString(KEY_LANG_TAG, tag)
        }.apply()
    }

    fun getSavedLanguageTag(context: Context): String? {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_LANG_TAG, null)
    }

    fun wrapContext(base: Context): Context {
        val tag = getSavedLanguageTag(base) ?: return base
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocale(locale)
        } else {
            @Suppress("DEPRECATION")
            config.locale = locale
        }
        return base.createConfigurationContext(config)
    }
}
