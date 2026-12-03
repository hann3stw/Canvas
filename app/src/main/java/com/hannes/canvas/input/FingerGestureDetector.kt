package com.hannes.canvas.input

import android.view.MotionEvent
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Finger navigation: two fingers pan/zoom/rotate, optional one-finger pan,
 * two-finger tap and three-finger tap. Fingers never draw.
 */
class FingerGestureDetector(
    private val touchSlop: Float,
    private val listener: Listener,
) {
    interface Listener {
        fun onTransform(panX: Float, panY: Float, scale: Float, rotationDeg: Float, focusX: Float, focusY: Float)
        fun onTransformEnd()
        fun onTwoFingerTap()
        fun onThreeFingerTap()
        fun oneFingerPanEnabled(): Boolean
        fun tapGesturesEnabled(): Boolean
    }

    private class P(var id: Int, var sx: Float, var sy: Float, var x: Float, var y: Float)

    private val pointers = ArrayList<P>()
    private var downTime = 0L
    private var maxPointers = 0
    private var tapCandidate = false
    private var transforming = false
    private var tainted = false
    private var rotationAccum = 0f
    private var rotationActive = false

    // previous frame values for incremental transform
    private var lastCx = 0f
    private var lastCy = 0f
    private var lastDist = 0f
    private var lastAngle = 0f
    private var lastCount = 0

    /** Mark the current finger sequence as invalid (e.g. stylus became active). */
    fun taint() {
        tainted = true
        if (transforming) {
            transforming = false
            listener.onTransformEnd()
        }
        tapCandidate = false
    }

    val isActive: Boolean get() = pointers.isNotEmpty()

    fun onTouchEvent(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointers.clear()
                tainted = false
                downTime = e.eventTime
                maxPointers = 0
                tapCandidate = true
                transforming = false
                rotationAccum = 0f
                rotationActive = false
                addPointer(e, e.actionIndex)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                addPointer(e, e.actionIndex)
                resetBaseline()
            }
            MotionEvent.ACTION_MOVE -> {
                for (p in pointers) {
                    val i = e.findPointerIndex(p.id)
                    if (i >= 0) {
                        p.x = e.getX(i); p.y = e.getY(i)
                    }
                }
                if (tainted) return
                if (tapCandidate && pointers.any { hypot(it.x - it.sx, it.y - it.sy) > touchSlop * 1.5f }) {
                    tapCandidate = false
                }
                if (!tapCandidate || e.eventTime - downTime > TAP_TIMEOUT) {
                    tapCandidate = false
                    val n = pointers.size
                    if (n >= 2 || (n == 1 && listener.oneFingerPanEnabled() && movedBeyondSlop())) {
                        if (!transforming) {
                            transforming = true
                            resetBaseline()
                        }
                        applyTransform()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (e.flags and MotionEvent.FLAG_CANCELED != 0) taint()
                removePointer(e.getPointerId(e.actionIndex))
                resetBaseline()
            }
            MotionEvent.ACTION_UP -> {
                if (e.flags and MotionEvent.FLAG_CANCELED != 0) taint()
                val duration = e.eventTime - downTime
                if (!tainted && tapCandidate && duration < TAP_TIMEOUT && listener.tapGesturesEnabled()) {
                    when (maxPointers) {
                        2 -> listener.onTwoFingerTap()
                        3 -> listener.onThreeFingerTap()
                    }
                }
                finish()
            }
            MotionEvent.ACTION_CANCEL -> finish()
        }
    }

    private fun finish() {
        if (transforming) listener.onTransformEnd()
        transforming = false
        pointers.clear()
        tapCandidate = false
    }

    private fun movedBeyondSlop(): Boolean =
        pointers.firstOrNull()?.let { hypot(it.x - it.sx, it.y - it.sy) > touchSlop } ?: false

    private fun addPointer(e: MotionEvent, index: Int) {
        if (e.getToolType(index) == TOOL_TYPE_PALM) {
            taint()
            return
        }
        val x = e.getX(index)
        val y = e.getY(index)
        pointers.add(P(e.getPointerId(index), x, y, x, y))
        maxPointers = maxOf(maxPointers, pointers.size)
        if (pointers.size > 3) tapCandidate = false
    }

    private fun removePointer(id: Int) {
        pointers.removeAll { it.id == id }
    }

    private fun currentMetrics(): FloatArray {
        val n = pointers.size.coerceAtMost(2)
        if (n == 0) return floatArrayOf(0f, 0f, 0f, 0f)
        if (n == 1) return floatArrayOf(pointers[0].x, pointers[0].y, 0f, 0f)
        val a = pointers[0]
        val b = pointers[1]
        val cx = (a.x + b.x) / 2
        val cy = (a.y + b.y) / 2
        val d = hypot(b.x - a.x, b.y - a.y)
        val ang = Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat()
        return floatArrayOf(cx, cy, d, ang)
    }

    private fun resetBaseline() {
        val m = currentMetrics()
        lastCx = m[0]; lastCy = m[1]; lastDist = m[2]; lastAngle = m[3]
        lastCount = pointers.size.coerceAtMost(2)
    }

    private fun applyTransform() {
        val n = pointers.size.coerceAtMost(2)
        if (n != lastCount) {
            resetBaseline(); return
        }
        val m = currentMetrics()
        val dx = m[0] - lastCx
        val dy = m[1] - lastCy
        var scale = 1f
        var rot = 0f
        if (n == 2 && lastDist > 1f && m[2] > 1f) {
            scale = m[2] / lastDist
            var da = m[3] - lastAngle
            if (da > 180) da -= 360
            if (da < -180) da += 360
            if (rotationActive) {
                rot = da
            } else {
                rotationAccum += da
                if (kotlin.math.abs(rotationAccum) > ROTATION_DEAD_ZONE) {
                    rotationActive = true
                    rot = rotationAccum
                }
            }
        }
        lastCx = m[0]; lastCy = m[1]; lastDist = m[2]; lastAngle = m[3]
        listener.onTransform(dx, dy, scale, rot, m[0], m[1])
    }

    companion object {
        const val TAP_TIMEOUT = 280L
        /** MotionEvent.TOOL_TYPE_PALM (hidden in the public SDK). */
        const val TOOL_TYPE_PALM = 5
        const val ROTATION_DEAD_ZONE = 8f
    }
}
