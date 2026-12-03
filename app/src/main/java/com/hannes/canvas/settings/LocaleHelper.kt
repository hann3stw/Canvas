package com.hannes.canvas.settings

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList

/**
 * In-app language selection, independent of the system language.
 * Uses the platform per-app language API (Android 13+, which is what
 * AppCompatDelegate.setApplicationLocales delegates to on these versions).
 */
object LocaleHelper {
    fun apply(context: Context, language: AppLanguage) {
        val lm = context.getSystemService(LocaleManager::class.java) ?: return
        val wanted = LocaleList.forLanguageTags(language.tag)
        if (lm.applicationLocales.toLanguageTags() != wanted.toLanguageTags()) {
            lm.applicationLocales = wanted
        }
    }
}
