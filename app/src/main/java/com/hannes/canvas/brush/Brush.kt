package com.hannes.canvas.brush

import androidx.annotation.StringRes
import com.hannes.canvas.R
import kotlinx.serialization.Serializable

/**
 * Stamp-based brush description. Phase 1 uses a procedural round tip;
 * shape / grain textures are added by the full brush engine.
 */
@Serializable
data class Brush(
    val id: String,
    /** Custom name (user brushes). Built-ins use [builtinKey] for a localized name. */
    val name: String = "",
    val builtinKey: String? = null,
    val minSize: Float = 1f,
    val maxSize: Float = 200f,
    val defaultSize: Float = 12f,
    val defaultOpacity: Float = 1f,
    /** Dab spacing as fraction of the dab diameter. */
    val spacing: Float = 0.08f,
    /** 1 = hard edge, 0 = fully soft. */
    val hardness: Float = 1f,
    /** Per-dab alpha. */
    val flow: Float = 1f,
    /** true: dabs accumulate (airbrush); false: stroke never exceeds its opacity. */
    val buildUp: Boolean = false,
    val pressureSize: Float = 1f,
    val pressureOpacity: Float = 0f,
    val tiltSize: Float = 0f,
    val tiltOpacity: Float = 0f,
    /** Stabilization 0..1. */
    val smoothing: Float = 0.25f,
    val scatter: Float = 0f,
) {
    @get:StringRes
    val nameRes: Int?
        get() = when (builtinKey) {
            "pen" -> R.string.brush_ink_pen
            "soft" -> R.string.brush_soft
            "airbrush" -> R.string.brush_airbrush
            "eraser_hard" -> R.string.brush_hard_eraser
            "eraser_soft" -> R.string.brush_soft_eraser
            else -> null
        }
}

/** Minimal preset set for phase 1. */
object BrushPresets {
    val pen = Brush(
        id = "pen", builtinKey = "pen", maxSize = 120f, defaultSize = 8f,
        spacing = 0.06f, hardness = 0.95f, pressureSize = 0.85f, smoothing = 0.25f,
    )
    val soft = Brush(
        id = "soft", builtinKey = "soft", maxSize = 400f, defaultSize = 60f,
        spacing = 0.08f, hardness = 0.15f, pressureSize = 0.4f, pressureOpacity = 0.8f,
        defaultOpacity = 0.8f, smoothing = 0.2f,
    )
    val airbrush = Brush(
        id = "airbrush", builtinKey = "airbrush", maxSize = 500f, defaultSize = 120f,
        spacing = 0.05f, hardness = 0f, flow = 0.06f, buildUp = true,
        pressureSize = 0.2f, pressureOpacity = 1f, smoothing = 0.15f,
    )
    val hardEraser = Brush(
        id = "eraser_hard", builtinKey = "eraser_hard", maxSize = 400f, defaultSize = 30f,
        spacing = 0.06f, hardness = 0.95f, pressureSize = 0.3f, smoothing = 0.15f,
    )
    val softEraser = Brush(
        id = "eraser_soft", builtinKey = "eraser_soft", maxSize = 500f, defaultSize = 80f,
        spacing = 0.06f, hardness = 0.1f, pressureSize = 0.2f, pressureOpacity = 0.8f,
        smoothing = 0.15f,
    )

    val all = listOf(pen, soft, airbrush, hardEraser, softEraser)
    val paintBrushes = listOf(pen, soft, airbrush)
    val eraserBrushes = listOf(hardEraser, softEraser, pen, soft, airbrush)
    fun byId(id: String) = all.firstOrNull { it.id == id }
}
