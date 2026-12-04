package com.hannes.canvas.ui

import android.graphics.Color as AColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.hannes.canvas.R
import com.hannes.canvas.ui.theme.CanvasColors

@Composable
internal fun PanelPopup(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val dy = with(LocalDensity.current) { 52.dp.roundToPx() }
    Popup(
        alignment = Alignment.TopEnd,
        offset = IntOffset(0, dy),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            color = CanvasColors.Panel,
            // light text and icons on the dark panel (a Popup does not inherit the screen's content color)
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, CanvasColors.PanelBorder),
            shadowElevation = 8.dp,
        ) { content() }
    }
}

private fun hsv(h: Float, s: Float, v: Float) = AColor.HSVToColor(floatArrayOf(h, s, v))

private val paletteRows: List<List<Int>> = buildList {
    add(listOf(0xFFFFFFFF, 0xFFD9D9D9, 0xFFAFAFAF, 0xFF808080, 0xFF555555, 0xFF2B2B2B, 0xFF141418, 0xFF000000).map { it.toInt() })
    val hues = listOf(0f, 20f, 40f, 55f, 90f, 140f, 175f, 200f, 220f, 260f, 290f, 330f)
    for ((s, v) in listOf(0.35f to 1f, 0.7f to 0.95f, 0.95f to 0.85f, 0.9f to 0.55f)) {
        add(hues.map { hsv(it, s, v) })
    }
}

@Composable
private fun Swatch(c: Int, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(Color(c))
            .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Color(0x55FFFFFF), CircleShape)
            .clickable(onClick = onClick)
    )
}

@Composable
fun ColorPopup(controller: CanvasController, onDismiss: () -> Unit) {
    val color by controller.color.collectAsState()
    val recent by controller.recentColors.collectAsState()
    PanelPopup(onDismiss) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.colors),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            for (row in paletteRows) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in row) Swatch(c, c == color) { controller.setColor(c) }
                }
            }
            if (recent.isNotEmpty()) {
                Text(
                    stringResource(R.string.recent_colors),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in recent) Swatch(c, c == color) { controller.setColor(c) }
                }
            }
        }
    }
}
