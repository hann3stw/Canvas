package com.hannes.canvas.brush

import com.hannes.canvas.R

/** The brushes that ship with Canvas. */
object BuiltinBrushes {
    fun nameRes(key: String?): Int? = when (key) {
        "pencil" -> R.string.brush_pencil
        "fineliner" -> R.string.brush_fineliner
        "ink" -> R.string.brush_ink
        "marker" -> R.string.brush_marker
        "airbrush" -> R.string.brush_airbrush
        "watercolor" -> R.string.brush_watercolor
        "chalk" -> R.string.brush_chalk
        "charcoal" -> R.string.brush_charcoal
        "eraser_soft" -> R.string.brush_soft_eraser
        "eraser_hard" -> R.string.brush_hard_eraser
        "blender" -> R.string.brush_blender
        else -> null
    }

    /** HB graphite: catches on the paper tooth, shades with the side when tilted. */
    val pencil = Brush(
        id = "pencil", builtinKey = "pencil",
        minSize = 1f, maxSize = 30f, defaultSize = 5f, defaultOpacity = 0.9f,
        spacing = 0.08f, smoothing = 0.1f, hardness = 0.7f,
        rotationMode = RotationMode.PEN,
        grain = "grain:paper", grainScale = 0.25f, grainDepth = 0.2f,
        pressureSize = 0.3f, pressureOpacity = 0.85f,
        tiltSize = 2.5f, tiltOpacity = 0.45f, tiltRoundness = 0.75f,
        taperStart = 0.02f, taperEnd = 0.03f, taperSize = 0.5f, taperOpacity = 0.3f,
        paperTooth = 0.85f,
    )
    /** Technical pen: even line, ink sits slightly ragged on the paper fibres. */
    val fineliner = Brush(
        id = "fineliner", builtinKey = "fineliner",
        minSize = 1f, maxSize = 30f, defaultSize = 4f,
        spacing = 0.05f, smoothing = 0.3f, hardness = 0.92f, pressureSize = 0.08f,
        taperStart = 0.01f, taperEnd = 0.01f, taperSize = 0.3f,
        paperTooth = 0.12f,
    )
    /** Brush pen: strong pressure swell, thin quick strokes, pointed ends, dry-brush at light pressure. */
    val ink = Brush(
        id = "ink", builtinKey = "ink",
        minSize = 1f, maxSize = 120f, defaultSize = 12f,
        spacing = 0.04f, smoothing = 0.35f, hardness = 0.96f, pressureSize = 1f,
        speedSize = 0.25f,
        taperStart = 0.06f, taperEnd = 0.1f, taperSize = 0.85f,
        paperTooth = 0.15f,
    )
    /** Alcohol marker: chisel tip, transparent ink that darkens where strokes overlap, slightly darker edges. */
    val marker = Brush(
        id = "marker", builtinKey = "marker",
        minSize = 4f, maxSize = 160f, defaultSize = 34f, defaultOpacity = 0.7f,
        spacing = 0.03f, smoothing = 0.2f,
        shape = "tex:marker", roundness = 0.5f, angle = 35f,
        pressureSize = 0.15f,
        wetEdges = 0.3f, pigmentVariation = 0.12f, transparentPigment = true,
    )
    val airbrush = Brush(
        id = "airbrush", builtinKey = "airbrush",
        minSize = 4f, maxSize = 700f, defaultSize = 180f,
        spacing = 0.04f, smoothing = 0.15f, hardness = 0f, flow = 0.05f, buildUp = true,
        pressureSize = 0.2f, pressureOpacity = 1f,
    )
    /** Watercolor: even wash with dark drying edges, pigment clouds, granulation and glazing. */
    val watercolor = Brush(
        id = "watercolor", builtinKey = "watercolor",
        minSize = 4f, maxSize = 450f, defaultSize = 90f, defaultOpacity = 0.6f,
        spacing = 0.05f, smoothing = 0.2f, hardness = 0.75f,
        pressureSize = 0.45f, pressureOpacity = 0.6f,
        taperEnd = 0.04f, taperSize = 0.3f,
        wetEdges = 0.75f, granulation = 0.35f, pigmentVariation = 0.6f, transparentPigment = true,
    )
    /** Soft pastel: dusty, follows the paper tooth, fills up with pressure and repeated strokes. */
    val chalk = Brush(
        id = "chalk", builtinKey = "chalk",
        minSize = 2f, maxSize = 160f, defaultSize = 30f,
        spacing = 0.06f, scatter = 0.03f, smoothing = 0.12f, flow = 0.16f, buildUp = true,
        hardness = 0.55f, roundness = 0.8f, rotationMode = RotationMode.PEN,
        grain = "grain:rough", grainScale = 0.3f, grainDepth = 0.35f,
        pressureSize = 0.25f, pressureOpacity = 0.8f,
        tiltSize = 1.6f, tiltOpacity = 0.3f, tiltRoundness = 0.6f,
        paperTooth = 1f,
    )
    /** Vine charcoal: soft, smoky edges, strong paper texture, deep blacks with pressure. */
    val charcoal = Brush(
        id = "charcoal", builtinKey = "charcoal",
        minSize = 2f, maxSize = 220f, defaultSize = 36f,
        spacing = 0.05f, smoothing = 0.12f, flow = 0.18f, buildUp = true,
        hardness = 0.4f, roundness = 0.7f, rotationMode = RotationMode.PEN,
        grain = "grain:paper", grainScale = 0.5f, grainDepth = 0.25f,
        pressureSize = 0.3f, pressureOpacity = 0.9f, sizeJitter = 0.06f, opacityJitter = 0.15f,
        tiltSize = 1.8f, tiltOpacity = 0.35f, tiltRoundness = 0.6f,
        paperTooth = 0.95f,
    )
    val softEraser = Brush(
        id = "eraser_soft", builtinKey = "eraser_soft",
        minSize = 4f, maxSize = 600f, defaultSize = 120f,
        spacing = 0.06f, smoothing = 0.15f, hardness = 0.05f, pressureSize = 0.2f, pressureOpacity = 0.8f,
    )
    val hardEraser = Brush(
        id = "eraser_hard", builtinKey = "eraser_hard",
        minSize = 1f, maxSize = 400f, defaultSize = 40f,
        spacing = 0.05f, smoothing = 0.15f, hardness = 0.95f, pressureSize = 0.3f,
    )

    /** Soft blending stump, the default smudge brush. */
    val blender = Brush(
        id = "blender", builtinKey = "blender",
        minSize = 4f, maxSize = 400f, defaultSize = 70f, defaultOpacity = 0.8f,
        spacing = 0.05f, smoothing = 0.15f, hardness = 0.35f,
        pressureSize = 0.25f, pressureOpacity = 0.9f,
    )

    val all = listOf(pencil, fineliner, ink, marker, airbrush, watercolor, chalk, charcoal, blender, softEraser, hardEraser)
    val defaultFavorites = listOf("pencil", "ink", "marker", "watercolor")
    const val DEFAULT_BRUSH = "ink"
    const val DEFAULT_ERASER = "eraser_hard"
    const val DEFAULT_SMUDGE = "blender"
}
