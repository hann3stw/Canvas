package com.hannes.canvas.engine

/**
 * Flood fill on RGBA pixels (pure, testable).
 *
 * The region is everything connected to the seed whose color differs from the seed color by at
 * most [tolerance] (0..255, per channel incl. alpha). Around it a rim of [expand] px is added:
 * the fill is painted *behind* existing paint there, so it reaches under anti-aliased line edges
 * without covering the lines (no light halo between line and fill).
 */
object FloodFill {
    const val CORE: Byte = 1
    const val RIM: Byte = 2

    /** [mask] covers [rect] (row-major, rect.width per row): 0 outside, [CORE] or [RIM]. */
    class Result(val mask: ByteArray, val rect: IRect)

    fun run(px: ByteArray, w: Int, h: Int, sx: Int, sy: Int, tolerance: Int, expand: Int): Result? {
        if (sx !in 0 until w || sy !in 0 until h) return null
        val s = (sy * w + sx) * 4
        val r0 = px[s].toInt() and 0xFF
        val g0 = px[s + 1].toInt() and 0xFF
        val b0 = px[s + 2].toInt() and 0xFF
        val a0 = px[s + 3].toInt() and 0xFF
        val tol = tolerance.coerceIn(0, 255)
        fun inside(i: Int): Boolean {
            val o = i * 4
            return kotlin.math.abs((px[o].toInt() and 0xFF) - r0) <= tol &&
                kotlin.math.abs((px[o + 1].toInt() and 0xFF) - g0) <= tol &&
                kotlin.math.abs((px[o + 2].toInt() and 0xFF) - b0) <= tol &&
                kotlin.math.abs((px[o + 3].toInt() and 0xFF) - a0) <= tol
        }

        val filled = ByteArray(w * h)
        var stack = IntArray(1024)
        var sp = 0
        fun push(i: Int) {
            if (sp == stack.size) stack = stack.copyOf(stack.size * 2)
            stack[sp++] = i
        }
        var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
        push(sy * w + sx)
        while (sp > 0) {
            val i = stack[--sp]
            if (filled[i] != 0.toByte()) continue
            val y = i / w
            var xl = i % w
            var xr = xl
            val row = y * w
            while (xl > 0 && filled[row + xl - 1] == 0.toByte() && inside(row + xl - 1)) xl--
            while (xr < w - 1 && filled[row + xr + 1] == 0.toByte() && inside(row + xr + 1)) xr++
            for (x in xl..xr) filled[row + x] = 1
            if (xl < minX) minX = xl
            if (xr > maxX) maxX = xr
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            for (ny in intArrayOf(y - 1, y + 1)) {
                if (ny < 0 || ny >= h) continue
                val nrow = ny * w
                var x = xl
                while (x <= xr) {
                    val j = nrow + x
                    if (filled[j] == 0.toByte() && inside(j)) {
                        push(j)
                        // skip the rest of this run, it is filled from the pushed seed
                        while (x <= xr && filled[nrow + x] == 0.toByte() && inside(nrow + x)) x++
                    } else {
                        x++
                    }
                }
            }
        }

        val e = expand.coerceIn(0, 32)
        val rect = IRect(
            (minX - e).coerceAtLeast(0), (minY - e).coerceAtLeast(0),
            (maxX + 1 + e).coerceAtMost(w), (maxY + 1 + e).coerceAtMost(h),
        )
        val rw = rect.width
        val rh = rect.height
        val mask = ByteArray(rw * rh)
        for (y in 0 until rh) {
            val src = (rect.top + y) * w + rect.left
            val dst = y * rw
            for (x in 0 until rw) if (filled[src + x] != 0.toByte()) mask[dst + x] = CORE
        }
        if (e > 0) dilate(mask, rw, rh, e)
        return Result(mask, rect)
    }

    /** Square dilation by [r] px (separable, prefix sums); new pixels become [RIM]. */
    private fun dilate(mask: ByteArray, w: Int, h: Int, r: Int) {
        val tmp = ByteArray(w * h)
        val pre = IntArray(maxOf(w, h) + 1)
        // horizontal
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) pre[x + 1] = pre[x] + if (mask[row + x] == CORE) 1 else 0
            for (x in 0 until w) {
                val a = (x - r).coerceAtLeast(0)
                val b = (x + r + 1).coerceAtMost(w)
                if (pre[b] - pre[a] > 0) tmp[row + x] = 1
            }
        }
        // vertical
        for (x in 0 until w) {
            for (y in 0 until h) pre[y + 1] = pre[y] + tmp[y * w + x]
            for (y in 0 until h) {
                val i = y * w + x
                if (mask[i] == CORE) continue
                val a = (y - r).coerceAtLeast(0)
                val b = (y + r + 1).coerceAtMost(h)
                if (pre[b] - pre[a] > 0) mask[i] = RIM
            }
        }
    }

    /**
     * Applies the fill to premultiplied RGBA [dst] pixels of the mask rect: normal paint in the
     * core, behind existing paint in the rim. With [alphaLock] the layer's alpha stays as it is.
     */
    fun apply(dst: ByteArray, mask: ByteArray, color: Int, alphaLock: Boolean) {
        val cr = (color shr 16) and 0xFF
        val cg = (color shr 8) and 0xFF
        val cb = color and 0xFF
        for (i in mask.indices) {
            val m = mask[i]
            if (m == 0.toByte()) continue
            val o = i * 4
            val da = dst[o + 3].toInt() and 0xFF
            if (m == CORE) {
                if (alphaLock) {
                    dst[o] = (cr * da / 255).toByte()
                    dst[o + 1] = (cg * da / 255).toByte()
                    dst[o + 2] = (cb * da / 255).toByte()
                } else {
                    dst[o] = cr.toByte(); dst[o + 1] = cg.toByte(); dst[o + 2] = cb.toByte(); dst[o + 3] = 0xFF.toByte()
                }
            } else if (!alphaLock && da < 255) {
                val k = 255 - da
                dst[o] = ((dst[o].toInt() and 0xFF) + cr * k / 255).coerceAtMost(255).toByte()
                dst[o + 1] = ((dst[o + 1].toInt() and 0xFF) + cg * k / 255).coerceAtMost(255).toByte()
                dst[o + 2] = ((dst[o + 2].toInt() and 0xFF) + cb * k / 255).coerceAtMost(255).toByte()
                dst[o + 3] = 0xFF.toByte()
            }
        }
    }
}
