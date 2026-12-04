package com.hannes.canvas.engine

/**
 * Flood fill on RGBA pixels (pure, testable).
 *
* The region is everything connected to the seed whose color differs from the seed color by at
 * most [tolerance] (0..255, per channel incl. alpha). Pixels outside that are barriers (lines).
 *
 * Gap closing: the barriers are first grown by [gap] px, so the fill cannot slip through the
 * small holes of grainy pencil / chalk lines or tiny gaps in a sketch. The region found that way
 * is grown back by [gap] px afterwards, plus a rim of [expand] px; the fill is painted *behind*
 * existing paint there, so it reaches under anti-aliased line edges without covering the lines.
 * With [rimIntoBarrier] false (magic wand) the rim never reaches into the barrier pixels.
 */
object FloodFill {
    const val CORE: Byte = 1
    const val RIM: Byte = 2
    private const val FRINGE = 8

    /** [mask] covers [rect] (row-major, rect.width per row): 0 outside, [CORE] or [RIM]. */
    class Result(val mask: ByteArray, val rect: IRect)

    fun run(
        px: ByteArray, w: Int, h: Int, sx: Int, sy: Int,
        tolerance: Int, expand: Int, gap: Int = 0, rimIntoBarrier: Boolean = true,
        emptyColor: Int = 0,
    ): Result? {
        if (sx !in 0 until w || sy !in 0 until h) return null
        val s = (sy * w + sx) * 4
        val r0 = px[s].toInt() and 0xFF
        val g0 = px[s + 1].toInt() and 0xFF
        val b0 = px[s + 2].toInt() and 0xFF
        val a0 = px[s + 3].toInt() and 0xFF
        val tol = tolerance.coerceIn(0, 255)
        val n = w * h
        val barrier = ByteArray(n)
        // wand on an empty spot: everything with paint in it, however faint, is the other side,
        // so "tap the empty area + invert" really gets the whole stroke incl. its soft edge
        // ([emptyColor] = ARGB of the bare canvas in [px]: transparent, or the background color)
        fun near(v: Int, c: Int) = kotlin.math.abs(v - c) <= 2
        val er = (emptyColor shr 16) and 0xFF
        val eg = (emptyColor shr 8) and 0xFF
        val eb = emptyColor and 0xFF
        val ea = (emptyColor ushr 24) and 0xFF
        val emptySeed = !rimIntoBarrier && near(a0, ea) && (a0 == 0 || near(r0, er) && near(g0, eg) && near(b0, eb))
        for (i in 0 until n) {
            val o = i * 4
            if (emptySeed && (!near(px[o + 3].toInt() and 0xFF, a0) || a0 != 0 && (
                    !near(px[o].toInt() and 0xFF, r0) || !near(px[o + 1].toInt() and 0xFF, g0) ||
                        !near(px[o + 2].toInt() and 0xFF, b0)))
            ) {
                barrier[i] = 1
            } else if (kotlin.math.abs((px[o].toInt() and 0xFF) - r0) > tol ||
                kotlin.math.abs((px[o + 1].toInt() and 0xFF) - g0) > tol ||
                kotlin.math.abs((px[o + 2].toInt() and 0xFF) - b0) > tol ||
                kotlin.math.abs((px[o + 3].toInt() and 0xFF) - a0) > tol
            ) barrier[i] = 1
        }

        // close gaps; when the seed sits in a spot narrower than the gap, close less
        var g = gap.coerceIn(0, 32)
        var blocked = barrier
        while (g > 0) {
            blocked = grow(barrier, w, h, g)
            if (blocked[sy * w + sx] == 0.toByte()) break
            g /= 2
        }
        if (g == 0) blocked = barrier

        val filled = ByteArray(n)
        var stack = IntArray(1024)
        var sp = 0
        fun push(i: Int) {
            if (sp == stack.size) stack = stack.copyOf(stack.size * 2)
            stack[sp++] = i
        }
        fun open(i: Int) = filled[i] == 0.toByte() && blocked[i] == 0.toByte()
        var minX = sx; var maxX = sx; var minY = sy; var maxY = sy
        push(sy * w + sx)
        while (sp > 0) {
            val i = stack[--sp]
            if (filled[i] != 0.toByte()) continue
            val y = i / w
            var xl = i % w
            var xr = xl
            val row = y * w
            while (xl > 0 && open(row + xl - 1)) xl--
            while (xr < w - 1 && open(row + xr + 1)) xr++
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
                    if (open(nrow + x)) {
                        push(nrow + x)
                        // skip the rest of this run, it is filled from the pushed seed
                        while (x <= xr && open(nrow + x)) x++
                    } else {
                        x++
                    }
                }
            }
        }

        val e0 = g + expand.coerceIn(0, 32)
        // the wand also follows the soft edge of a stroke (see fadedSeed) up to FRINGE px
        val e = if (rimIntoBarrier) e0 else e0 + FRINGE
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
        if (rimIntoBarrier) {
            if (e > 0) dilate(mask, rw, rh, e)
        } else {
            if (e0 > 0) growThrough(mask, rw, rh, e0) { x, y -> barrier[(rect.top + y) * w + rect.left + x] == 0.toByte() }
            growThrough(mask, rw, rh, FRINGE) { x, y -> fadedSeed(px, (rect.top + y) * w + rect.left + x, r0, g0, b0, a0, tol) }
        }
        return Result(mask, rect)
    }

    /**
     * The anti-aliased edge of an area of the seed color: the same color, only more transparent.
     * The wand takes these along, so moving a selected stroke leaves no faint outline behind.
     * (When the seed is transparent nothing is more transparent, so lines are never taken.)
     */
    private fun fadedSeed(px: ByteArray, i: Int, r0: Int, g0: Int, b0: Int, a0: Int, tol: Int): Boolean {
        val o = i * 4
        val a = px[o + 3].toInt() and 0xFF
        if (a == 0 || a >= a0) return false
        if (a < 24) return true // too faint for its color to say anything
        val t = maxOf(tol, 48)
        // premultiplied: compare the color scaled to the seed's alpha
        fun ch(k: Int, c0: Int) = kotlin.math.abs((px[o + k].toInt() and 0xFF) * a0 / a - c0) <= t
        return ch(0, r0) && ch(1, g0) && ch(2, b0)
    }

    /** Binary square dilation of [src] (0/1) by [r] px into a new array. */
    private fun grow(src: ByteArray, w: Int, h: Int, r: Int): ByteArray {
        val tmp = ByteArray(w * h)
        val out = ByteArray(w * h)
        val pre = IntArray(maxOf(w, h) + 1)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) pre[x + 1] = pre[x] + src[row + x]
            for (x in 0 until w) {
                if (pre[(x + r + 1).coerceAtMost(w)] - pre[(x - r).coerceAtLeast(0)] > 0) tmp[row + x] = 1
            }
        }
        for (x in 0 until w) {
            for (y in 0 until h) pre[y + 1] = pre[y] + tmp[y * w + x]
            for (y in 0 until h) {
                if (pre[(y + r + 1).coerceAtMost(h)] - pre[(y - r).coerceAtLeast(0)] > 0) out[y * w + x] = 1
            }
        }
        return out
    }

    /**
     * Grows the selected area by up to [r] steps (8-neighbourhood) through pixels where [open] is true
     * only, so the rim never crosses a line; new pixels become [RIM].
     */
    private inline fun growThrough(mask: ByteArray, w: Int, h: Int, r: Int, open: (Int, Int) -> Boolean) {
        var front = IntArray(256)
        var fn = 0
        for (i in mask.indices) {
            if (mask[i] == 0.toByte()) continue
            val x = i % w; val y = i / w
            var edge = false
            for (ny in y - 1..y + 1) for (nx in x - 1..x + 1) {
                if (nx in 0 until w && ny in 0 until h && mask[ny * w + nx] == 0.toByte()) edge = true
            }
            if (edge) {
                if (fn == front.size) front = front.copyOf(fn * 2)
                front[fn++] = i
            }
        }
        var next = IntArray(256)
        repeat(r) {
            var nn = 0
            for (k in 0 until fn) {
                val i = front[k]
                val x = i % w; val y = i / w
                for (ny in y - 1..y + 1) for (nx in x - 1..x + 1) {
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val j = ny * w + nx
                    if (mask[j] != 0.toByte() || !open(nx, ny)) continue
                    mask[j] = RIM
                    if (nn == next.size) next = next.copyOf(nn * 2)
                    next[nn++] = j
                }
            }
            val t = front; front = next; next = t
            fn = nn
            if (fn == 0) return
        }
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
