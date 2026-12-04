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
        else -> null
    }

    val pencil = Brush(
        id = "pencil", builtinKey = "pencil",
        minSize = 1f, maxSize = 40f, defaultSize = 6f, defaultOpacity = 1f,
        spacing = 0.1f, smoothing = 0.12f,
        shape = "tex:pencil", rotationMode = RotationMode.PEN, rotationJitter = 180f,
        grain = "grain:paper", grainScale = 0.55f, grainDepth = 0.8f,
        pressureSize = 0.35f, pressureOpacity = 0.9f, tiltSize = 1.4f, tiltOpacity = 0.45f,
    )
    val fineliner = Brush(
        id = "fineliner", builtinKey = "fineliner",
        minSize = 1f, maxSize = 30f, defaultSize = 4f,
        spacing = 0.05f, smoothing = 0.3f, hardness = 0.95f, pressureSize = 0.15f,
    )
    val ink = Brush(
        id = "ink", builtinKey = "ink",
        minSize = 1f, maxSize = 120f, defaultSize = 12f,
        spacing = 0.04f, smoothing = 0.35f, hardness = 0.97f, pressureSize = 1f,
    )
    val marker = Brush(
        id = "marker", builtinKey = "marker",
        minSize = 4f, maxSize = 160f, defaultSize = 34f, defaultOpacity = 0.6f,
        spacing = 0.04f, smoothing = 0.2f,
        shape = "tex:marker", roundness = 0.6f, angle = 35f,
        pressureSize = 0.2f,
    )
    val airbrush = Brush(
        id = "airbrush", builtinKey = "airbrush",
        minSize = 4f, maxSize = 700f, defaultSize = 180f,
        spacing = 0.05f, smoothing = 0.15f, hardness = 0f, flow = 0.06f, buildUp = true,
        pressureSize = 0.2f, pressureOpacity = 1f,
    )
    val watercolor = Brush(
        id = "watercolor", builtinKey = "watercolor",
        minSize = 4f, maxSize = 450f, defaultSize = 110f, defaultOpacity = 0.85f,
        spacing = 0.09f, scatter = 0.04f, smoothing = 0.2f, flow = 0.2f, buildUp = true,
        shape = "tex:watercolor", rotationJitter = 180f,
        grain = "grain:watercolor", grainScale = 1.6f, grainDepth = 0.55f,
        pressureSize = 0.45f, pressureOpacity = 0.9f, sizeJitter = 0.1f,
    )
    val chalk = Brush(
        id = "chalk", builtinKey = "chalk",
        minSize = 2f, maxSize = 160f, defaultSize = 34f,
        spacing = 0.14f, smoothing = 0.12f,
        shape = "tex:chalk", rotationJitter = 180f,
        grain = "grain:rough", grainScale = 0.6f, grainDepth = 0.85f,
        pressureSize = 0.3f, pressureOpacity = 0.6f, tiltSize = 0.8f, sizeJitter = 0.1f,
    )
    val charcoal = Brush(
        id = "charcoal", builtinKey = "charcoal",
        minSize = 2f, maxSize = 220f, defaultSize = 44f,
        spacing = 0.1f, smoothing = 0.12f, flow = 0.4f, buildUp = true,
        shape = "tex:charcoal", roundness = 0.65f, rotationMode = RotationMode.DIRECTION, rotationJitter = 12f,
        grain = "grain:paper", grainScale = 1f, grainDepth = 0.9f,
        pressureSize = 0.35f, pressureOpacity = 0.9f, sizeJitter = 0.15f, opacityJitter = 0.15f,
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

    val all = listOf(pencil, fineliner, ink, marker, airbrush, watercolor, chalk, charcoal, softEraser, hardEraser)
    val defaultFavorites = listOf("pencil", "ink", "marker", "watercolor")
    const val DEFAULT_BRUSH = "ink"
    const val DEFAULT_ERASER = "eraser_hard"
}
