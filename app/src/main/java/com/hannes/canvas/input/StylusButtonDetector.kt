package com.hannes.canvas.input

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent

/**
 * Turns raw S Pen side-button state changes into gestures:
 *  - HOLD: the button is held while the pen touches the screen
 *  - 1x / 2x / 3x click: short presses (pen hovering or touching) within the click window
 *
 * All calls must happen on the main thread.
 */
class StylusButtonDetector(
    private val listener: Listener,
    var clickWindowMs: () -> Long = { 350L },
    var maxClickPressMs: () -> Long = { 450L },
    /** Highest click count that has an action bound; lower counts fire without waiting. */
    var highestBoundClick: () -> Int = { 3 },
) {
    interface Listener {
        fun onClicks(count: Int)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pressed = false
    private var pressTime = 0L
    private var usedForHold = false
    private var clickCount = 0
    private val fireRunnable = Runnable { fire() }

    val isPressed: Boolean get() = pressed

    /** Feed every stylus event (touch, hover, generic). Detects button edges from buttonState. */
    fun onStylusEvent(event: MotionEvent, touching: Boolean) {
        val down = isButtonDown(event)
        if (down && !pressed) onButtonDown(event.eventTime, touching)
        else if (!down && pressed) onButtonUp(event.eventTime)
    }

    private fun onButtonDown(time: Long, touching: Boolean) {
        pressed = true
        pressTime = time
        usedForHold = touching
        handler.removeCallbacks(fireRunnable)
    }

    private fun onButtonUp(time: Long) {
        pressed = false
        if (usedForHold) {
            usedForHold = false
            return
        }
        if (time - pressTime <= maxClickPressMs()) {
            clickCount++
            if (clickCount >= highestBoundClick().coerceIn(1, 3)) {
                fire()
            } else {
                handler.removeCallbacks(fireRunnable)
                handler.postDelayed(fireRunnable, clickWindowMs())
            }
        } else {
            // Long press without drawing: not a click, discard pending clicks.
            clickCount = 0
        }
    }

    /**
     * Called when the pen touches the screen. Returns true if this stroke is a HOLD gesture.
     * Any pending clicks are dispatched immediately so a click followed by drawing works.
     */
    fun onPenDown(event: MotionEvent): Boolean {
        val down = isButtonDown(event)
        if (down) {
            if (!pressed) {
                pressed = true
                pressTime = event.eventTime
            }
            usedForHold = true
            handler.removeCallbacks(fireRunnable)
            clickCount = 0
            return true
        }
        if (clickCount > 0) fire()
        return false
    }

    private fun fire() {
        handler.removeCallbacks(fireRunnable)
        val c = clickCount.coerceAtMost(3)
        clickCount = 0
        if (c > 0) listener.onClicks(c)
    }

    fun reset() {
        handler.removeCallbacks(fireRunnable)
        pressed = false
        usedForHold = false
        clickCount = 0
    }

    companion object {
        /** Samsung legacy S Pen actions sent while the side button is held. */
        const val SAMSUNG_PEN_DOWN = 211
        const val SAMSUNG_PEN_UP = 212
        const val SAMSUNG_PEN_MOVE = 213

        fun isButtonDown(event: MotionEvent): Boolean {
            val bs = event.buttonState
            if (bs and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0) {
                return true
            }
            val a = event.actionMasked
            return a == SAMSUNG_PEN_DOWN || a == SAMSUNG_PEN_MOVE
        }

        fun isStylus(event: MotionEvent, index: Int = event.actionIndex): Boolean {
            val t = event.getToolType(index)
            return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
        }
    }
}
