package com.hannes.canvas

import android.app.Application
import android.app.LocaleManager
import com.hannes.canvas.brush.BrushLibrary
import com.hannes.canvas.brush.BrushTextures
import com.hannes.canvas.brush.PaperType
import com.hannes.canvas.settings.AppLanguage
import com.hannes.canvas.settings.LocaleHelper
import com.hannes.canvas.settings.SettingsRepository
import com.hannes.canvas.ui.CanvasController

class CanvasApp : Application() {
    lateinit var settings: SettingsRepository
        private set
    lateinit var controller: CanvasController
        private set
    lateinit var brushes: BrushLibrary
        private set
    lateinit var gallery: com.hannes.canvas.ui.GalleryController
        private set
    val drawings get() = controller.drawings

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(this)
        BrushTextures.init(this)
        brushes = BrushLibrary(this)
        // Generate the procedural brush textures up front so the first stroke doesn't stall.
        Thread({
            (listOf(PaperType.CLOUDS, PaperType.FINE) + PaperType.entries.map { it.texture } + BrushTextures.builtinShapes + BrushTextures.builtinGrains).forEach { BrushTextures.get(it) }
        }, "BrushTextures").apply { priority = Thread.MIN_PRIORITY }.start()
        controller = CanvasController(this, settings, brushes)
        gallery = com.hannes.canvas.ui.GalleryController(this, controller)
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
