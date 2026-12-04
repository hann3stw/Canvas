package com.hannes.canvas.engine

import kotlin.math.ceil
import kotlin.math.floor

/** How a new shape changes the existing selection. */
enum class SelectOp { NEW, ADD, SUBTRACT }

/**
 * Selection mask math on 8-bit masks (0 = not selected, 255 = selected), row-major, one byte per
 * document pixel. Pure functions, run on the GL thread by the engine and in unit tests.
 */
object SelectionMask {

    /**
     * Anti-aliased coverage of a closed polygon ([pts] = x0, y0, x1, y1, ... in document px,
     * even-odd rule) clipped to w x h. Returns the bounding rect and its coverage (rect.width per
     * row), or null if the polygon covers nothing.
     */
    fun rasterPolygon(pts: FloatArray, w: Int, h: Int): Pair<IRect, ByteArray>? {
        val n = pts.size / 2
        if (n < 3) return null
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = pts[i * 2]; val y = pts[i * 2 + 1]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val rect = IRect(floor(minX).toInt(), floor(minY).toInt(), ceil(maxX).toInt() + 1, ceil(maxY).toInt() + 1)
        rect.clip(w, h)
        if (rect.isEmpty) return null
        val rw = rect.width
        val out = ByteArray(rw * rect.height)
        val cov = FloatArray(rw)
        var xs = FloatArray(16)
        val sub = 4
        val share = 1f / sub
        for (y in rect.top until rect.bottom) {
            java.util.Arrays.fill(cov, 0f)
            var any = false
            for (s in 0 until sub) {
                val sy = y + (s + 0.5f) / sub
                var c = 0
                var j = n - 1
                for (i in 0 until n) {
                    val x0 = pts[j * 2]; val y0 = pts[j * 2 + 1]
                    val x1 = pts[i * 2]; val y1 = pts[i * 2 + 1]
                    if ((y0 <= sy && sy < y1) || (y1 <= sy && sy < y0)) {
                        if (c == xs.size) xs = xs.copyOf(c * 2)
                        xs[c++] = x0 + (sy - y0) * (x1 - x0) / (y1 - y0)
                    }
                    j = i
                }
                if (c < 2) continue
                java.util.Arrays.sort(xs, 0, c)
                var k = 0
                while (k + 1 < c) {
                    val a = (xs[k] - rect.left).coerceIn(0f, rw.toFloat())
                    val b = (xs[k + 1] - rect.left).coerceIn(0f, rw.toFloat())
                    k += 2
                    if (b <= a) continue
                    any = true
                    val ia = a.toInt()
                    val ib = b.toInt()
                    if (ia == ib) {
                        cov[ia.coerceAtMost(rw - 1)] += (b - a) * share
                    } else {
                        cov[ia] += (ia + 1 - a) * share
                        for (x in ia + 1 until ib) cov[x] += share
                        if (ib < rw) cov[ib] += (b - ib) * share
                    }
                }
            }
            if (!any) continue
            val row = (y - rect.top) * rw
            for (x in 0 until rw) {
                val v = (cov[x] * 255f + 0.5f).toInt()
                if (v > 0) out[row + x] = v.coerceAtMost(255).toByte()
            }
        }
        return rect to out
    }

    /** Closed polygon approximating an ellipse inside the box (document px). */
    fun ellipse(x0: Float, y0: Float, x1: Float, y1: Float, segments: Int = 128): FloatArray {
        val cx = (x0 + x1) / 2f; val cy = (y0 + y1) / 2f
        val rx = kotlin.math.abs(x1 - x0) / 2f; val ry = kotlin.math.abs(y1 - y0) / 2f
        return FloatArray(segments * 2).also { p ->
            for (i in 0 until segments) {
                val a = i * 2.0 * Math.PI / segments
                p[i * 2] = cx + rx * kotlin.math.cos(a).toFloat()
                p[i * 2 + 1] = cy + ry * kotlin.math.sin(a).toFloat()
            }
        }
    }

    fun rect(x0: Float, y0: Float, x1: Float, y1: Float) = floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)

    /**
     * Applies [shape] (covering [rect], rect.width per row) to [mask] (w per row). For [SelectOp.NEW]
     * the caller clears the mask first.
     */
    fun combine(mask: ByteArray, w: Int, rect: IRect, shape: ByteArray, op: SelectOp) {
        val rw = rect.width
        for (y in 0 until rect.height) {
            val mrow = (rect.top + y) * w + rect.left
            val srow = y * rw
            for (x in 0 until rw) {
                val s = shape[srow + x].toInt() and 0xFF
                if (s == 0) continue
                val i = mrow + x
                val m = mask[i].toInt() and 0xFF
                mask[i] = when (op) {
                    SelectOp.NEW, SelectOp.ADD -> (m + s - m * s / 255).coerceAtMost(255)
                    SelectOp.SUBTRACT -> m * (255 - s) / 255
                }.toByte()
            }
        }
    }

    /** Bounding rect of all selected pixels, null if nothing is selected. */
    fun bounds(mask: ByteArray, w: Int, h: Int): IRect? {
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            var first = -1
            var last = -1
            for (x in 0 until w) if (mask[row + x] != 0.toByte()) { first = x; break }
            if (first < 0) continue
            for (x in w - 1 downTo first) if (mask[row + x] != 0.toByte()) { last = x; break }
            if (first < minX) minX = first
            if (last > maxX) maxX = last
            if (y < minY) minY = y
            maxY = y
        }
        return if (maxX < 0) null else IRect(minX, minY, maxX + 1, maxY + 1)
    }

    /**
     * After the mask was resampled (transform), its edge pixels are only partly selected while
     * the moved content there is fully the selected content; lifting it again would leave a
     * faint copy behind. Partly selected pixels take the highest value around them (3 x 3);
     * unselected pixels stay unselected, so the area does not grow.
     */
    fun solidifyEdges(mask: ByteArray, w: Int, h: Int) {
        val b = bounds(mask, w, h) ?: return
        val src = mask.copyOf()
        for (y in b.top until b.bottom) {
            val row = y * w
            for (x in b.left until b.right) {
                val v = src[row + x].toInt() and 0xFF
                if (v == 0 || v == 255) continue
                var m = v
                for (ny in maxOf(0, y - 1)..minOf(h - 1, y + 1)) for (nx in maxOf(0, x - 1)..minOf(w - 1, x + 1)) {
                    val n = src[ny * w + nx].toInt() and 0xFF
                    if (n > m) m = n
                }
                mask[row + x] = m.toByte()
            }
        }
    }

    fun invert(mask: ByteArray) {
        for (i in mask.indices) mask[i] = (255 - (mask[i].toInt() and 0xFF)).toByte()
    }

    /** Moves the mask by whole pixels; what moves out is lost, what moves in is unselected. */
    fun shift(mask: ByteArray, w: Int, h: Int, dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        val src = mask.copyOf()
        java.util.Arrays.fill(mask, 0)
        for (y in 0 until h) {
            val sy = y - dy
            if (sy !in 0 until h) continue
            val x0 = maxOf(0, dx)
            val x1 = minOf(w, w + dx)
            if (x1 <= x0) continue
            System.arraycopy(src, sy * w + x0 - dx, mask, y * w + x0, x1 - x0)
        }
    }

    /**
     * Soft edge: three box blurs (close to a gaussian) of [radius] px total, limited to [area]
     * (which should include the selection bounds plus the radius).
     */
    fun feather(mask: ByteArray, w: Int, h: Int, area: IRect, radius: Int) {
        if (radius <= 0) return
        val r = area.copy(); r.clip(w, h)
        if (r.isEmpty) return
        val pass = maxOf(1, (radius + 1) / 2)
        repeat(3) {
            boxRows(mask, w, r, pass)
            boxCols(mask, w, r, pass)
        }
    }

    private fun boxRows(m: ByteArray, w: Int, r: IRect, rad: Int) {
        val rw = r.width
        val pre = IntArray(rw + 1)
        val div = 2 * rad + 1
        for (y in r.top until r.bottom) {
            val row = y * w + r.left
            for (x in 0 until rw) pre[x + 1] = pre[x] + (m[row + x].toInt() and 0xFF)
            for (x in 0 until rw) {
                val a = (x - rad).coerceAtLeast(0)
                val b = (x + rad + 1).coerceAtMost(rw)
                // outside the area counts as unselected
                m[row + x] = ((pre[b] - pre[a] + div / 2) / div).toByte()
            }
        }
    }

    private fun boxCols(m: ByteArray, w: Int, r: IRect, rad: Int) {
        val rh = r.height
        val pre = IntArray(rh + 1)
        val div = 2 * rad + 1
        for (x in r.left until r.right) {
            for (y in 0 until rh) pre[y + 1] = pre[y] + (m[(r.top + y) * w + x].toInt() and 0xFF)
            for (y in 0 until rh) {
                val a = (y - rad).coerceAtLeast(0)
                val b = (y + rad + 1).coerceAtMost(rh)
                m[(r.top + y) * w + x] = ((pre[b] - pre[a] + div / 2) / div).toByte()
            }
        }
    }

    /**
     * Weights a pixel edit by the selection: dst = before + (after - before) * sel, over [rect]
     * (premultiplied RGBA, rect.width per row; the mask has w per row).
     */
    fun limit(before: ByteArray, after: ByteArray, mask: ByteArray, w: Int, rect: IRect) {
        val rw = rect.width
        for (y in 0 until rect.height) {
            val mrow = (rect.top + y) * w + rect.left
            for (x in 0 until rw) {
                val s = mask[mrow + x].toInt() and 0xFF
                if (s == 255) continue
                val o = (y * rw + x) * 4
                for (c in 0 until 4) {
                    val b = before[o + c].toInt() and 0xFF
                    val a = after[o + c].toInt() and 0xFF
                    after[o + c] = (b + (a - b) * s / 255).toByte()
                }
            }
        }
    }
}
