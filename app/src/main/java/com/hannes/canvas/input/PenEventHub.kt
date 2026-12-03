package com.hannes.canvas.input

import android.view.KeyEvent
import android.view.MotionEvent

/** Receives every stylus event / key event of the window (fed by the activity). */
class PenEventHub {
    var stylusSink: ((MotionEvent) -> Unit)? = null
    var keySink: ((KeyEvent) -> Unit)? = null
}
