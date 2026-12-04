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
    /** Locked: nothing can paint, erase, fill or transform it (against accidental edits). */
    var locked = false
}

/** The user-editable properties of a layer (undo snapshots, UI state). */
data class LayerProps(
    val name: String,
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val blendMode: BlendMode = BlendMode.NORMAL,
    val alphaLock: Boolean = false,
    val clipping: Boolean = false,
    val locked: Boolean = false,
)

fun Layer.props() = LayerProps(name, opacity, visible, blendMode, alphaLock, clipping, locked)

fun Layer.setProps(p: LayerProps) {
    name = p.name; opacity = p.opacity; visible = p.visible
    blendMode = p.blendMode; alphaLock = p.alphaLock; clipping = p.clipping
    locked = p.locked
}

/** Layer list as the UI sees it. */
data class LayerInfo(val id: Long, val props: LayerProps)

data class LayersState(
    /** Bottom -> top. */
    val layers: List<LayerInfo>,
    val currentId: Long,
    val backgroundVisible: Boolean,
    val backgroundColor: Int,
    val maxLayers: Int,
)

/** Document state. Owned by the GL thread. */
class Document(val width: Int, val height: Int) {
    val layers = ArrayList<Layer>() // bottom -> top
    var currentIndex = 0
    var backgroundColor: Int = 0xFFFFFFFF.toInt()
    var backgroundVisible = true
    private var nextId = 1L

    fun newLayerId() = nextId++

    /** Ids loaded from a file are taken. */
    fun reserveIds(upTo: Long) { if (nextId <= upTo) nextId = upTo + 1 }

    val current: Layer? get() = layers.getOrNull(currentIndex)

    fun layerById(id: Long) = layers.firstOrNull { it.id == id }
}
