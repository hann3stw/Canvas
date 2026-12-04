package com.hannes.canvas.storage

import kotlinx.serialization.Serializable

/** One layer in meta.json; its pixels are in "L<id>.bin" (missing file = empty layer). */
@Serializable
data class LayerMeta(
    val id: Long,
    val name: String,
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val blend: String = "NORMAL",
    val alphaLock: Boolean = false,
    val clipping: Boolean = false,
    val locked: Boolean = false,
)

/** A drawing on disk (drawings/<id>/meta.json). Layers bottom -> top. */
@Serializable
data class DrawingMeta(
    val version: Int = 1,
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val created: Long,
    val modified: Long,
    val folder: String? = null,
    val backgroundColor: Int = -1,
    val backgroundVisible: Boolean = true,
    val paper: String? = null,
    val currentIndex: Int = 0,
    val layers: List<LayerMeta> = emptyList(),
    /** Record a timelapse while painting. */
    val timelapse: Boolean = true,
)

@Serializable
data class GalleryFolder(val id: String, val name: String, val created: Long = 0L)

enum class GallerySort { DATE, NAME }

@Serializable
data class GalleryIndex(
    val folders: List<GalleryFolder> = emptyList(),
    val sort: GallerySort = GallerySort.DATE,
)

/** Limits for new canvases (texture size and memory). */
object CanvasLimits {
    const val MAX_SIDE = 8192
    const val MAX_PIXELS = 40_000_000L
    const val MIN_SIDE = 64

    fun valid(w: Int, h: Int) = w in MIN_SIDE..MAX_SIDE && h in MIN_SIDE..MAX_SIDE && w.toLong() * h <= MAX_PIXELS

    /** Same rule as the engine: about 1 GB of layer memory, 4..50 layers. */
    fun maxLayers(w: Int, h: Int): Int = (1_000_000_000L / (w.toLong() * h * 4)).toInt().coerceIn(4, 50)
}
