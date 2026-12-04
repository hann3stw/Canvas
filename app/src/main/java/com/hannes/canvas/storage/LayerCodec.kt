package com.hannes.canvas.storage

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/** The painted part of a layer: premultiplied RGBA of the rectangle ([left], [top], [width] x [height]). */
class LayerPixels(val left: Int, val top: Int, val width: Int, val height: Int, val data: ByteArray) {
    val isEmpty get() = width <= 0 || height <= 0

    /** Alpha (0..255) at a document pixel, 0 outside the rectangle. */
    fun alphaAt(x: Int, y: Int): Int {
        val lx = x - left
        val ly = y - top
        if (lx < 0 || ly < 0 || lx >= width || ly >= height) return 0
        return data[(ly * width + lx) * 4 + 3].toInt() and 0xFF
    }

    companion object {
        val EMPTY = LayerPixels(0, 0, 0, 0, ByteArray(0))
    }
}

/**
 * Layer files: only the painted rectangle of the layer is stored, deflate-compressed.
 * Format: "CVL1", doc width, doc height, left, top, width, height (ints), then the pixels.
 */
object LayerCodec {
    private const val MAGIC = 0x43564C31 // CVL1

    /** Bounds (left, top, right, bottom) of the pixels with alpha > 0, null if there are none. */
    fun bounds(px: ByteArray, w: Int, h: Int): IntArray? {
        var l = w; var t = h; var r = -1; var b = -1
        for (y in 0 until h) {
            var row = y * w * 4 + 3
            var first = -1
            var last = -1
            for (x in 0 until w) {
                if (px[row] != 0.toByte()) {
                    if (first < 0) first = x
                    last = x
                }
                row += 4
            }
            if (first >= 0) {
                if (first < l) l = first
                if (last > r) r = last
                if (y < t) t = y
                b = y
            }
        }
        return if (r < 0) null else intArrayOf(l, t, r + 1, b + 1)
    }

    /** The painted part of a full-size layer. */
    fun crop(px: ByteArray, w: Int, h: Int): LayerPixels {
        val bb = bounds(px, w, h) ?: return LayerPixels.EMPTY
        val cw = bb[2] - bb[0]
        val ch = bb[3] - bb[1]
        val out = ByteArray(cw * ch * 4)
        for (y in 0 until ch) System.arraycopy(px, ((bb[1] + y) * w + bb[0]) * 4, out, y * cw * 4, cw * 4)
        return LayerPixels(bb[0], bb[1], cw, ch, out)
    }

    fun write(out: OutputStream, docW: Int, docH: Int, p: LayerPixels) {
        val d = DataOutputStream(out)
        d.writeInt(MAGIC)
        d.writeInt(docW); d.writeInt(docH)
        d.writeInt(p.left); d.writeInt(p.top); d.writeInt(p.width); d.writeInt(p.height)
        d.flush()
        if (!p.isEmpty) {
            val def = Deflater(Deflater.BEST_SPEED)
            val z = DeflaterOutputStream(out, def, 1 shl 16)
            z.write(p.data)
            z.finish()
            def.end()
        }
        out.flush()
    }

    fun read(input: InputStream, docW: Int, docH: Int): LayerPixels {
        val d = DataInputStream(input)
        if (d.readInt() != MAGIC) throw IOException("not a layer file")
        val w = d.readInt(); val h = d.readInt()
        if (w != docW || h != docH) throw IOException("layer size $w x $h does not match $docW x $docH")
        val l = d.readInt(); val t = d.readInt(); val cw = d.readInt(); val ch = d.readInt()
        if (cw <= 0 || ch <= 0) return LayerPixels.EMPTY
        if (l < 0 || t < 0 || l + cw > docW || t + ch > docH) throw IOException("layer rectangle out of bounds")
        val data = ByteArray(cw * ch * 4)
        val inf = java.util.zip.Inflater()
        try {
            val z = InflaterInputStream(d, inf, 1 shl 16)
            var off = 0
            while (off < data.size) {
                val n = z.read(data, off, data.size - off)
                if (n < 0) throw IOException("layer data truncated")
                off += n
            }
        } finally {
            inf.end()
        }
        return LayerPixels(l, t, cw, ch, data)
    }
}
