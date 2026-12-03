package com.hannes.canvas.engine

import androidx.annotation.StringRes
import com.hannes.canvas.R

enum class BlendMode(val glId: Int, @StringRes val label: Int) {
    NORMAL(0, R.string.blend_normal),
    MULTIPLY(1, R.string.blend_multiply),
    SCREEN(2, R.string.blend_screen),
    OVERLAY(3, R.string.blend_overlay),
    ADD(4, R.string.blend_add),
}

class Layer(
    val id: Long,
    var name: String,
    var target: RenderTarget,
) {
    var opacity = 1f
    var visible = true
    var blendMode = BlendMode.NORMAL
    var alphaLock = false
    var clipping = false
}

/** Document state. Owned by the GL thread. */
class Document(val width: Int, val height: Int) {
    val layers = ArrayList<Layer>() // bottom -> top
    var currentIndex = 0
    var backgroundColor: Int = 0xFFFFFFFF.toInt()
    var backgroundVisible = true
    private var nextId = 1L

    fun newLayerId() = nextId++

    val current: Layer? get() = layers.getOrNull(currentIndex)

    fun layerById(id: Long) = layers.firstOrNull { it.id == id }
}
