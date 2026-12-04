package com.hannes.canvas.brush

import android.graphics.Bitmap
import android.util.LruCache
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renders brush strokes on the CPU with the same dab math as the GPU shader.
 * Used for library thumbnails and the live preview in the brush editor.
 */
object BrushPreview {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Stroke thumbnail (white paint on transparent). Call off the main thread. */
    fun thumbnail(brush: Brush, width: Int, height: Int): Bitmap {
        val key = "${brush.hashCode()}:${width}x$height"
        cache.get(key)?.let { return it }
        val size = brush.defaultSize.coerceIn(height * 0.14f, height * 0.42f)
        val bmp = render(brush, width, height, size, brush.defaultOpacity.coerceAtLeast(0.6f))
        cache.put(key, bmp)
        return bmp
    }

    /** An S-shaped stroke with a pressure swell, the way Procreate previews brushes. */
    fun render(brush: Brush, width: Int, height: Int, sizePx: Float, opacity: Float): Bitmap {
        val cov = coverage(brush, width, height, sizePx)
        val px = IntArray(width * height)
        for (i in px.indices) {
            val a = (cov[i] * opacity).coerceIn(0f, 1f)
            val ai = (a * 255f + 0.5f).toInt()
            px[i] = (ai shl 24) or 0xFFFFFF
        }
        return Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888)
    }

    /** Stroke coverage 0..1 per pixel (pure, testable). */
    fun coverage(brush: Brush, width: Int, height: Int, sizePx: Float): FloatArray {
        val cov = FloatArray(width * height)
        val builder = StrokeBuilder()
        val dabs = DabBuffer(512)
        builder.begin(brush, sizePx, 0f)
        val margin = sizePx * 0.6f + 6f
        val n = 90
        var last: InputPoint? = null
        for (i in 0..n) {
            val t = i / n.toFloat()
            val x = margin + (width - 2 * margin) * t
            val y = height / 2f + sin(t * 2f * PI.toFloat()) * (height / 2f - margin) * 0.55f
            val pressure = (sin(t * PI.toFloat()) * 1.05f).coerceIn(0.05f, 1f)
            val p = InputPoint(x, y, pressure, 0.35f, (t * 1.2f), i * 6.0)
            builder.add(p, dabs)
            last = p
        }
        builder.end(last, dabs)

        val shape = BrushTextures.get(brush.shape)
        val grain = if (brush.grainDepth > 0f) BrushTextures.get(brush.grain) else null
        for (i in 0 until dabs.count) {
            val o = i * DabBuffer.STRIDE
            stamp(
                cov, width, height, brush, shape, grain,
                dabs.data[o], dabs.data[o + 1], dabs.data[o + 2], dabs.data[o + 3], dabs.data[o + 4],
            )
        }
        return cov
    }

    /** Bitmap of a shape or grain texture for the pickers (white = paint). */
    fun texture(id: String, size: Int): Bitmap? {
        val key = "tex:$id:$size"
        cache.get(key)?.let { return it }
        val px = IntArray(size * size)
        if (id == Brush.SHAPE_ROUND) {
            for (y in 0 until size) for (x in 0 until size) {
                val dx = (x + 0.5f) / size * 2f - 1f
                val dy = (y + 0.5f) / size * 2f - 1f
                val f = ((1f - sqrt(dx * dx + dy * dy)) / 0.06f).coerceIn(0f, 1f)
                px[y * size + x] = ((f * 255).toInt() shl 24) or 0xFFFFFF
            }
        } else {
            val t = BrushTextures.get(id) ?: return null
            for (y in 0 until size) for (x in 0 until size) {
                val v = t.sample((x + 0.5f) / size, (y + 0.5f) / size, wrap = true)
                val g = (v * 255).toInt().coerceIn(0, 255)
                px[y * size + x] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            }
        }
        val bmp = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        cache.put(key, bmp)
        return bmp
    }

    private fun stamp(
        cov: FloatArray, w: Int, h: Int, b: Brush, shape: GrayTexture?, grain: GrayTexture?,
        cx: Float, cy: Float, r: Float, alpha: Float, angle: Float,
    ) {
        val rx = r
        val ry = max(r * b.roundness.coerceIn(0.05f, 1f), 0.5f)
        val ext = max(rx, ry) + 1f
        val x0 = max(0, floor(cx - ext).toInt())
        val x1 = min(w - 1, (cx + ext).toInt() + 1)
        val y0 = max(0, floor(cy - ext).toInt())
        val y1 = min(h - 1, (cy + ext).toInt() + 1)
        if (x0 > x1 || y0 > y1) return
        val ca = cos(angle)
        val sa = sin(angle)
        val hardness = b.hardness
        val minR = min(rx, ry)
        val aa = min(1f, 1.2f / minR)
        val soft = max(1f - hardness, aa)
        var grainScale = BrushTextures.GRAIN_SIZE * b.grainScale.coerceAtLeast(0.05f)
        if (b.grainFollowSize) grainScale *= minR / 50f
        grainScale = max(grainScale, 1f)
        val depth = b.grainDepth.coerceIn(0f, 1f)
        val gr = Math.toRadians(b.grainRotation.toDouble())
        val gc = cos(gr).toFloat()
        val gs = sin(gr).toFloat()
        val boost = b.densityBoost.coerceIn(1f, 64f)
        for (y in y0..y1) {
            val py = y + 0.5f
            for (x in x0..x1) {
                val px = x + 0.5f
                val dx = px - cx
                val dy = py - cy
                // inverse rotation into the dab's local frame
                val lx = (dx * ca + dy * sa) / rx
                val ly = (-dx * sa + dy * ca) / ry
                var f: Float
                if (shape == null) {
                    val d = sqrt(lx * lx + ly * ly)
                    if (d >= 1f) continue
                    f = ((1f - d) / soft).coerceIn(0f, 1f)
                    f = f * f * (3f - 2f * f)
                } else {
                    if (lx <= -1f || lx >= 1f || ly <= -1f || ly >= 1f) continue
                    f = shape.sample(lx * 0.5f + 0.5f, ly * 0.5f + 0.5f, wrap = false)
                }
                if (grain != null) {
                    val gx0 = if (b.grainMoving) dx else px
                    val gy0 = if (b.grainMoving) dy else py
                    val gx = gx0 * gc + gy0 * gs
                    val gy = -gx0 * gs + gy0 * gc
                    val g = grain.sample(gx / grainScale, gy / grainScale, wrap = true)
                    f *= 1f + (g - 1f) * depth
                }
                if (boost > 1.001f) f = 1f - Math.pow((1f - f).coerceAtLeast(0f).toDouble(), boost.toDouble()).toFloat()
                val c = f * alpha
                if (c <= 0f) continue
                val i = y * w + x
                cov[i] = if (b.buildUp) c + cov[i] * (1f - c) else max(cov[i], c)
            }
        }
    }
}
