package com.hannes.canvas

import com.hannes.canvas.brush.GrayImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.Inflater

/** Minimal PNG decoder for tests: 8-bit gray / gray+alpha / RGB / RGBA, not interlaced. */
object MiniPng {
    fun decodeGray(bytes: ByteArray): GrayImage? {
        val bb = ByteBuffer.wrap(bytes)
        if (bb.long != -0x76afb1b8f2f5e5f6L) return null // \x89PNG\r\n\x1a\n
        var w = 0; var h = 0; var colorType = 0; var depth = 0; var interlace = 0
        val idat = ByteArrayOutputStream()
        while (bb.remaining() >= 12) {
            val len = bb.int
            val type = ByteArray(4).also { bb.get(it) }.toString(Charsets.US_ASCII)
            val data = ByteArray(len).also { bb.get(it) }
            bb.int // crc
            when (type) {
                "IHDR" -> {
                    val d = ByteBuffer.wrap(data)
                    w = d.int; h = d.int; depth = d.get().toInt(); colorType = d.get().toInt()
                    d.get(); d.get(); interlace = d.get().toInt()
                }
                "IDAT" -> idat.write(data)
                "IEND" -> break
            }
        }
        if (depth != 8 || interlace != 0) return null
        val ch = when (colorType) { 0 -> 1; 2 -> 3; 4 -> 2; 6 -> 4; else -> return null }
        val stride = w * ch
        val raw = ByteArray((stride + 1) * h)
        Inflater().apply { setInput(idat.toByteArray()); inflate(raw); end() }
        val cur = ByteArray(stride)
        val prev = ByteArray(stride)
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val f = raw[y * (stride + 1)].toInt()
            for (i in 0 until stride) {
                val x = raw[y * (stride + 1) + 1 + i].toInt() and 0xFF
                val a = if (i >= ch) cur[i - ch].toInt() and 0xFF else 0
                val b = prev[i].toInt() and 0xFF
                val c = if (i >= ch) prev[i - ch].toInt() and 0xFF else 0
                val v = when (f) {
                    0 -> x
                    1 -> x + a
                    2 -> x + b
                    3 -> x + (a + b) / 2
                    4 -> {
                        val p = a + b - c
                        val pa = kotlin.math.abs(p - a); val pb = kotlin.math.abs(p - b); val pc = kotlin.math.abs(p - c)
                        x + if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                    }
                    else -> x
                }
                cur[i] = v.toByte()
            }
            for (px in 0 until w) {
                val o = px * ch
                val l: Int
                val al: Int
                when (ch) {
                    1 -> { l = cur[o].toInt() and 0xFF; al = 255 }
                    2 -> { l = cur[o].toInt() and 0xFF; al = cur[o + 1].toInt() and 0xFF }
                    3 -> { l = lum(cur, o); al = 255 }
                    else -> { l = lum(cur, o); al = cur[o + 3].toInt() and 0xFF }
                }
                out[y * w + px] = (l * al / 255).toByte()
            }
            System.arraycopy(cur, 0, prev, 0, stride)
        }
        return GrayImage(w, h, out)
    }

    private fun lum(a: ByteArray, o: Int) =
        ((a[o].toInt() and 0xFF) * 299 + (a[o + 1].toInt() and 0xFF) * 587 + (a[o + 2].toInt() and 0xFF) * 114) / 1000
}
