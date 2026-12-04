package com.hannes.canvas.brush

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Single-channel texture: 0 = no paint, 255 = full paint. */
class GrayTexture(val id: String, val size: Int, val data: ByteArray) {
    fun sample(u: Float, v: Float, wrap: Boolean): Float {
        var x = u * size - 0.5f
        var y = v * size - 0.5f
        if (!wrap && (u < 0f || v < 0f || u > 1f || v > 1f)) return 0f
        val x0f = floor(x)
        val y0f = floor(y)
        val fx = x - x0f
        val fy = y - y0f
        val x0 = x0f.toInt()
        val y0 = y0f.toInt()
        fun px(ix: Int, iy: Int): Float {
            val xx: Int
            val yy: Int
            if (wrap) {
                xx = Math.floorMod(ix, size); yy = Math.floorMod(iy, size)
            } else {
                if (ix < 0 || iy < 0 || ix >= size || iy >= size) return 0f
                xx = ix; yy = iy
            }
            return (data[yy * size + xx].toInt() and 0xFF) / 255f
        }
        val a = px(x0, y0) + (px(x0 + 1, y0) - px(x0, y0)) * fx
        val b = px(x0, y0 + 1) + (px(x0 + 1, y0 + 1) - px(x0, y0 + 1)) * fx
        return a + (b - a) * fy
    }
}

enum class TextureKind { SHAPE, GRAIN }

/** Decoded grayscale image: 0 = no paint, 255 = paint. */
class GrayImage(val width: Int, val height: Int, val data: ByteArray)

/**
 * Built-in shape / grain textures (generated procedurally, deterministic)
 * and user-imported images. Thread-safe.
 */
object BrushTextures {
    private var dir: File? = null
    private val cache = java.util.concurrent.ConcurrentHashMap<String, GrayTexture>()

    const val SHAPE_SIZE = 256
    const val GRAIN_SIZE = 512

    val builtinShapes = listOf(
        Brush.SHAPE_ROUND, "tex:soft", "tex:pencil", "tex:marker", "tex:chalk",
        "tex:charcoal", "tex:watercolor", "tex:splatter", "tex:bristle", "tex:flat",
    )
    val builtinGrains = listOf("grain:paper", "grain:rough", "grain:canvas", "grain:watercolor", "grain:noise")

    fun init(context: Context) {
        dir = File(context.filesDir, "brush_textures").apply { mkdirs() }
    }

    fun imported(kind: TextureKind): List<String> {
        val prefix = if (kind == TextureKind.SHAPE) "shape_" else "grain_"
        return dir?.listFiles()?.filter { it.name.startsWith(prefix) && it.name.endsWith(".png") }
            ?.sortedBy { it.lastModified() }
            ?.map { "img:" + it.name.removeSuffix(".png") } ?: emptyList()
    }

    @Synchronized
    fun get(id: String?): GrayTexture? {
        if (id == null || id == Brush.SHAPE_ROUND) return null
        cache[id]?.let { return it }
        val t = when {
            id.startsWith("tex:") -> generateShape(id)
            id.startsWith("grain:") -> generateGrain(id)
            id.startsWith("paper:") -> generatePaper(id)
            id.startsWith("img:") -> loadImported(id)
            else -> null
        } ?: return null
        cache[id] = t
        return t
    }

    // ------------------------------------------------------------ import

    /**
     * Converts a picked image into a brush texture and stores it. Shapes are white-on-black
     * (white = paint); images with a light background are inverted automatically.
     */
    fun import(bitmap: Bitmap, kind: TextureKind): String? {
        val d = dir ?: return null
        val size = if (kind == TextureKind.SHAPE) SHAPE_SIZE else GRAIN_SIZE
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val src: Rect
        val dst: Rect
        if (kind == TextureKind.SHAPE) {
            // fit inside, keep aspect, small margin
            val s = (size * 0.94f) / maxOf(bitmap.width, bitmap.height)
            val w = (bitmap.width * s).toInt()
            val h = (bitmap.height * s).toInt()
            src = Rect(0, 0, bitmap.width, bitmap.height)
            dst = Rect((size - w) / 2, (size - h) / 2, (size + w) / 2, (size + h) / 2)
        } else {
            // center crop
            val m = minOf(bitmap.width, bitmap.height)
            src = Rect((bitmap.width - m) / 2, (bitmap.height - m) / 2, (bitmap.width + m) / 2, (bitmap.height + m) / 2)
            dst = Rect(0, 0, size, size)
        }
        // Composite onto white first so transparent pixels count as background.
        val tmp = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(tmp).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
        val hasAlpha = bitmap.hasAlpha()
        c.drawBitmap(tmp, src, dst, paint)
        tmp.recycle()

        val px = IntArray(size * size)
        out.getPixels(px, 0, size, 0, 0, size, size)
        val gray = ByteArray(size * size)
        var sum = 0L
        for (i in px.indices) {
            val p = px[i]
            val l = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
            gray[i] = l.toByte()
            sum += l
        }
        val mean = sum / px.size
        // For shapes, the inside of a light image with dark marks is the paint.
        val invert = kind == TextureKind.SHAPE && (mean > 110 || hasAlpha)
        if (invert && kind == TextureKind.SHAPE) {
            // Area outside the fitted image was black padding; treat it as background too.
            for (y in 0 until size) for (x in 0 until size) {
                val i = y * size + x
                val inside = x >= dst.left && x < dst.right && y >= dst.top && y < dst.bottom
                val v = gray[i].toInt() and 0xFF
                gray[i] = (if (inside) 255 - v else 0).toByte()
            }
        }
        val name = (if (kind == TextureKind.SHAPE) "shape_" else "grain_") + UUID.randomUUID().toString().take(8)
        val save = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (i in gray.indices) {
            val v = gray[i].toInt() and 0xFF
            px[i] = Color.rgb(v, v, v)
        }
        save.setPixels(px, 0, size, 0, 0, size, size)
        File(d, "$name.png").outputStream().use { save.compress(Bitmap.CompressFormat.PNG, 100, it) }
        save.recycle(); out.recycle()
        val id = "img:$name"
        synchronized(this) { cache[id] = GrayTexture(id, size, gray) }
        return id
    }

    /**
     * Adds an already prepared grayscale texture (e.g. from a Procreate brush), resampled to a
     * square of [size] px with area averaging. Returns its id.
     */
    fun addGray(img: GrayImage, kind: TextureKind, size: Int): String {
        val out = ByteArray(size * size)
        val sx = img.width / size.toFloat()
        val sy = img.height / size.toFloat()
        for (y in 0 until size) {
            val y0 = (y * sy).toInt()
            val y1 = maxOf(y0 + 1, ((y + 1) * sy).toInt()).coerceAtMost(img.height)
            for (x in 0 until size) {
                val x0 = (x * sx).toInt()
                val x1 = maxOf(x0 + 1, ((x + 1) * sx).toInt()).coerceAtMost(img.width)
                var sum = 0
                for (yy in y0 until y1) for (xx in x0 until x1) sum += img.data[yy * img.width + xx].toInt() and 0xFF
                out[y * size + x] = (sum / ((y1 - y0) * (x1 - x0))).toByte()
            }
        }
        val name = (if (kind == TextureKind.SHAPE) "shape_" else "grain_") + UUID.randomUUID().toString().take(8)
        val id = "img:$name"
        synchronized(this) { cache[id] = GrayTexture(id, size, out) }
        dir?.let { d ->
            val px = IntArray(size * size) { val v = out[it].toInt() and 0xFF; Color.rgb(v, v, v) }
            val bmp = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
            File(d, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        return id
    }

    fun delete(id: String) {
        if (!id.startsWith("img:")) return
        File(dir, id.removePrefix("img:") + ".png").delete()
        synchronized(this) { cache.remove(id) }
    }

    private fun loadImported(id: String): GrayTexture? {
        val f = File(dir ?: return null, id.removePrefix("img:") + ".png")
        val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return null
        val size = bmp.width
        val px = IntArray(size * size)
        bmp.getPixels(px, 0, size, 0, 0, size, size)
        bmp.recycle()
        return GrayTexture(id, size, ByteArray(size * size) { Color.red(px[it]).toByte() })
    }

    // ---------------------------------------------------- procedural noise

    /** Tileable value noise with integer lattice period. */
    private class PNoise(seed: Int, private val period: Int) {
        private val v = FloatArray(period * period)

        init {
            var s = seed * 1103515245 + 12345
            for (i in v.indices) {
                s = s * 1103515245 + 12345
                v[i] = ((s ushr 8) and 0xFFFF) / 65535f
            }
        }

        fun at(x: Float, y: Float): Float {
            val xf = floor(x); val yf = floor(y)
            val fx = x - xf; val fy = y - yf
            val sx = fx * fx * (3 - 2 * fx)
            val sy = fy * fy * (3 - 2 * fy)
            val x0 = Math.floorMod(xf.toInt(), period); val y0 = Math.floorMod(yf.toInt(), period)
            val x1 = (x0 + 1) % period; val y1 = (y0 + 1) % period
            val a = v[y0 * period + x0] + (v[y0 * period + x1] - v[y0 * period + x0]) * sx
            val b = v[y1 * period + x0] + (v[y1 * period + x1] - v[y1 * period + x0]) * sx
            return a + (b - a) * sy
        }
    }

    /** Tileable fractal noise over u,v in [0,1). */
    private fun fbm(seed: Int, basePeriod: Int, octaves: Int, u: Float, v: Float, gain: Float = 0.5f): Float {
        var sum = 0f
        var amp = 1f
        var norm = 0f
        var p = basePeriod
        for (o in 0 until octaves) {
            sum += noises(seed + o, p).at(u * p, v * p) * amp
            norm += amp
            amp *= gain
            p *= 2
        }
        return sum / norm
    }

    private val noiseCache = HashMap<Long, PNoise>()
    private fun noises(seed: Int, period: Int): PNoise =
        noiseCache.getOrPut((seed.toLong() shl 32) or period.toLong()) { PNoise(seed, period) }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private fun build(id: String, size: Int, f: (u: Float, v: Float) -> Float): GrayTexture {
        val data = ByteArray(size * size)
        for (y in 0 until size) for (x in 0 until size) {
            val u = (x + 0.5f) / size
            val v = (y + 0.5f) / size
            data[y * size + x] = (f(u, v).coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
        }
        return GrayTexture(id, size, data)
    }

    private fun generateShape(id: String): GrayTexture? {
        val n = SHAPE_SIZE
        return when (id) {
            "tex:soft" -> build(id, n) { u, v ->
                val dx = u * 2 - 1; val dy = v * 2 - 1
                val d2 = dx * dx + dy * dy
                if (d2 >= 1f) 0f else exp(-d2 * 4.5f) * (1f - d2)
            }
            "tex:pencil" -> build(id, n) { u, v ->
                val dx = u * 2 - 1; val dy = v * 2 - 1
                val d = sqrt(dx * dx + dy * dy)
                val ang = (atan2(dy, dx) / (2 * PI).toFloat() + 1f) % 1f
                val edge = 0.8f + 0.14f * fbm(3, 8, 2, ang, 0.5f)
                val body = 0.72f + 0.28f * fbm(4, 16, 3, u, v)
                body * (1f - smooth(edge - 0.12f, edge, d))
            }
            "tex:marker" -> build(id, n) { u, v ->
                val dx = abs(u * 2 - 1); val dy = abs(v * 2 - 1)
                val d = (dx.pow(5) + dy.pow(5)).pow(0.2f)
                val streak = 0.88f + 0.12f * fbm(5, 4, 3, u * 0.25f, v)
                streak * (1f - smooth(0.86f, 0.97f, d))
            }
            "tex:chalk" -> build(id, n) { u, v ->
                val dx = u * 2 - 1; val dy = v * 2 - 1
                val d = sqrt(dx * dx + dy * dy)
                val ang = (atan2(dy, dx) / (2 * PI).toFloat() + 1f) % 1f
                val edge = 0.62f + 0.34f * fbm(7, 6, 3, ang, 0.3f)
                val clumps = 0.35f + 0.65f * smooth(0.3f, 0.6f, fbm(8, 16, 4, u, v))
                clumps * (1f - smooth(edge - 0.08f, edge, d))
            }
            "tex:charcoal" -> build(id, n) { u, v ->
                val dx = u * 2 - 1; val dy = v * 2 - 1
                val warp = (fbm(11, 4, 3, u, v) - 0.5f) * 0.5f
                val d = sqrt(dx * dx * 1.1f + dy * dy) + warp
                val streaks = smooth(0.25f, 0.7f, fbm(12, 2, 5, u * 0.15f, v))
                (0.45f + 0.55f * streaks) * (1f - smooth(0.62f, 0.92f, d))
            }
            "tex:watercolor" -> build(id, n) { u, v ->
                val dx = u * 2 - 1; val dy = v * 2 - 1
                val warp = (fbm(21, 4, 3, u, v) - 0.5f) * 0.35f
                val d = sqrt(dx * dx + dy * dy) + warp
                val edge = 0.78f
                val body = 0.55f * (1f - smooth(0.2f, edge, d))
                val rim = 0.55f * exp(-((d - edge + 0.06f) / 0.07f).let { it * it })
                if (d >= 0.95f) 0f else (body + rim) * (0.8f + 0.2f * fbm(22, 16, 2, u, v))
            }
            // bristle brushes: streaks run along the dab x axis (the stroke direction)
            "tex:bristle" -> bristles(id, n, seed = 131, count = 46, flat = false)
            "tex:flat" -> bristles(id, n, seed = 137, count = 70, flat = true)
            "tex:splatter" -> {
                val rnd = java.util.Random(42)
                val dots = List(26) {
                    val a = rnd.nextFloat() * 2 * PI.toFloat()
                    val r = sqrt(rnd.nextFloat()) * 0.78f
                    Triple(0.5f + cos(a) * r * 0.5f, 0.5f + sin(a) * r * 0.5f, 0.015f + rnd.nextFloat() * 0.06f)
                }
                build(id, n) { u, v ->
                    var m = 0f
                    for ((cx, cy, rr) in dots) {
                        val d = sqrt((u - cx) * (u - cx) + (v - cy) * (v - cy))
                        m = maxOf(m, 1f - smooth(rr * 0.75f, rr, d))
                    }
                    m
                }
            }
            else -> null
        }
    }

    /**
     * Bristle dab: thin parallel streaks of different strength across a round or flat
     * envelope. With dense spacing the streaks line up into continuous bristle marks.
     */
    private fun bristles(id: String, n: Int, seed: Int, count: Int, flat: Boolean): GrayTexture {
        val rnd = java.util.Random(seed.toLong())
        val pos = FloatArray(count) { rnd.nextFloat() * 2f - 1f }
        val width = FloatArray(count) { 0.012f + rnd.nextFloat() * 0.03f }
        val strength = FloatArray(count) { 0.35f + 0.65f * rnd.nextFloat() }
        return build(id, n) { u, v ->
            val x = u * 2 - 1; val y = v * 2 - 1
            var s = 0f
            for (i in 0 until count) {
                val d = (y - pos[i]) / width[i]
                s += strength[i] * exp(-d * d)
            }
            // thick paint: bristles only groove the surface, they do not leave gaps
            val streak = (0.62f + 0.38f * s.coerceIn(0f, 1f)) * (0.88f + 0.12f * fbm(seed + 1, 8, 2, u * 0.3f, v))
            val env = if (flat) {
                val ex = abs(x) / (0.55f + 0.1f * fbm(seed + 2, 4, 2, 0.5f, v))
                (1f - smooth(0.7f, 1f, ex)) * (1f - smooth(0.82f, 0.98f, abs(y)))
            } else {
                val ragged = 0.86f + 0.12f * fbm(seed + 2, 6, 2, u, v)
                1f - smooth(ragged - 0.2f, ragged, sqrt(x * x + y * y))
            }
            streak * env
        }
    }

    // ------------------------------------------------------------ paper

    const val PAPER_SIZE = 512

    /** Maps values to a uniform distribution, so paper tooth fills in linearly with pressure. */
    private fun equalize(v: FloatArray): FloatArray {
        val idx = v.indices.sortedBy { v[it] }
        val out = FloatArray(v.size)
        val n = (v.size - 1).coerceAtLeast(1).toFloat()
        for ((rank, i) in idx.withIndex()) out[i] = rank / n
        return out
    }

    private fun field(size: Int, f: (u: Float, v: Float) -> Float): FloatArray {
        val out = FloatArray(size * size)
        for (y in 0 until size) for (x in 0 until size) out[y * size + x] = f((x + 0.5f) / size, (y + 0.5f) / size)
        return out
    }

    /** Tileable cellular noise: distance to the nearest of jittered points on a cells x cells grid. */
    private fun worley(seed: Int, cells: Int, u: Float, v: Float, pts: FloatArray): Float {
        val gx = u * cells; val gy = v * cells
        val cx = floor(gx).toInt(); val cy = floor(gy).toInt()
        var best = 9f
        for (j in -1..1) for (i in -1..1) {
            val ix = cx + i; val iy = cy + j
            val k = (Math.floorMod(iy, cells) * cells + Math.floorMod(ix, cells)) * 2
            val px = ix + pts[k]; val py = iy + pts[k + 1]
            val d = (px - gx) * (px - gx) + (py - gy) * (py - gy)
            if (d < best) best = d
        }
        return sqrt(best)
    }

    private fun toTexture(id: String, size: Int, v: FloatArray) =
        GrayTexture(id, size, ByteArray(v.size) { (v[it].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() })

    private fun generatePaper(id: String): GrayTexture? {
        val n = PAPER_SIZE
        return when (id) {
            "paper:smooth" -> toTexture(id, n, equalize(field(n) { u, v -> fbm(71, 128, 2, u, v, 0.6f) }))
            "paper:drawing" -> {
                // fine tooth plus a few pressed-in fibers
                val h = field(n) { u, v -> 0.65f * fbm(81, 128, 2, u, v, 0.6f) + 0.35f * fbm(82, 32, 3, u, v, 0.5f) }
                val rnd = java.util.Random(83)
                repeat(500) {
                    var x = rnd.nextFloat() * n; var y = rnd.nextFloat() * n
                    val a = rnd.nextFloat() * PI.toFloat() * 2f
                    val len = 10 + rnd.nextInt(40)
                    val dv = (rnd.nextFloat() - 0.4f) * 0.25f
                    var dir = a
                    for (s in 0 until len) {
                        dir += (rnd.nextFloat() - 0.5f) * 0.3f
                        x += cos(dir); y += sin(dir)
                        val i = Math.floorMod(y.toInt(), n) * n + Math.floorMod(x.toInt(), n)
                        h[i] += dv
                    }
                }
                toTexture(id, n, equalize(h))
            }
            "paper:watercolor" -> {
                // cold-pressed: rounded bumps of different size
                val cells = 64
                val rnd = java.util.Random(91)
                val pts = FloatArray(cells * cells * 2) { rnd.nextFloat() }
                val cells2 = 128
                val pts2 = FloatArray(cells2 * cells2 * 2) { rnd.nextFloat() }
                val h = field(n) { u, v ->
                    val warpU = u + (fbm(92, 16, 2, u, v) - 0.5f) * 0.012f
                    val warpV = v + (fbm(93, 16, 2, u, v) - 0.5f) * 0.012f
                    val b1 = 1f - smooth(0f, 0.9f, worley(94, cells, warpU, warpV, pts))
                    val b2 = 1f - smooth(0f, 0.9f, worley(95, cells2, u, v, pts2))
                    0.45f * b1 + 0.2f * b2 + 0.35f * fbm(96, 32, 3, u, v)
                }
                toTexture(id, n, equalize(h))
            }
            "paper:canvas" -> {
                val threads = 40
                val h = field(n) { u, v ->
                    val tx = u * threads; val ty = v * threads
                    val fx = tx - floor(tx); val fy = ty - floor(ty)
                    val px = sin(fx * PI.toFloat()); val py = sin(fy * PI.toFloat())
                    val over = (floor(tx).toInt() + floor(ty).toInt()) % 2 == 0
                    val w = if (over) px * (0.55f + 0.45f * sqrt(py)) else py * (0.55f + 0.45f * sqrt(px))
                    0.8f * w + 0.2f * fbm(97, 64, 3, u, v)
                }
                toTexture(id, n, equalize(h))
            }
            "paper:fine" -> {
                // pigment-grain scale: one texel per document pixel, slightly clumped
                val m = 256
                val rnd = java.util.Random(111)
                val white = FloatArray(m * m) { rnd.nextFloat() }
                val h = FloatArray(m * m)
                for (y in 0 until m) for (x in 0 until m) {
                    var nb = 0f
                    for (j in -1..1) for (i in -1..1) {
                        if (i == 0 && j == 0) continue
                        nb += white[Math.floorMod(y + j, m) * m + Math.floorMod(x + i, m)]
                    }
                    h[y * m + x] = 0.72f * white[y * m + x] + 0.28f * nb / 8f
                }
                toTexture(id, m, equalize(h))
            }
            "paper:clouds" -> build(id, 256) { u, v -> smooth(0.2f, 0.8f, fbm(101, 4, 5, u, v, 0.55f)) }
            else -> null
        }
    }

    private fun generateGrain(id: String): GrayTexture? {
        val n = GRAIN_SIZE
        return when (id) {
            "grain:paper" -> build(id, n) { u, v ->
                // fine paper tooth: mostly light with small dark pits
                val f = fbm(31, 128, 3, u, v, 0.5f)
                0.1f + 0.9f * smooth(0.22f, 0.58f, f)
            }
            "grain:rough" -> build(id, n) { u, v ->
                val f = fbm(41, 64, 4, u, v, 0.55f)
                0.05f + 0.95f * smooth(0.26f, 0.6f, f)
            }
            "grain:canvas" -> build(id, n) { u, v ->
                val k = 48f * 2f * PI.toFloat()
                val wx = 0.5f + 0.5f * sin(u * k)
                val wy = 0.5f + 0.5f * sin(v * k)
                val weave = maxOf(wx * (0.6f + 0.4f * wy), wy * (0.6f + 0.4f * wx))
                (0.35f + 0.65f * weave) * (0.85f + 0.15f * fbm(51, 64, 2, u, v))
            }
            "grain:watercolor" -> build(id, n) { u, v ->
                val f = fbm(61, 4, 5, u, v, 0.55f)
                0.35f + 0.65f * smooth(0.25f, 0.75f, f)
            }
            "grain:noise" -> {
                val rnd = java.util.Random(7)
                GrayTexture(id, n, ByteArray(n * n) { (110 + rnd.nextInt(146)).toByte() })
            }
            else -> null
        }
    }
}
