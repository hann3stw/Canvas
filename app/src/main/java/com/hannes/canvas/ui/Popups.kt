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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.BrushPresets
import com.hannes.canvas.ui.theme.CanvasColors
import kotlin.math.roundToInt

@Composable
private fun PanelPopup(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val dy = with(LocalDensity.current) { 52.dp.roundToPx() }
    Popup(
        alignment = Alignment.TopEnd,
        offset = IntOffset(0, dy),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            color = CanvasColors.Panel,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, CanvasColors.PanelBorder),
            shadowElevation = 8.dp,
        ) { content() }
    }
}

@Composable
fun brushName(b: Brush): String = b.nameRes?.let { stringResource(it) } ?: b.name

@Composable
fun BrushPopup(controller: CanvasController, onDismiss: () -> Unit) {
    val tool by controller.tool.collectAsState()
    val brush by controller.brush.collectAsState()
    val eraser by controller.eraserBrush.collectAsState()
    val smoothingOverride by controller.smoothingOverride.collectAsState()
    val current = if (tool == Tool.ERASER) eraser else brush
    val list = if (tool == Tool.ERASER) BrushPresets.eraserBrushes else BrushPresets.paintBrushes
    PanelPopup(onDismiss) {
        Column(Modifier.width(280.dp).padding(12.dp)) {
            Text(
                stringResource(if (tool == Tool.ERASER) R.string.eraser_library else R.string.brush_library),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            for (b in list) {
                val selected = b.id == current.id
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) CanvasColors.Accent.copy(alpha = 0.25f) else Color.Transparent)
                        .clickable { controller.selectBrush(b) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(brushName(b), color = MaterialTheme.colorScheme.onSurface)
                }
            }
            Spacer(Modifier.height(10.dp))
            val sm = smoothingOverride ?: current.smoothing
            Text(
                stringResource(R.string.smoothing_value, (sm * 100).roundToInt()),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(value = sm, onValueChange = { controller.setSmoothing(it) })
        }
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
