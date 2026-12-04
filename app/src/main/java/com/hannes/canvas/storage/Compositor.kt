package com.hannes.canvas.storage

/** One layer for flattening (blend mode names as in [com.hannes.canvas.engine.BlendMode]). */
class FlatLayer(
    val pixels: LayerPixels,
    val opacity: Float,
    val visible: Boolean,
    val blend: String,
    val clipping: Boolean,
)

/**
 * Flattens layers on the CPU exactly like the GPU composite shader (premultiplied RGBA):
 * normal, multiply, screen, overlay, add; clipping masks use the raw alpha of the base layer.
 */
object Compositor {
    /**
     * @param background opaque ARGB color, or null for a transparent background.
     * @return premultiplied RGBA bytes, [w] x [h].
     */
    fun flatten(w: Int, h: Int, background: Int?, layers: List<FlatLayer>): ByteArray {
        val n = w * h
        val out = ByteArray(n * 4)
        if (background != null) {
            val r = (background shr 16 and 0xFF).toByte()
            val g = (background shr 8 and 0xFF).toByte()
            val b = (background and 0xFF).toByte()
            var i = 0
            while (i < out.size) {
                out[i] = r; out[i + 1] = g; out[i + 2] = b; out[i + 3] = -1
                i += 4
            }
        }
        var base: FlatLayer? = null
        for (layer in layers) {
            val clipBase = if (layer.clipping) base else null
            if (!layer.clipping) base = layer
            if (!layer.visible) continue
            if (clipBase != null && !clipBase.visible) continue
            blendInto(out, w, layer, clipBase?.pixels)
        }
        return out
    }

    private fun blendInto(out: ByteArray, w: Int, layer: FlatLayer, clip: LayerPixels?) {
        val p = layer.pixels
        if (p.isEmpty) return
        val mode = when (layer.blend) {
            "MULTIPLY" -> 1
            "SCREEN" -> 2
            "OVERLAY" -> 3
            "ADD" -> 4
            else -> 0
        }
        val op = layer.opacity.coerceIn(0f, 1f)
        val src = p.data
        for (ly in 0 until p.height) {
            val y = p.top + ly
            for (lx in 0 until p.width) {
                val si = (ly * p.width + lx) * 4
                val sa0 = src[si + 3].toInt() and 0xFF
                if (sa0 == 0) continue
                val x = p.left + lx
                var k = op / 255f
                if (clip != null) {
                    val ca = clip.alphaAt(x, y)
                    if (ca == 0) continue
                    k *= ca / 255f
                }
                val sr = (src[si].toInt() and 0xFF) * k
                val sg = (src[si + 1].toInt() and 0xFF) * k
                val sb = (src[si + 2].toInt() and 0xFF) * k
                val sa = sa0 * k
                val di = (y * w + x) * 4
                val dr = (out[di].toInt() and 0xFF) / 255f
                val dg = (out[di + 1].toInt() and 0xFF) / 255f
                val db = (out[di + 2].toInt() and 0xFF) / 255f
                val da = (out[di + 3].toInt() and 0xFF) / 255f
                val or: Float
                val og: Float
                val ob: Float
                val oa: Float
                if (mode == 0) {
                    val inv = 1f - sa
                    or = sr + dr * inv; og = sg + dg * inv; ob = sb + db * inv; oa = sa + da * inv
                } else {
                    val csr = sr / sa; val csg = sg / sa; val csb = sb / sa
                    val cdr = if (da > 0f) dr / da else 0f
                    val cdg = if (da > 0f) dg / da else 0f
                    val cdb = if (da > 0f) db / da else 0f
                    val both = sa * da
                    or = (1f - da) * sr + (1f - sa) * dr + both * blend(mode, csr, cdr)
                    og = (1f - da) * sg + (1f - sa) * dg + both * blend(mode, csg, cdg)
                    ob = (1f - da) * sb + (1f - sa) * db + both * blend(mode, csb, cdb)
                    oa = sa + da - both
                }
                out[di] = toByte(or); out[di + 1] = toByte(og); out[di + 2] = toByte(ob); out[di + 3] = toByte(oa)
            }
        }
    }

    private fun blend(mode: Int, s: Float, d: Float): Float = when (mode) {
        1 -> s * d
        2 -> s + d - s * d
        3 -> if (d <= 0.5f) 2f * s * d else 1f - 2f * (1f - s) * (1f - d)
        4 -> minOf(s + d, 1f)
        else -> s
    }

    private fun toByte(v: Float): Byte = (v * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()

    /** Premultiplied -> straight RGBA (for PNG / PSD), in place. */
    fun unpremultiply(px: ByteArray) {
        var i = 0
        while (i < px.size) {
            val a = px[i + 3].toInt() and 0xFF
            if (a in 1..254) {
                for (c in 0 until 3) {
                    val v = px[i + c].toInt() and 0xFF
                    px[i + c] = ((v * 255 + a / 2) / a).coerceAtMost(255).toByte()
                }
            }
            i += 4
        }
    }
}
