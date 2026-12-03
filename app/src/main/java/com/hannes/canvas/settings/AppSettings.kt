package com.hannes.canvas.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import com.hannes.canvas.R
import com.hannes.canvas.input.PressureCurve
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Actions that can be bound to an S Pen side-button gesture. */
enum class PenAction(@StringRes val label: Int) {
    ERASER(R.string.action_eraser),
    NEXT_BRUSH(R.string.action_next_brush),
    UNDO(R.string.action_undo),
    REDO(R.string.action_redo),
    EYEDROPPER(R.string.action_eyedropper),
    SWAP_COLOR(R.string.action_swap_color),
    NEXT_LAYER(R.string.action_next_layer),
    NONE(R.string.action_none),
}

enum class PenGesture(@StringRes val label: Int) {
    HOLD(R.string.gesture_hold),
    SINGLE(R.string.gesture_single),
    DOUBLE(R.string.gesture_double),
    TRIPLE(R.string.gesture_triple),
}

enum class AppLanguage(val tag: String, @StringRes val label: Int) {
    ENGLISH("en", R.string.language_english),
    GERMAN("de", R.string.language_german),
}

data class AppSettings(
    val language: AppLanguage = AppLanguage.ENGLISH,
    val penActions: Map<PenGesture, PenAction> = DEFAULT_PEN_ACTIONS,
    val clickWindowMs: Int = 350,
    val maxClickPressMs: Int = 450,
    val pressureCurve: PressureCurve = PressureCurve.DEFAULT,
    val motionPrediction: Boolean = true,
    val oneFingerPan: Boolean = true,
    val sidebarRight: Boolean = false,
    val showFeedback: Boolean = true,
    val fingerTapGestures: Boolean = true,
) {
    fun actionFor(g: PenGesture): PenAction = penActions[g] ?: PenAction.NONE

    companion object {
        val DEFAULT_PEN_ACTIONS = mapOf(
            PenGesture.HOLD to PenAction.ERASER,
            PenGesture.SINGLE to PenAction.NEXT_BRUSH,
            PenGesture.DOUBLE to PenAction.UNDO,
            PenGesture.TRIPLE to PenAction.EYEDROPPER,
        )
    }
}

/** Simple SharedPreferences-backed settings store exposing a [StateFlow]. */
class SettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    val current: AppSettings get() = _state.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
        _state.value = next
        save(next)
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        val actions = PenGesture.entries.associateWith { g ->
            prefs.getString("pen_${g.name}", null)
                ?.let { runCatching { PenAction.valueOf(it) }.getOrNull() }
                ?: d.actionFor(g)
        }
        return AppSettings(
            language = prefs.getString("language", null)
                ?.let { tag -> AppLanguage.entries.firstOrNull { it.tag == tag } } ?: d.language,
            penActions = actions,
            clickWindowMs = prefs.getInt("click_window", d.clickWindowMs),
            maxClickPressMs = prefs.getInt("max_click_press", d.maxClickPressMs),
            pressureCurve = prefs.getString("pressure_curve", null)
                ?.let { PressureCurve.decode(it) } ?: d.pressureCurve,
            motionPrediction = prefs.getBoolean("prediction", d.motionPrediction),
            oneFingerPan = prefs.getBoolean("one_finger_pan", d.oneFingerPan),
            sidebarRight = prefs.getBoolean("sidebar_right", d.sidebarRight),
            showFeedback = prefs.getBoolean("show_feedback", d.showFeedback),
            fingerTapGestures = prefs.getBoolean("finger_taps", d.fingerTapGestures),
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit().apply {
            putString("language", s.language.tag)
            PenGesture.entries.forEach { putString("pen_${it.name}", s.actionFor(it).name) }
            putInt("click_window", s.clickWindowMs)
            putInt("max_click_press", s.maxClickPressMs)
            putString("pressure_curve", s.pressureCurve.encode())
            putBoolean("prediction", s.motionPrediction)
            putBoolean("one_finger_pan", s.oneFingerPan)
            putBoolean("sidebar_right", s.sidebarRight)
            putBoolean("show_feedback", s.showFeedback)
            putBoolean("finger_taps", s.fingerTapGestures)
        }.apply()
    }
}
