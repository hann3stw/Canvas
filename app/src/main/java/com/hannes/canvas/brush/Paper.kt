package com.hannes.canvas.brush

import androidx.annotation.StringRes
import com.hannes.canvas.R

/**
 * Paper surface of the canvas. Dry media (pencil, charcoal, chalk) catch on its peaks and
 * watercolor pigment settles in its valleys. The paper itself stays clean white; the
 * structure only shows in the paint.
 */
enum class PaperType(
    @StringRes val label: Int,
    /** Texture id of the height map (1 = peak). */
    val texture: String,
    /** Document px per texel. */
    val scale: Float,
    /** How strongly dry media react to the tooth (0..1). */
    val tooth: Float,
) {
    SMOOTH(R.string.paper_smooth, "paper:smooth", 1.5f, 0.35f),
    DRAWING(R.string.paper_drawing, "paper:drawing", 1.25f, 1f),
    WATERCOLOR(R.string.paper_watercolor, "paper:watercolor", 1.5f, 1f),
    CANVAS(R.string.paper_canvas, "paper:canvas", 1.4f, 0.9f),
    ;

    companion object {
        /** Low-frequency pigment variation (watercolor blooms, ragged edges). */
        const val CLOUDS = "paper:clouds"
        const val CLOUDS_SCALE = 3f
        /** Pixel-scale pigment grain (graphite, charcoal dust); 1 document px per texel. */
        const val FINE = "paper:fine"
        const val FINE_SIZE = 256
        val DEFAULT = DRAWING
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
