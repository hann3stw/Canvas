package com.hannes.canvas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.hannes.canvas.input.PressureCurve
import com.hannes.canvas.ui.theme.CanvasColors
import kotlin.math.hypot

/** Square graph with two draggable Bezier control points (x = pen pressure, y = output). */
@Composable
fun PressureCurveEditor(curve: PressureCurve, onChange: (PressureCurve) -> Unit, modifier: Modifier = Modifier) {
    val cur by rememberUpdatedState(curve)
    val change by rememberUpdatedState(onChange)
    var dragging by remember { mutableIntStateOf(-1) }
    Canvas(
        modifier
            .size(240.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { o ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val p1 = Offset(cur.x1 * w, (1 - cur.y1) * h)
                        val p2 = Offset(cur.x2 * w, (1 - cur.y2) * h)
                        val d1 = hypot(o.x - p1.x, o.y - p1.y)
                        val d2 = hypot(o.x - p2.x, o.y - p2.y)
                        dragging = if (d1 <= d2) 1 else 2
                    },
                    onDragEnd = { dragging = -1 },
                    onDragCancel = { dragging = -1 },
                ) { c, _ ->
                    c.consume()
                    val x = (c.position.x / size.width).coerceIn(0f, 1f)
                    val y = (1 - c.position.y / size.height).coerceIn(0f, 1f)
                    change(if (dragging == 1) cur.copy(x1 = x, y1 = y) else cur.copy(x2 = x, y2 = y))
                }
            }
    ) {
        val w = size.width
        val h = size.height
        drawRect(Color(0xFF1A1A1C))
        for (i in 1..3) {
            val f = i / 4f
            drawLine(Color(0x22FFFFFF), Offset(w * f, 0f), Offset(w * f, h))
            drawLine(Color(0x22FFFFFF), Offset(0f, h * f), Offset(w, h * f))
        }
        drawLine(Color(0x33FFFFFF), Offset(0f, h), Offset(w, 0f))
        val path = Path()
        for (i in 0..64) {
            val x = i / 64f
            val y = curve.evaluate(x)
            if (i == 0) path.moveTo(0f, h - y * h) else path.lineTo(x * w, h - y * h)
        }
        drawPath(path, CanvasColors.Accent, style = Stroke(3.dp.toPx()))
        val p1 = Offset(curve.x1 * w, (1 - curve.y1) * h)
        val p2 = Offset(curve.x2 * w, (1 - curve.y2) * h)
        drawLine(Color(0x88FFFFFF), Offset(0f, h), p1)
        drawLine(Color(0x88FFFFFF), Offset(w, 0f), p2)
        drawCircle(Color.White, 9.dp.toPx(), p1)
        drawCircle(Color.White, 9.dp.toPx(), p2)
    }
}
