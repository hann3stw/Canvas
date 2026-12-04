package com.hannes.canvas.brush

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.hannes.canvas.R
import kotlinx.serialization.Serializable

/** How the dab tip is rotated. */
@Serializable
enum class RotationMode(@StringRes val label: Int) {
    FIXED(R.string.rotation_fixed),
    DIRECTION(R.string.rotation_direction),
    PEN(R.string.rotation_pen),
}

/**
 * Stamp-based brush (Procreate principle): every dab is the shape texture,
 * multiplied with a grain texture, placed along the stroke with dynamics.
 */
@Serializable
data class Brush(
    val id: String,
    /** User-visible name. Empty for built-ins that were never renamed (localized via [builtinKey]). */
    val name: String = "",
    val builtinKey: String? = null,

    // Properties
    val minSize: Float = 1f,
    val maxSize: Float = 200f,
    val defaultSize: Float = 12f,
    val defaultOpacity: Float = 1f,

    // Stroke
    /** Dab spacing as fraction of the dab diameter. */
    val spacing: Float = 0.08f,
    /** Random offset of each dab, relative to its diameter. */
    val scatter: Float = 0f,
    /** Stabilization 0..1. */
    val smoothing: Float = 0.25f,
    /** Per-dab alpha. */
    val flow: Float = 1f,
    /** true: dabs accumulate (airbrush); false: stroke never exceeds its opacity. */
    val buildUp: Boolean = false,

    // Shape
    /** "round" (procedural, uses [hardness]), a built-in "tex:..." or an imported "img:..." texture. */
    val shape: String = SHAPE_ROUND,
    val hardness: Float = 1f,
    /** 1 = circle, smaller = squashed ellipse. */
    val roundness: Float = 1f,
    /** Base angle in degrees. */
    val angle: Float = 0f,
    val rotationMode: RotationMode = RotationMode.FIXED,
    /** Random rotation per dab, +/- degrees. */
    val rotationJitter: Float = 0f,

    // Grain
    /** null = no grain, otherwise "grain:..." built-in or imported "img:..." texture. */
    val grain: String? = null,
    /** Size of one grain tile relative to its texture (1 = 512 document px). */
    val grainScale: Float = 1f,
    /** 0 = no effect, 1 = full grain. */
    val grainDepth: Float = 0.7f,
    /** true: grain moves with every dab; false: fixed to the canvas (texturized). */
    val grainMoving: Boolean = false,

    // Dynamics
    val pressureSize: Float = 1f,
    val pressureOpacity: Float = 0f,
    val tiltSize: Float = 0f,
    val tiltOpacity: Float = 0f,
    val sizeJitter: Float = 0f,
    val opacityJitter: Float = 0f,
) {
    @get:StringRes
    val nameRes: Int?
        get() = BuiltinBrushes.nameRes(builtinKey)

    val isBuiltin: Boolean get() = builtinKey != null

    companion object {
        const val SHAPE_ROUND = "round"
    }
}

@Composable
fun Brush.displayName(): String =
    if (name.isNotEmpty()) name else nameRes?.let { stringResource(it) } ?: id
