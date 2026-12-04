package com.hannes.canvas

import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.BrushPreview
import com.hannes.canvas.brush.BrushTextures
import com.hannes.canvas.brush.BuiltinBrushes
import com.hannes.canvas.brush.InputPoint
import com.hannes.canvas.brush.PaperType
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Paints every built-in brush with color on paper (CPU mirror of the GPU pipeline) so the
 * material look can be checked without a device. Writes PPMs when brushPreviewDir is set.
 */
class MaterialSheetTest {
    private val w = 900
    private val h = 320

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, p0: Float, p1: Float, tilt: Float = 0.3f, n: Int = 80) =
        (0..n).map { i ->
            val t = i / n.toFloat()
            val swell = sin(t * PI.toFloat())
            InputPoint(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, (p0 + (p1 - p0) * swell).coerceIn(0.02f, 1f), tilt, 0f, i * 8.0)
        }

    /** Applies one stroke to a premultiplied RGBA float layer, like applyStroke() in the shader. */
    private fun apply(
        layer: FloatArray, alpha: FloatArray, color: Int, opacity: Float, multiply: Boolean,
        pickup: Float = 0f, offX: Int = 0, offY: Int = 0, layering: Boolean = false,
    ) {
        val cr = ((color shr 16) and 0xFF) / 255f
        val cg = ((color shr 8) and 0xFF) / 255f
        val cb = (color and 0xFF) / 255f
        val before = if (pickup > 0f) layer.copyOf() else layer
        for (i in alpha.indices) {
            val k = (alpha[i] * opacity).coerceIn(0f, 1f)
            if (k <= 0f) continue
            val o = i * 4
            val la = layer[o + 3]
            var sr = cr; var sg = cg; var sb = cb
            if (pickup > 0f) {
                // wet mix (DAB_FS mode 2): paint takes on the color found behind the brush
                val x = (i % w - offX).coerceIn(0, w - 1)
                val y = (i / w - offY).coerceIn(0, h - 1)
                val q = (y * w + x) * 4
                val pa = before[q + 3]
                if (pa > 0.002f) {
                    val t = pickup * pa
                    sr += (before[q] / pa - sr) * t
                    sg += (before[q + 1] / pa - sg) * t
                    sb += (before[q + 2] / pa - sb) * t
                }
            }
            if (layering) {
                val m = paintMix(floatArrayOf(layer[o], layer[o + 1], layer[o + 2], la), floatArrayOf(sr, sg, sb, 1f), k)
                for (c in 0..3) layer[o + c] = m[c]
                continue
            }
            if (multiply) {
                val lr = if (la > 0f) layer[o] / la else 1f
                val lg = if (la > 0f) layer[o + 1] / la else 1f
                val lb = if (la > 0f) layer[o + 2] / la else 1f
                layer[o] = k * (1 - la) * sr + la * lr * (1 - k + k * sr)
                layer[o + 1] = k * (1 - la) * sg + la * lg * (1 - k + k * sg)
                layer[o + 2] = k * (1 - la) * sb + la * lb * (1 - k + k * sb)
            } else {
                layer[o] = sr * k + layer[o] * (1 - k)
                layer[o + 1] = sg * k + layer[o + 1] * (1 - k)
                layer[o + 2] = sb * k + layer[o + 2] * (1 - k)
            }
            layer[o + 3] = k + la - k * la
        }
    }

    private fun sheet(b: Brush, paper: PaperType, c1: Int, c2: Int): FloatArray {
        val layer = FloatArray(w * h * 4)
        val size = b.defaultSize
        val op = b.defaultOpacity
        val mul = b.transparentPigment
        // 1: S-curve with pressure swell
        apply(layer, BrushPreview.coverage(b, w / 2, h, size, paper, seed = 11).let { pad(it, w / 2, h) }, c1, op, mul, layering = b.pigmentLayering)
        // 2: light pressure line, 3: heavy line crossing it in a second color (paint picks up the first)
        apply(layer, BrushPreview.coverage(b, w, h, size, paper, line(w * 0.55f, h * 0.2f, w * 0.95f, h * 0.35f, 0.15f, 0.35f), 22), c1, op, mul, layering = b.pigmentLayering)
        val x0 = w * 0.6f; val y0 = h * 0.85f; val x1 = w * 0.85f; val y1 = h * 0.15f
        if (b.colorPickup > 0f) {
            paintDirect(layer, b, c2, op, line(x0, y0, x1, y1, 0.5f, 1f), size, paper)
            // scrubbing back and forth over the first color: the longer, the more it mixes
            val zig = (0..10).map { k ->
                val t = k / 10f
                InputPoint(w * 0.62f + t * w * 0.3f, h * (if (k % 2 == 0) 0.17f else 0.4f), 0.8f, 0.3f, 0f, k * 8.0)
            }
            paintDirect(layer, b, c2, op, zig, size, paper)
        } else {
            apply(layer, BrushPreview.coverage(b, w, h, size, paper, line(x0, y0, x1, y1, 0.5f, 1f), 33), c2, op, mul, layering = b.pigmentLayering)
        }
        // 4: tilted pen (side shading)
        apply(layer, BrushPreview.coverage(b, w, h, size, paper, line(w * 0.55f, h * 0.7f, w * 0.97f, h * 0.62f, 0.4f, 0.7f, tilt = 1.25f), 44), c1, op, mul, layering = b.pigmentLayering)
        return layer
    }

    /**
     * CPU version of the color mixing paint path (Shaders.MIX_FS + DAB_FS mode 4): every dab
     * updates the reservoir from the layer and is applied straight onto the layer.
     */
    private fun paintDirect(layer: FloatArray, b: Brush, color: Int, opacity: Float, pts: List<InputPoint>, size: Float, paper: PaperType) {
        val tooth = (b.paperTooth * paper.tooth).coerceIn(0f, 1f)
        val paperTex = com.hannes.canvas.brush.BrushTextures.get(paper.texture)
        val fineTex = com.hannes.canvas.brush.BrushTextures.get(PaperType.FINE)
        val paperScale = paper.scale * com.hannes.canvas.brush.BrushTextures.PAPER_SIZE
        val tf = b.toothFineness.coerceIn(0f, 1f)
        val paint = floatArrayOf(((color shr 16) and 0xFF) / 255f, ((color shr 8) and 0xFF) / 255f, (color and 0xFF) / 255f)
        val res = paint.copyOf()
        val pick = b.colorPickup * 0.9f
        val reload = b.colorReload * 0.9f
        var lx = 0f; var ly = 0f
        var first = true
        val spacing = b.spacing * size
        for (seg in 0 until pts.size - 1) {
            val p0 = pts[seg]; val p1 = pts[seg + 1]
            val segLen = kotlin.math.hypot(p1.x - p0.x, p1.y - p0.y)
            val n = maxOf(1, (segLen / spacing).toInt())
            for (k in 0 until n) {
                val t = k / n.toFloat()
                val x = p0.x + (p1.x - p0.x) * t; val y = p0.y + (p1.y - p0.y) * t
                val pr = p0.pressure + (p1.pressure - p0.pressure) * t
                val r = (size / 2f * (1f - b.pressureSize * (1f - pr))).coerceAtLeast(1f)
                val alpha = 1f - b.pressureOpacity * (1f - pr)
                val dx = if (first) 0f else x - lx; val dy = if (first) 0f else y - ly
                val step = kotlin.math.hypot(dx, dy)
                val travel = if (first) 0.5f else (step / r).coerceIn(0.02f, 2f)
                val dirX = if (step > 0.01f) dx / step else 0f; val dirY = if (step > 0.01f) dy / step else 0f
                // reservoir
                val pk = if (first) pick * 0.25f else 1f - Math.pow((1f - pick).toDouble(), travel.toDouble()).toFloat()
                val rl = if (first) 0f else 1f - Math.pow((1f - reload).toDouble(), travel.toDouble()).toFloat()
                var ar = 0f; var ag = 0f; var ab = 0f; var aa = 0f
                for (j in -1..1) for (i in -1..1) {
                    val px = (x + dirX * r * 0.5f + i * r * 0.27f).toInt().coerceIn(0, w - 1)
                    val py = (y + dirY * r * 0.5f + j * r * 0.27f).toInt().coerceIn(0, h - 1)
                    val o = (py * w + px) * 4
                    ar += layer[o]; ag += layer[o + 1]; ab += layer[o + 2]; aa += layer[o + 3]
                }
                ar /= 9; ag /= 9; ab /= 9; aa /= 9
                if (aa > 0.002f) pigment(res, floatArrayOf(ar / aa, ag / aa, ab / aa), (pk * aa).coerceIn(0f, 1f))
                pigment(res, paint, rl)
                // dab straight onto the layer
                val x0 = maxOf(0, (x - r - 2).toInt()); val x1 = minOf(w - 1, (x + r + 2).toInt())
                val y0 = maxOf(0, (y - r - 2).toInt()); val y1 = minOf(h - 1, (y + r + 2).toInt())
                val before = layer.copyOf()
                for (py in y0..y1) for (px in x0..x1) {
                    val d = kotlin.math.hypot(px + 0.5f - x, py + 0.5f - y) / r
                    if (d >= 1f) continue
                    var f = ((1f - d) / maxOf(1f - b.hardness, 0.05f)).coerceIn(0f, 1f)
                    f = f * f * (3 - 2 * f)
                    var k0 = (f * alpha * opacity).coerceIn(0f, 0.995f)
                    if (tooth > 0f && paperTex != null && fineTex != null) {
                        val hpP = paperTex.sample(px / paperScale, py / paperScale, wrap = true)
                        val hp = hpP + (fineTex.sample(px / PaperType.FINE_SIZE.toFloat(), py / PaperType.FINE_SIZE.toFloat(), wrap = true) - hpP) * tf
                        val depth = f * alpha * (2.6f - 1.4f * tooth)
                        val soft = 0.12f - 0.06f * tf
                        val e0 = 1f - depth - soft; val e1 = 1f - depth + soft
                        val tt = ((hp - e0) / (e1 - e0)).coerceIn(0f, 1f)
                        k0 *= 1f + (tt * tt * (3 - 2 * tt) - 1f) * tooth
                    }
                    val kk = 1f - Math.pow((1f - k0).toDouble(), travel.toDouble()).toFloat()
                    val o = (py * w + px) * 4
                    val sx = (px - dx).toInt().coerceIn(0, w - 1); val sy = (py - dy).toInt().coerceIn(0, h - 1)
                    val so = (sy * w + sx) * 4
                    val drag = (b.colorStretch * before[so + 3]).coerceIn(0f, 1f)
                    val mixed = paintMix(floatArrayOf(res[0], res[1], res[2], 1f), before.copyOfRange(so, so + 4), drag)
                    val out = paintMix(before.copyOfRange(o, o + 4), mixed, kk)
                    System.arraycopy(out, 0, layer, o, 4)
                }
                lx = x; ly = y
                first = false
            }
        }
    }

    /** Pigment-like mixing (Shaders pigmentMix): weighted geometric mean, in place into [a]. */
    private fun pigment(a: FloatArray, b: FloatArray, t: Float) {
        for (c in 0..2) {
            val la = kotlin.math.ln(maxOf(a[c], 0.02f)); val lb = kotlin.math.ln(maxOf(b[c], 0.02f))
            a[c] = kotlin.math.exp(la + (lb - la) * t.coerceIn(0f, 1f))
        }
    }

    /** Shaders paintMix: premultiplied, paper blends normally. */
    private fun paintMix(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        val al = a[3] + (b[3] - a[3]) * t
        if (a[3] < 0.002f || b[3] < 0.002f || al < 0.0001f) return FloatArray(4) { a[it] + (b[it] - a[it]) * t }
        val ca = floatArrayOf(a[0] / a[3], a[1] / a[3], a[2] / a[3])
        pigment(ca, floatArrayOf(b[0] / b[3], b[1] / b[3], b[2] / b[3]), t * b[3] / al)
        return floatArrayOf(ca[0] * al, ca[1] * al, ca[2] * al, al)
    }

    private fun pad(a: FloatArray, aw: Int, ah: Int): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until ah) System.arraycopy(a, y * aw, out, y * w, aw)
        return out
    }

    private fun writePpm(file: File, layer: FloatArray, paper: PaperType) {
        val bytes = ByteArray(w * h * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val o = i * 4
            val a = layer[o + 3]
            for (c in 0..2) {
                val v = layer[o + c] + (1f - a)
                bytes[i * 3 + c] = (v * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        file.outputStream().use {
            it.write("P6 $w $h 255\n".toByteArray())
            it.write(bytes)
        }
    }

    @Test
    fun materialSheets() {
        val outDir = System.getProperty("brushPreviewDir")?.let { File(it, "material").apply { mkdirs() } }
        val colors = mapOf(
            "pencil" to (0x3C3C44 to 0x3C3C44),
            "colored_pencil" to (0xD8443A to 0x2E6FD0),
            "gouache" to (0x202024 to 0xF0386A),
            "oil" to (0x2E6FD0 to 0xF2C230),
            "fineliner" to (0x15151A to 0x1E3C8C),
            "ink" to (0x101014 to 0x101014),
            "marker" to (0xF08A24 to 0x2E7FD8),
            "airbrush" to (0xD8443A to 0x2E7FD8),
            "watercolor" to (0x2E6FD0 to 0xF2C230),
            "chalk" to (0xE0583A to 0x3A7AE0),
            "charcoal" to (0x202024 to 0x202024),
            "blender" to (0x777777 to 0x777777),
        )
        for (b in BuiltinBrushes.all) {
            val (c1, c2) = colors[b.id] ?: continue
            for (paper in listOf(PaperType.DRAWING, PaperType.WATERCOLOR)) {
                val layer = sheet(b, paper, c1, c2)
                val painted = (0 until w * h).count { layer[it * 4 + 3] > 0.05f }
                assertTrue("${b.id} paints", painted > 1500)
                outDir?.let { writePpm(File(it, "${b.id}_${paper.name.lowercase()}.ppm"), layer, paper) }
            }
        }
    }
}
