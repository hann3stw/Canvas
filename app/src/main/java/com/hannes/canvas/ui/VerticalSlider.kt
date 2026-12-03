package com.hannes.canvas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hannes.canvas.ui.theme.CanvasColors

/** Thin vertical slider (0 at the bottom, 1 at the top), Procreate style. */
@Composable
fun VerticalSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 30.dp,
    height: Dp = 170.dp,
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit = {},
) {
    val current by rememberUpdatedState(value)
    val onChange by rememberUpdatedState(onValueChange)
    Canvas(
        modifier
            .size(width, height)
            .pointerInput(Unit) {
                var v = 0f
                detectVerticalDragGestures(
                    onDragStart = { v = current; onDragStart() },
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragEnd,
                ) { change, dy ->
                    change.consume()
                    // Relative drag: fine control independent of where the finger lands.
                    v = (v - dy / size.height).coerceIn(0f, 1f)
                    onChange(v)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { o -> onChange((1f - o.y / size.height).coerceIn(0f, 1f)) }
            }
    ) {
        val trackW = 6.dp.toPx()
        val x = (size.width - trackW) / 2
        drawRoundRect(
            CanvasColors.Track, Offset(x, 0f), Size(trackW, size.height), CornerRadius(trackW / 2)
        )
        val filled = size.height * value
        drawRoundRect(
            Color(0xFFBFBFC4), Offset(x, size.height - filled), Size(trackW, filled), CornerRadius(trackW / 2)
        )
        val thumbH = 10.dp.toPx()
        val ty = (size.height - filled - thumbH / 2).coerceIn(0f, size.height - thumbH)
        drawRoundRect(
            Color.White, Offset(2.dp.toPx(), ty), Size(size.width - 4.dp.toPx(), thumbH), CornerRadius(thumbH / 2)
        )
    }
}
