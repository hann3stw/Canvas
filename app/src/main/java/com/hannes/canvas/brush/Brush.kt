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
    /** Tilted pen flattens the tip into an ellipse along the pen (side shading, 0..1). */
    val tiltRoundness: Float = 0f,
    val sizeJitter: Float = 0f,
    val opacityJitter: Float = 0f,
    /** Faster strokes get thinner / lighter (0..1). */
    val speedSize: Float = 0f,
    val speedOpacity: Float = 0f,
    /** Optional response curves (x0, y0, x1, y1, ...) applied to the pressure for size / opacity. */
    val pressureSizeCurve: List<Float> = emptyList(),
    val pressureOpacityCurve: List<Float> = emptyList(),

    // Shape extras
    /** Stamps per dab (Procreate "shape count"). */
    val shapeCount: Int = 1,
    val shapeCountJitter: Float = 0f,
    /** Overlap saturation for dense (Procreate) brushes: shape x grain becomes 1 - (1 - f)^boost. */
    val densityBoost: Float = 1f,

    // Grain extras
    /** Grain rotation in degrees. */
    val grainRotation: Float = 0f,
    /** Grain tile scales with the brush size (moving grain). */
    val grainFollowSize: Boolean = false,
    /** Random grain depth reduction per stroke (0..1). */
    val grainDepthJitter: Float = 0f,
    /** Random grain offset at every stroke start. */
    val grainOffsetJitter: Boolean = false,

    // Taper (fractions of [TAPER_LENGTH_PX])
    val taperStart: Float = 0f,
    val taperEnd: Float = 0f,
    /** How thin the tip gets (1 = a point). */
    val taperSize: Float = 0.8f,
    /** How transparent the tip gets. */
    val taperOpacity: Float = 0f,

    // Color dynamics: per dab ("stamp") jitter
    val colorJitterHue: Float = 0f,
    val colorJitterSaturation: Float = 0f,
    val colorJitterLightness: Float = 0f,
    val colorJitterDarkness: Float = 0f,
    // per stroke jitter
    val strokeJitterHue: Float = 0f,
    val strokeJitterSaturation: Float = 0f,
    val strokeJitterLightness: Float = 0f,
    val strokeJitterDarkness: Float = 0f,
    // pressure / tilt to color
    val pressureHue: Float = 0f,
    val pressureSaturation: Float = 0f,
    val pressureBrightness: Float = 0f,
    val pressureSecondary: Float = 0f,
    val tiltHue: Float = 0f,
    val tiltSaturation: Float = 0f,
    val tiltBrightness: Float = 0f,
    val tiltSecondary: Float = 0f,

    // Medium (real material behaviour)
    /** Dry media: pigment catches on the paper peaks, pressure fills the valleys (0..1). */
    val paperTooth: Float = 0f,
    /** Grain of the tooth: 0 = paper structure, 1 = pixel-fine pigment grain (graphite, dust). */
    val toothFineness: Float = 0f,
    /** Wet media: crisp, darker drying edges (0..1). */
    val wetEdges: Float = 0f,
    /** Pigment settles in the paper valleys (0..1). */
    val granulation: Float = 0f,
    /** Cloudy, uneven pigment density (0..1). */
    val pigmentVariation: Float = 0f,
    /** Transparent paint: overlapping colors mix like glazes (multiply). */
    val transparentPigment: Boolean = false,
    /** Waxy layers (colored pencil, crayon): a new color mixes with the one underneath like pigment. */
    val pigmentLayering: Boolean = false,

    // Wet mix: paint mixes with the colors already on the layer
    val wetDilution: Float = 0f,
    /** Paint load; 0 = never runs out, small values = runs dry quickly. */
    val wetCharge: Float = 0f,
    val wetPull: Float = 0f,
    val wetJitter: Float = 0f,

    // Color mixing (opaque paint): the brush carries a reservoir of color
    /** How much of the color under the brush is picked up and dragged along (0..1, per brush width). */
    val colorPickup: Float = 0f,
    /** How quickly the brush refills with the fresh paint color (0..1, per brush width). */
    val colorReload: Float = 0.3f,
    /** How much of the paint underneath is dragged along and blended in, softening its edges (0..1). */
    val colorStretch: Float = 0.3f,
) {
    @get:StringRes
    val nameRes: Int?
        get() = BuiltinBrushes.nameRes(builtinKey)

    val isBuiltin: Boolean get() = builtinKey != null

    /** Needs per-dab color (second render pass). */
    val hasColorDynamics: Boolean
        get() = colorJitterHue > 0f || colorJitterSaturation > 0f || colorJitterLightness > 0f ||
            colorJitterDarkness > 0f || strokeJitterHue > 0f || strokeJitterSaturation > 0f ||
            strokeJitterLightness > 0f || strokeJitterDarkness > 0f || pressureHue > 0f ||
            pressureSaturation > 0f || pressureBrightness > 0f || pressureSecondary > 0f ||
            tiltHue > 0f || tiltSaturation > 0f || tiltBrightness > 0f || tiltSecondary > 0f ||
            wetDilution > 0f || colorPickup > 0f

    companion object {
        const val SHAPE_ROUND = "round"
        /** Taper length 1.0 in document pixels. */
        const val TAPER_LENGTH_PX = 600f

        /** Piecewise-linear evaluation of a curve given as x0, y0, x1, y1, ... */
        fun evalCurve(c: List<Float>, x: Float): Float {
            if (c.size < 4) return x
            if (x <= c[0]) return c[1]
            var i = 2
            while (i < c.size) {
                if (x <= c[i]) {
                    val x0 = c[i - 2]; val y0 = c[i - 1]
                    val t = if (c[i] > x0) (x - x0) / (c[i] - x0) else 1f
                    return y0 + (c[i + 1] - y0) * t
                }
                i += 2
            }
            return c[c.size - 1]
        }
    }
}

@Composable
fun Brush.displayName(): String =
    if (name.isNotEmpty()) name else nameRes?.let { stringResource(it) } ?: id
