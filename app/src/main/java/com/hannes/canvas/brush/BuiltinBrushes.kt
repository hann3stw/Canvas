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
        "colored_pencil" -> R.string.brush_colored_pencil
        "gouache" -> R.string.brush_gouache
        "oil" -> R.string.brush_oil
        else -> null
    }

    /**
     * HB graphite: fine pixel-sized graphite grain. Light pressure leaves a sparse gray
     * stipple, more pressure fills it in; tilting shades with the side of the lead.
     */
    val pencil = Brush(
        id = "pencil", builtinKey = "pencil",
        minSize = 1f, maxSize = 30f, defaultSize = 6f, defaultOpacity = 0.9f,
        // Graphite builds up: going over the same spot again (hatching) darkens it,
        // the paper tooth keeps it from ever going fully solid.
        spacing = 0.06f, smoothing = 0.1f, hardness = 0.5f, flow = 0.11f, buildUp = true,
        rotationMode = RotationMode.PEN,
        pressureSize = 0.4f, pressureOpacity = 0.9f,
        pressureOpacityCurve = listOf(0f, 0f, 0.25f, 0.144f, 0.5f, 0.379f, 0.75f, 0.668f, 1f, 1f),
        tiltSize = 5f, tiltOpacity = 0.5f, tiltRoundness = 0.5f,
        taperStart = 0.02f, taperEnd = 0.03f, taperSize = 0.5f, taperOpacity = 0.3f,
        paperTooth = 0.85f, toothFineness = 0.9f,
    )
    /** Wax colored pencil: saturated, grainy on the paper, layers build up color. */
    val coloredPencil = Brush(
        id = "colored_pencil", builtinKey = "colored_pencil",
        minSize = 1f, maxSize = 40f, defaultSize = 8f,
        // Pigment builds up: going over the same spot again (hatching, scribbling) darkens it,
        // and heavy pressure presses the wax into the paper tooth until it covers.
        spacing = 0.06f, smoothing = 0.1f, hardness = 0.55f, flow = 0.22f, buildUp = true,
        rotationMode = RotationMode.PEN,
        pressureSize = 0.3f, pressureOpacity = 1f,
        pressureOpacityCurve = listOf(0f, 0f, 0.25f, 0.144f, 0.5f, 0.379f, 0.75f, 0.668f, 1f, 1f),
        tiltSize = 4f, tiltOpacity = 0.3f, tiltRoundness = 0.5f,
        taperStart = 0.02f, taperEnd = 0.03f, taperSize = 0.4f, taperOpacity = 0.3f,
        paperTooth = 0.85f, toothFineness = 0.6f,
        // Wax-based pigment: a second color glazes over the first and mixes (yellow over blue = green).
        pigmentLayering = true,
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
        spacing = 0.06f, scatter = 0.03f, smoothing = 0.12f, flow = 0.2f, buildUp = true,
        hardness = 0.45f, roundness = 0.8f, rotationMode = RotationMode.PEN,
        grain = "grain:rough", grainScale = 0.3f, grainDepth = 0.25f,
        pressureSize = 0.25f, pressureOpacity = 0.8f,
        tiltSize = 3.5f, tiltOpacity = 0.3f, tiltRoundness = 0.45f,
        paperTooth = 1f, toothFineness = 0.4f,
        // Pastel pigment sits on top of the color underneath and mixes with it.
        pigmentLayering = true,
    )
    /** Vine charcoal: dense dark core, dusty speckled edges, deep blacks with pressure. */
    val charcoal = Brush(
        id = "charcoal", builtinKey = "charcoal",
        minSize = 2f, maxSize = 220f, defaultSize = 30f,
        spacing = 0.05f, smoothing = 0.12f, flow = 0.28f, buildUp = true,
        hardness = 0.3f, roundness = 0.75f, rotationMode = RotationMode.PEN,
        grain = "grain:paper", grainScale = 0.5f, grainDepth = 0.15f,
        pressureSize = 0.35f, pressureOpacity = 0.9f, sizeJitter = 0.06f, opacityJitter = 0.1f,
        tiltSize = 3.5f, tiltOpacity = 0.35f, tiltRoundness = 0.45f,
        paperTooth = 1f, toothFineness = 0.6f,
    )
    /**
     * Gouache: opaque, matte paint with dry, fibrous edges; light pressure drags a dry-brush
     * stipple. The brush picks up the wet color underneath, drags it along and refills with
     * fresh paint, so repeated strokes cover more and more.
     */
    val gouache = Brush(
        id = "gouache", builtinKey = "gouache",
        minSize = 4f, maxSize = 300f, defaultSize = 40f,
        spacing = 0.06f, smoothing = 0.2f, hardness = 0.7f,
        pressureSize = 0.4f, pressureOpacity = 0.6f,
        taperStart = 0.02f, taperEnd = 0.04f, taperSize = 0.3f, taperOpacity = 0.6f,
        paperTooth = 0.9f, toothFineness = 0.75f,
        colorPickup = 0.2f, colorReload = 0.3f, colorStretch = 0.3f,
    )
    /** Thick oil paint: bristle marks, strong mixing with the paint underneath, which shows in the bristle grooves. */
    val oil = Brush(
        id = "oil", builtinKey = "oil",
        minSize = 6f, maxSize = 300f, defaultSize = 50f,
        spacing = 0.05f, smoothing = 0.2f,
        shape = "tex:bristle", rotationMode = RotationMode.DIRECTION, densityBoost = 2.2f,
        pressureSize = 0.4f, pressureOpacity = 0.5f,
        taperStart = 0.02f, taperEnd = 0.04f, taperSize = 0.2f, taperOpacity = 0.5f,
        paperTooth = 0.6f, toothFineness = 0.5f,
        colorPickup = 0.3f, colorReload = 0.15f, colorStretch = 0.5f,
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

    val all = listOf(
        pencil, coloredPencil, fineliner, ink, marker, airbrush, watercolor, gouache, oil, chalk, charcoal,
        blender, softEraser, hardEraser,
    )
    val defaultFavorites = listOf("pencil", "ink", "marker", "watercolor")
    const val DEFAULT_BRUSH = "ink"
    const val DEFAULT_ERASER = "eraser_hard"
    const val DEFAULT_SMUDGE = "blender"
}
