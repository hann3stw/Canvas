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

    /** The default preview path: an S-curve with a pressure swell. */
    fun sCurve(width: Int, height: Int, sizePx: Float): List<InputPoint> {
        val margin = sizePx * 0.6f + 6f
        val n = 90
        return (0..n).map { i ->
            val t = i / n.toFloat()
            val x = margin + (width - 2 * margin) * t
            val y = height / 2f + sin(t * 2f * PI.toFloat()) * (height / 2f - margin) * 0.55f
            val pressure = (sin(t * PI.toFloat()) * 1.05f).coerceIn(0.05f, 1f)
            InputPoint(x, y, pressure, 0.35f, (t * 1.2f), i * 6.0)
        }
    }

    /** Stroke alpha 0..1 per pixel including the material effects (pure, testable). */
    fun coverage(
        brush: Brush, width: Int, height: Int, sizePx: Float,
        paper: PaperType = PaperType.DRAWING,
        path: List<InputPoint> = sCurve(width, height, sizePx),
        seed: Int = 1234567,
    ): FloatArray {
        val cov = FloatArray(width * height)
        val builder = StrokeBuilder()
        val dabs = DabBuffer(512)
        builder.begin(brush, sizePx, 0f, seed = seed)
        for (p in path) builder.add(p, dabs)
        builder.end(path.lastOrNull(), dabs)
        val final = if (builder.needsEndTaper) builder.finishedStroke() else dabs

        val shape = BrushTextures.get(brush.shape)
        val grain = if (brush.grainDepth > 0f) BrushTextures.get(brush.grain) else null
        for (i in 0 until final.count) {
            val o = i * DabBuffer.STRIDE
            val d = final.data
            stamp(
                cov, width, height, brush, shape, grain,
                d[o], d[o + 1], d[o + 2], d[o + 3], d[o + 4], d[o + 9],
            )
        }
        return applyMedium(cov, width, height, brush, sizePx, paper, (seed and 0xFFF).toFloat())
    }

    /** CPU version of strokeAlpha() in Shaders.STROKE_LIB. */
    private fun applyMedium(
        cov: FloatArray, w: Int, h: Int, b: Brush, sizePx: Float, paper: PaperType, noiseOff: Float,
    ): FloatArray {
        val wet = b.wetEdges.coerceIn(0f, 1f)
        val gran = b.granulation.coerceIn(0f, 1f) * paper.tooth
        val pv = b.pigmentVariation.coerceIn(0f, 1f)
        val tooth = (b.paperTooth * paper.tooth).coerceIn(0f, 1f)
        if (wet <= 0f && gran <= 0f && pv <= 0f && tooth <= 0f) return cov
        val clouds = BrushTextures.get(PaperType.CLOUDS)
        val paperTex = BrushTextures.get(paper.texture)
        val cloudScale = PaperType.CLOUDS_SCALE * 256f
        val paperScale = paper.scale * BrushTextures.PAPER_SIZE
        val radius = (sizePx * 0.16f).coerceIn(2f, 36f)
        val fineW = b.toothFineness.coerceIn(0f, 1f)
        val fine = if (fineW > 0f) BrushTextures.get(PaperType.FINE) else null
        val fineScale = PaperType.FINE_SIZE.toFloat()
        fun at(x: Float, y: Float): Float {
            val xi = (x).toInt(); val yi = (y).toInt()
            if (xi < 0 || yi < 0 || xi >= w || yi >= h) return 0f
            return cov[yi * w + xi]
        }
        val dirs = Array(8) { i ->
            val a = i * 0.7853982f + 0.3926991f
            floatArrayOf(cos(a), sin(a))
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val px = x + 0.5f; val py = y + 0.5f
            val c = cov[y * w + x]
            var a = c
            if (wet > 0f) {
                var sum = 0f
                var mx = c
                for (d in dirs) {
                    val c1 = at(px + d[0] * radius, py + d[1] * radius)
                    val c2 = at(px + d[0] * radius * 0.45f, py + d[1] * radius * 0.45f)
                    sum += c1 + c2
                    mx = max(mx, max(c1, c2))
                }
                if (mx <= 0.001f) continue
                val mean = sum / 16f
                val rel = c / mx
                val n = clouds?.sample((px + noiseOff) / cloudScale, (py + noiseOff) / cloudScale, wrap = true) ?: 0.5f
                val hp = paperTex?.sample(px / paperScale, py / paperScale, wrap = true) ?: 0.5f
                val t = 0.42f + wet * (0.3f * (n - 0.5f) + 0.22f * (hp - 0.5f))
                val mask = smoothstep(t - 0.07f, t + 0.07f, rel)
                val rim = smoothstep(0.08f, 0.5f, 1f - mean / mx)
                a = mx * mask * (1f - 0.35f * wet + 0.95f * wet * rim)
            }
            if (a <= 0f) continue
            if (tooth > 0f && paperTex != null) {
                var hp = paperTex.sample(px / paperScale, py / paperScale, wrap = true)
                if (fineW > 0f && fine != null) {
                    hp += (fine.sample(px / fineScale, py / fineScale, wrap = true) - hp) * fineW
                }
                val depth = a * (2.6f - 1.4f * tooth)
                val soft = 0.12f - 0.06f * fineW
                val m = smoothstep(1f - depth - soft, 1f - depth + soft, hp)
                var dry = m * (0.6f + 0.5f * hp)
                if (b.pigmentLayering) dry += (1f - dry) * 0.85f * smoothstep(0.55f, 0.95f, a)
                if (b.colorPickup > 0f) dry = m * min(1f, a * 3f) / max(a, 0.001f)
                a *= 1f + (dry - 1f) * tooth
            }
            if (pv > 0f) {
                val n2 = clouds?.sample((px * 0.7f + noiseOff) / cloudScale, (py * 0.7f + noiseOff) / cloudScale, wrap = true) ?: 0.5f
                a *= 1f + (0.45f + 1.1f * n2 - 1f) * pv
            }
            if (gran > 0f && paperTex != null) {
                val hh = paperTex.sample(px / paperScale, py / paperScale, wrap = true)
                a *= 1f + (0.55f + 0.9f * (1f - hh) - 1f) * gran
            }
            out[y * w + x] = a.coerceIn(0f, 1f)
        }
        return out
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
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
        cx: Float, cy: Float, r: Float, alpha: Float, angle: Float, round: Float,
    ) {
        val rx = r
        val ry = max(r * b.roundness.coerceIn(0.05f, 1f) * round, 0.5f)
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
