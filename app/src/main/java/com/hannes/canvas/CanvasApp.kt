package com.hannes.canvas

import android.app.Application
import android.app.LocaleManager
import com.hannes.canvas.settings.AppLanguage
import com.hannes.canvas.settings.LocaleHelper
import com.hannes.canvas.settings.SettingsRepository
import com.hannes.canvas.ui.CanvasController

class CanvasApp : Application() {
    lateinit var settings: SettingsRepository
        private set
    lateinit var controller: CanvasController
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(this)
        controller = CanvasController(settings)
        syncLanguage()
    }

    /**
     * The app defaults to English regardless of the system language. If the user picked
     * a language in the system's per-app language settings, adopt it.
     */
    private fun syncLanguage() {
        val lm = getSystemService(LocaleManager::class.java) ?: return
        val locales = lm.applicationLocales
        if (locales.isEmpty) {
            LocaleHelper.apply(this, settings.current.language)
        } else {
            val tag = locales[0].language
            val lang = AppLanguage.entries.firstOrNull { it.tag == tag } ?: AppLanguage.ENGLISH
            if (lang != settings.current.language) settings.update { it.copy(language = lang) }
            if (tag != lang.tag) LocaleHelper.apply(this, lang)
        }
    }
}
