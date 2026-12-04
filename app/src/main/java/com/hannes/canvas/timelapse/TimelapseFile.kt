package com.hannes.canvas.timelapse

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/**
 * Recording of a drawing (drawings/<id>/timelapse.bin), appended to while painting:
 * "CTL1", video width, video height, then records [type:1][length:4][data].
 *
 * Every time the app starts recording again a new segment begins with a CONFIG record
 * (the H.264 parameter sets), followed by its frames. A record cut off at the end
 * (app killed while writing) is ignored.
 */
object TimelapseFile {
    const val NAME = "timelapse.bin"
    const val CONFIG: Byte = 1
    const val FRAME: Byte = 2
    const val KEY_FRAME: Byte = 3
    private const val HEADER = 12
    private const val MAX_RECORD = 64 * 1024 * 1024
    private val MAGIC = byteArrayOf('C'.code.toByte(), 'T'.code.toByte(), 'L'.code.toByte(), '1'.code.toByte())

    data class Header(val width: Int, val height: Int)

    fun readHeader(f: File): Header? {
        if (!f.isFile || f.length() < HEADER) return null
        return try {
            DataInputStream(f.inputStream()).use { header(it) }
        } catch (e: Exception) {
            null
        }
    }

    private fun header(input: DataInputStream): Header? {
        val m = ByteArray(4)
        input.readFully(m)
        if (!m.contentEquals(MAGIC)) return null
        val w = input.readInt()
        val h = input.readInt()
        return if (w in 16..8192 && h in 16..8192) Header(w, h) else null
    }

    /**
     * Calls [onRecord] for every complete record; returns the header (null: no recording).
     * [onRecord] may throw to stop reading.
     */
    fun read(f: File, onRecord: (type: Byte, data: ByteArray) -> Unit): Header? {
        if (!f.isFile) return null
        DataInputStream(BufferedInputStream(f.inputStream(), 1 shl 16)).use { input ->
            val h = try { header(input) } catch (e: EOFException) { null } ?: return null
            while (true) {
                val t = input.read()
                if (t < 0) break
                val len = try { input.readInt() } catch (e: EOFException) { break }
                if (len < 0 || len > MAX_RECORD) break
                val data = ByteArray(len)
                try { input.readFully(data) } catch (e: EOFException) { break }
                onRecord(t.toByte(), data)
            }
            return h
        }
    }

    /** Number of frames in the recording. */
    fun countFrames(f: File): Int {
        var n = 0
        read(f) { t, _ -> if (t != CONFIG) n++ }
        return n
    }

    /** Length up to the end of the last complete record (0: no valid header). */
    fun validLength(f: File): Long {
        if (!f.isFile) return 0
        val size = f.length()
        DataInputStream(BufferedInputStream(f.inputStream(), 1 shl 16)).use { input ->
            if ((try { header(input) } catch (e: EOFException) { null }) == null) return 0
            var end = HEADER.toLong()
            while (true) {
                val t = input.read()
                if (t < 0) break
                val len = try { input.readInt() } catch (e: EOFException) { break }
                if (len < 0 || len > MAX_RECORD) break
                // (skipping can go past the end of a file: check against its length)
                if (end + 5 + len > size || input.skipBytes(len) < len) break
                end += 5 + len
            }
            return end
        }
    }

    /**
     * Opens the recording for appending: keeps an intact recording (cutting off a broken
     * last record) or starts a new one of [width] x [height]. Returns the writer and the size
     * the frames must have.
     */
    fun openForAppend(f: File, width: Int, height: Int): Pair<Writer, Header> {
        val existing = readHeader(f)
        if (existing != null) {
            val valid = validLength(f)
            if (valid < f.length()) RandomAccessFile(f, "rw").use { it.setLength(valid) }
            return Writer(FileOutputStream(f, true)) to existing
        }
        f.parentFile?.mkdirs()
        val out = FileOutputStream(f, false)
        val head = java.nio.ByteBuffer.allocate(HEADER).put(MAGIC).putInt(width).putInt(height).array()
        out.write(head)
        return Writer(out) to Header(width, height)
    }

    class Writer(private val out: FileOutputStream) : java.io.Closeable {
        fun append(type: Byte, data: ByteArray, off: Int = 0, len: Int = data.size) {
            // one write per record: a crash leaves at most one broken record at the end
            val rec = ByteArray(5 + len)
            rec[0] = type
            rec[1] = (len ushr 24).toByte(); rec[2] = (len ushr 16).toByte(); rec[3] = (len ushr 8).toByte(); rec[4] = len.toByte()
            System.arraycopy(data, off, rec, 5, len)
            out.write(rec)
        }

        override fun close() = out.close()
    }

    /** CONFIG record data: [len][csd-0][len][csd-1]. */
    fun packConfig(csd0: ByteArray, csd1: ByteArray): ByteArray =
        java.nio.ByteBuffer.allocate(8 + csd0.size + csd1.size)
            .putInt(csd0.size).put(csd0).putInt(csd1.size).put(csd1).array()

    fun unpackConfig(data: ByteArray): Pair<ByteArray, ByteArray>? = try {
        val b = java.nio.ByteBuffer.wrap(data)
        val a = ByteArray(b.int).also { b.get(it) }
        val c = ByteArray(b.int).also { b.get(it) }
        a to c
    } catch (e: Exception) {
        null
    }
}

/** Which recorded frames go into a video of limited length. */
object FramePicker {
    /** Indices of [total] frames, at most [max] of them (0: all), evenly spread, first and last kept. */
    fun pick(total: Int, max: Int): IntArray {
        if (total <= 0) return IntArray(0)
        if (max <= 0 || total <= max) return IntArray(total) { it }
        if (max == 1) return intArrayOf(total - 1)
        val span = (total - 1).toLong()
        val steps = (max - 1).toLong()
        return IntArray(max) { i -> ((i * span * 2 + steps) / (steps * 2)).toInt() }
    }
}

/** Size of the timelapse video: the drawing fitted into 1920 x 1080 (or 1080 x 1920), multiples of 16. */
object VideoSize {
    fun fit(docW: Int, docH: Int, supported: (Int, Int) -> Boolean = { _, _ -> true }): Pair<Int, Int> {
        val landscape = docW >= docH
        val boxW = if (landscape) 1920 else 1080
        val boxH = if (landscape) 1080 else 1920
        var f = minOf(boxW.toFloat() / docW, boxH.toFloat() / docH, 1f)
        var result = align(docW * f) to align(docH * f)
        repeat(8) {
            val w = align(docW * f)
            val h = align(docH * f)
            if (supported(w, h)) return w to h
            if (it == 0) result = w to h
            f *= 0.8f
        }
        return result
    }

    private fun align(v: Float) = ((v.toInt() / 16) * 16).coerceAtLeast(64)
}

/** Color conversion for the video encoder. */
object Yuv {
    /**
     * Premultiplied RGBA rows -> I420 (Y plane, then U, then V), BT.709 limited range.
     * Transparent parts are put on white. [w] and [h] must be even.
     */
    fun rgbaToI420(rgba: ByteArray, w: Int, h: Int, out: ByteArray) {
        val ySize = w * h
        val cw = w / 2
        val uOff = ySize
        val vOff = ySize + ySize / 4
        for (cy in 0 until h / 2) {
            for (cx in 0 until cw) {
                var sr = 0
                var sg = 0
                var sb = 0
                for (dy in 0..1) {
                    val y = cy * 2 + dy
                    for (dx in 0..1) {
                        val x = cx * 2 + dx
                        val p = (y * w + x) * 4
                        val a = rgba[p + 3].toInt() and 0xFF
                        val white = 255 - a
                        val r = minOf(255, (rgba[p].toInt() and 0xFF) + white)
                        val g = minOf(255, (rgba[p + 1].toInt() and 0xFF) + white)
                        val b = minOf(255, (rgba[p + 2].toInt() and 0xFF) + white)
                        out[y * w + x] = (((47 * r + 157 * g + 16 * b + 128) shr 8) + 16).toByte()
                        sr += r; sg += g; sb += b
                    }
                }
                val r = sr / 4
                val g = sg / 4
                val b = sb / 4
                val c = cy * cw + cx
                out[uOff + c] = (((-26 * r - 86 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                out[vOff + c] = (((112 * r - 102 * g - 10 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
            }
        }
    }
}
