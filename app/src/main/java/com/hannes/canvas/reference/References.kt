package com.hannes.canvas.reference

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** One reference: an imported picture, or a live view of the drawing itself. */
@Serializable
data class RefItem(val id: String, val canvas: Boolean = false)

/** Floating window geometry in screen px (x, y = top left). */
@Serializable
data class RefWindow(val x: Float, val y: Float, val w: Float, val h: Float)

/**
 * A reference image placed on the canvas as a template: drawn over the picture but never
 * painted into it. [m] maps image px to document px (a b c / d e f).
 */
@Serializable
data class RefOverlay(
    val id: String,
    val m: List<Float>,
    val opacity: Float = 0.5f,
    val visible: Boolean = true,
    val gray: Boolean = false,
)

@Serializable
data class RefState(
    val items: List<RefItem> = emptyList(),
    val active: String? = null,
    val open: Boolean = false,
    val window: RefWindow? = null,
    val gray: Boolean = false,
    val flip: Boolean = false,
    val overlay: RefOverlay? = null,
) {
    val activeItem: RefItem? get() = items.firstOrNull { it.id == active } ?: items.firstOrNull()
}

/** Geometry helpers (pure, unit tested). */
object RefGeometry {
    /** Image px -> document: centered, at most [fill] of the canvas, never enlarged. */
    fun fitOnCanvas(imgW: Int, imgH: Int, docW: Int, docH: Int, fill: Float = 0.8f): FloatArray {
        val s = min(1f, min(docW * fill / imgW, docH * fill / imgH))
        return floatArrayOf(s, 0f, (docW - imgW * s) / 2f, 0f, s, (docH - imgH * s) / 2f)
    }

    /** m' = A * m for an affine map A (a b c d e f) applied after m. */
    fun then(m: FloatArray, a: FloatArray): FloatArray = floatArrayOf(
        a[0] * m[0] + a[1] * m[3], a[0] * m[1] + a[1] * m[4], a[0] * m[2] + a[1] * m[5] + a[2],
        a[3] * m[0] + a[4] * m[3], a[3] * m[1] + a[4] * m[4], a[3] * m[2] + a[4] * m[5] + a[5],
    )

    /** Scale that fits an image into a box (whole image visible). */
    fun fitScale(imgW: Int, imgH: Int, boxW: Float, boxH: Float): Float =
        min(boxW / imgW, boxH / imgH)

    /**
     * Image pixel under a point of the window content: the image is drawn at [baseScale] * [zoom],
     * centered in the box and moved by ([panX], [panY]); [flip] mirrors it left-right.
     * Returns null outside the image.
     */
    fun imagePixel(
        x: Float, y: Float, boxW: Float, boxH: Float, imgW: Int, imgH: Int,
        zoom: Float, panX: Float, panY: Float, flip: Boolean,
    ): IntArray? {
        val s = fitScale(imgW, imgH, boxW, boxH) * zoom
        val left = (boxW - imgW * s) / 2f + panX
        val top = (boxH - imgH * s) / 2f + panY
        var ix = ((x - left) / s)
        val iy = ((y - top) / s)
        if (flip) ix = imgW - ix
        val px = ix.toInt()
        val py = iy.toInt()
        if (ix < 0f || iy < 0f || px >= imgW || py >= imgH) return null
        return intArrayOf(px, py)
    }

    /**
     * Zooms the window view by [factor] about ([cx], [cy]) and moves it by ([dx], [dy]); the image
     * point under the center stays under it. Returns (zoom, panX, panY).
     */
    fun zoomPan(
        boxW: Float, boxH: Float, imgW: Int, imgH: Int, zoom: Float, panX: Float, panY: Float,
        factor: Float, cx: Float, cy: Float, dx: Float, dy: Float,
        minZoom: Float = 0.5f, maxZoom: Float = 30f,
    ): FloatArray {
        val base = fitScale(imgW, imgH, boxW, boxH)
        val s = base * zoom
        val z = (zoom * factor).coerceIn(minZoom, maxZoom)
        val s2 = base * z
        val left = (boxW - imgW * s) / 2f + panX
        val top = (boxH - imgH * s) / 2f + panY
        val left2 = cx - (cx - left) / s * s2
        val top2 = cy - (cy - top) / s * s2
        return floatArrayOf(z, left2 - (boxW - imgW * s2) / 2f + dx, top2 - (boxH - imgH * s2) / 2f + dy)
    }

    /** Document point -> image px through the inverse of [m]; null if [m] is degenerate. */
    fun invertPoint(m: FloatArray, x: Float, y: Float): FloatArray? {
        val det = m[0] * m[4] - m[1] * m[3]
        if (kotlin.math.abs(det) < 1e-9f) return null
        val dx = x - m[2]
        val dy = y - m[5]
        return floatArrayOf((m[4] * dx - m[1] * dy) / det, (-m[3] * dx + m[0] * dy) / det)
    }

    /** Keeps the window on the screen and at a usable size. */
    fun clampWindow(w: RefWindow, screenW: Float, screenH: Float, minW: Float, minH: Float): RefWindow {
        val ww = w.w.coerceIn(minW, max(minW, screenW))
        val hh = w.h.coerceIn(minH, max(minH, screenH))
        return RefWindow(w.x.coerceIn(0f, max(0f, screenW - ww)), w.y.coerceIn(0f, max(0f, screenH - hh)), ww, hh)
    }
}

/**
 * Reference pictures on disk (app storage) plus the reference state (refs.json).
 * Pictures are kept as imported; decoded ones are cached (downscaled for display).
 */
class ReferenceStore(context: Context) {
    private val dir = File(context.filesDir, "references").apply { mkdirs() }
    private val stateFile = File(dir, "refs.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    /** The last few decoded pictures (they are large). */
    private val cache = object : LinkedHashMap<String, Bitmap>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 3
    }

    fun load(): RefState = try {
        if (stateFile.exists()) {
            val s = json.decodeFromString<RefState>(stateFile.readText())
            // drop entries whose picture is gone
            val items = s.items.filter { it.canvas || file(it.id).exists() }
            s.copy(items = items, overlay = s.overlay?.takeIf { o -> items.any { it.id == o.id && !it.canvas } })
        } else RefState()
    } catch (e: Exception) {
        Log.w(TAG, "reference state unreadable", e)
        RefState()
    }

    fun save(state: RefState) {
        try {
            val tmp = File(dir, "refs.json.tmp")
            tmp.writeText(json.encodeToString(state))
            tmp.renameTo(stateFile)
        } catch (e: Exception) {
            Log.w(TAG, "saving reference state failed", e)
        }
    }

    private fun file(id: String) = File(dir, "$id.img")

    /** Copies a picture into the app; returns its id, or null when it can't be read as an image. */
    fun import(context: Context, uri: Uri): String? {
        val id = UUID.randomUUID().toString()
        val f = file(id)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                ?: return null
            if (bitmap(id) == null) {
                f.delete()
                null
            } else id
        } catch (e: Exception) {
            Log.w(TAG, "import failed", e)
            f.delete()
            null
        }
    }

    @Synchronized
    fun delete(id: String) {
        cache.remove(id)
        file(id).delete()
    }

    /** The picture for display, at most [DISPLAY_MAX] px per side (cached). */
    @Synchronized
    fun bitmap(id: String): Bitmap? {
        cache[id]?.let { return it }
        val b = decode(id, DISPLAY_MAX) ?: return null
        cache[id] = b
        return b
    }

    /** The picture at up to [maxSide] px per side (not cached), e.g. to import it as a layer. */
    fun decode(id: String, maxSide: Int): Bitmap? {
        val f = file(id)
        if (!f.exists()) return null
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val s = min(1f, maxSide.toFloat() / max(w, h))
                if (s < 1f) decoder.setTargetSize(max(1, (w * s).toInt()), max(1, (h * s).toInt()))
            }.let { if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, false) else it }
        } catch (e: Exception) {
            Log.w(TAG, "decode failed", e)
            null
        }
    }

    companion object {
        private const val TAG = "References"
        const val DISPLAY_MAX = 2560
    }
}
