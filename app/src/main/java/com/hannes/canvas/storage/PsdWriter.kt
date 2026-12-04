package com.hannes.canvas.storage

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream

/** A layer for the PSD file (pixels premultiplied, as stored). */
class PsdLayer(
    val name: String,
    val pixels: LayerPixels,
    val opacity: Float,
    val visible: Boolean,
    val blend: String,
    val clipping: Boolean,
)

/**
 * Writes a layered Photoshop file (8 bit RGB, RLE compressed): every layer with name,
 * opacity, blend mode, visibility and clipping, plus the flattened picture.
 */
object PsdWriter {
    /**
     * @param merged flattened picture, premultiplied RGBA [w] x [h].
     * @param transparent true when the picture has no background (merged image gets alpha).
     */
    fun write(out: OutputStream, w: Int, h: Int, layers: List<PsdLayer>, merged: ByteArray, transparent: Boolean) {
        val d = DataOutputStream(out.buffered(1 shl 16))
        val channels = if (transparent) 4 else 3
        // header
        d.writeBytes("8BPS")
        d.writeShort(1)
        d.write(ByteArray(6))
        d.writeShort(channels)
        d.writeInt(h)
        d.writeInt(w)
        d.writeShort(8)
        d.writeShort(3) // RGB
        d.writeInt(0) // color mode data
        d.writeInt(0) // image resources

        // layer and mask information
        val info = layerInfo(layers, transparent)
        d.writeInt(4 + info.size + 4)
        d.writeInt(info.size)
        d.write(info)
        d.writeInt(0) // global layer mask info

        // merged image
        val straight = merged.copyOf()
        Compositor.unpremultiply(straight)
        val planes = (0 until channels).map { c -> plane(straight, w, h, c) }
        writeRle(d, planes, w, h)
        d.flush()
    }

    private fun layerInfo(layers: List<PsdLayer>, transparent: Boolean): ByteArray {
        val records = ByteArrayOutputStream()
        val r = DataOutputStream(records)
        val images = ByteArrayOutputStream()
        // negative count: the first alpha channel holds the transparency of the merged result
        r.writeShort(if (transparent) -layers.size else layers.size)
        for (l in layers) {
            val p = l.pixels
            val chData: List<ByteArray>
            if (p.isEmpty) {
                chData = List(4) { byteArrayOf(0, 0) } // raw, no rows
            } else {
                val straight = p.data.copyOf()
                Compositor.unpremultiply(straight)
                // channel order in the record: -1 (alpha), 0, 1, 2
                chData = listOf(3, 0, 1, 2).map { c ->
                    val bo = ByteArrayOutputStream()
                    writeRle(DataOutputStream(bo), listOf(plane(straight, p.width, p.height, c)), p.width, p.height)
                    bo.toByteArray()
                }
            }
            r.writeInt(p.top); r.writeInt(p.left); r.writeInt(p.top + p.height); r.writeInt(p.left + p.width)
            r.writeShort(4)
            val ids = intArrayOf(-1, 0, 1, 2)
            for (i in 0 until 4) {
                r.writeShort(ids[i])
                r.writeInt(chData[i].size)
            }
            r.writeBytes("8BIM")
            r.writeBytes(blendKey(l.blend))
            r.writeByte((l.opacity.coerceIn(0f, 1f) * 255f + 0.5f).toInt())
            r.writeByte(if (l.clipping) 1 else 0)
            r.writeByte(if (l.visible) 0 else 0x02)
            r.writeByte(0)
            val extra = extraData(l.name)
            r.writeInt(extra.size)
            r.write(extra)
            for (c in chData) images.write(c)
        }
        val all = ByteArrayOutputStream()
        all.write(records.toByteArray())
        all.write(images.toByteArray())
        if (all.size() % 2 != 0) all.write(0)
        return all.toByteArray()
    }

    private fun extraData(name: String): ByteArray {
        val bo = ByteArrayOutputStream()
        val d = DataOutputStream(bo)
        d.writeInt(0) // layer mask data
        d.writeInt(0) // blending ranges
        // Pascal name (ASCII), padded to a multiple of 4 bytes
        val ascii = name.map { if (it.code in 32..126) it.code.toByte() else '?'.code.toByte() }.take(255).toByteArray()
        d.writeByte(ascii.size)
        d.write(ascii)
        var len = 1 + ascii.size
        while (len % 4 != 0) { d.writeByte(0); len++ }
        // full Unicode name
        val uni = ByteArrayOutputStream()
        val u = DataOutputStream(uni)
        u.writeInt(name.length)
        for (ch in name) u.writeChar(ch.code)
        while (uni.size() % 4 != 0) u.writeByte(0)
        d.writeBytes("8BIM")
        d.writeBytes("luni")
        d.writeInt(uni.size())
        d.write(uni.toByteArray())
        return bo.toByteArray()
    }

    private fun blendKey(b: String) = when (b) {
        "MULTIPLY" -> "mul "
        "SCREEN" -> "scrn"
        "OVERLAY" -> "over"
        "ADD" -> "lddg"
        else -> "norm"
    }

    private fun plane(px: ByteArray, w: Int, h: Int, c: Int): ByteArray {
        val out = ByteArray(w * h)
        var i = c
        for (k in out.indices) {
            out[k] = px[i]
            i += 4
        }
        return out
    }

    /** Compression 1 (RLE): all row byte counts, then all rows, plane after plane. */
    private fun writeRle(d: DataOutputStream, planes: List<ByteArray>, w: Int, h: Int) {
        val rows = ArrayList<ByteArray>(planes.size * h)
        for (p in planes) for (y in 0 until h) rows.add(PackBits.encode(p, y * w, w))
        d.writeShort(1)
        for (r in rows) d.writeShort(r.size)
        for (r in rows) d.write(r)
    }
}

/** PackBits run-length coding as used by PSD and TIFF. */
object PackBits {
    fun encode(src: ByteArray, off: Int, len: Int): ByteArray {
        val out = ByteArrayOutputStream(len / 2 + 8)
        var i = 0
        while (i < len) {
            // run of equal bytes?
            var run = 1
            while (i + run < len && run < 128 && src[off + i + run] == src[off + i]) run++
            if (run >= 2) {
                out.write(1 - run)
                out.write(src[off + i].toInt())
                i += run
                continue
            }
            // literal bytes up to the next run of 2+
            val start = i
            var n = 0
            while (i < len && n < 128) {
                if (i + 1 < len && src[off + i] == src[off + i + 1]) break
                i++; n++
            }
            out.write(n - 1)
            out.write(src, off + start, n)
        }
        return out.toByteArray()
    }

    fun decode(src: ByteArray, outLen: Int): ByteArray {
        val out = ByteArray(outLen)
        var i = 0
        var o = 0
        while (i < src.size && o < outLen) {
            val n = src[i++].toInt()
            if (n >= 0) {
                System.arraycopy(src, i, out, o, n + 1)
                i += n + 1; o += n + 1
            } else if (n != -128) {
                val c = 1 - n
                java.util.Arrays.fill(out, o, o + c, src[i++])
                o += c
            }
        }
        return out
    }
}
