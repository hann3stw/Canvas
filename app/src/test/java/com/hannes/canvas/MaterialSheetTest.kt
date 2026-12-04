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
        pickup: Float = 0f, offX: Int = 0, offY: Int = 0,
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
        apply(layer, BrushPreview.coverage(b, w / 2, h, size, paper, seed = 11).let { pad(it, w / 2, h) }, c1, op, mul)
        // 2: light pressure line, 3: heavy line crossing it in a second color (paint picks up the first)
        apply(layer, BrushPreview.coverage(b, w, h, size, paper, line(w * 0.55f, h * 0.2f, w * 0.95f, h * 0.35f, 0.15f, 0.35f), 22), c1, op, mul)
        val x0 = w * 0.6f; val y0 = h * 0.85f; val x1 = w * 0.85f; val y1 = h * 0.15f
        val cov3 = BrushPreview.coverage(b, w, h, size, paper, line(x0, y0, x1, y1, 0.5f, 1f), 33)
        if (b.colorPickup > 0f) paintMixed(layer, cov3, b, c2, op, x0, y0, x1, y1, size * 0.4f)
        else apply(layer, cov3, c2, op, mul)
        // 4: tilted pen (side shading)
        apply(layer, BrushPreview.coverage(b, w, h, size, paper, line(w * 0.55f, h * 0.7f, w * 0.97f, h * 0.62f, 0.4f, 0.7f, tilt = 1.25f), 44), c1, op, mul)
        return layer
    }

    /** CPU version of the paint reservoir (Shaders.MIX_FS) along a straight stroke. */
    private fun paintMixed(
        layer: FloatArray, alpha: FloatArray, b: Brush, color: Int, opacity: Float,
        x0: Float, y0: Float, x1: Float, y1: Float, r: Float,
    ) {
        val paint = floatArrayOf(((color shr 16) and 0xFF) / 255f, ((color shr 8) and 0xFF) / 255f, (color and 0xFF) / 255f)
        val len = kotlin.math.hypot(x1 - x0, y1 - y0)
        val dx = (x1 - x0) / len; val dy = (y1 - y0) / len
        val steps = len.toInt() + 1
        val res = Array(steps) { FloatArray(3) }
        val cur = paint.copyOf()
        val pick = 1f - Math.pow((1f - b.colorPickup * 0.9f).toDouble(), 1.0 / r).toFloat()
        val reload = 1f - Math.pow((1f - b.colorReload * 0.9f).toDouble(), 1.0 / r).toFloat()
        for (st in 0 until steps) {
            val sx = x0 + dx * (st + r * 0.5f); val sy = y0 + dy * (st + r * 0.5f)
            var ar = 0f; var ag = 0f; var ab = 0f; var aa = 0f
            for (j in -1..1) for (i in -1..1) {
                val px = (sx + i * r * 0.27f).toInt().coerceIn(0, w - 1)
                val py = (sy + j * r * 0.27f).toInt().coerceIn(0, h - 1)
                val o = (py * w + px) * 4
                ar += layer[o]; ag += layer[o + 1]; ab += layer[o + 2]; aa += layer[o + 3]
            }
            ar /= 9; ag /= 9; ab /= 9; aa /= 9
            if (aa > 0.002f) {
                val t = pick * aa
                cur[0] += (ar / aa - cur[0]) * t; cur[1] += (ag / aa - cur[1]) * t; cur[2] += (ab / aa - cur[2]) * t
            }
            for (c in 0..2) cur[c] += (paint[c] - cur[c]) * reload
            res[st] = cur.copyOf()
        }
        for (i in alpha.indices) {
            val k = (alpha[i] * opacity).coerceIn(0f, 1f)
            if (k <= 0f) continue
            val t = (((i % w) - x0) * dx + ((i / w) - y0) * dy).toInt().coerceIn(0, steps - 1)
            val o = i * 4
            for (c in 0..2) layer[o + c] = res[t][c] * k + layer[o + c] * (1 - k)
            layer[o + 3] = k + layer[o + 3] - k * layer[o + 3]
        }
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
