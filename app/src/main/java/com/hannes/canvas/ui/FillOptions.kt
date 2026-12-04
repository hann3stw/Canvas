package com.hannes.canvas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import kotlin.math.roundToInt

/** Settings of the fill tool (also used by dragging the color onto the canvas). */
@Composable
fun FillOptionsPopup(controller: CanvasController, onDismiss: () -> Unit) {
    var tol by remember { mutableFloatStateOf(controller.fillTolerance) }
    var expand by remember { mutableFloatStateOf(controller.fillExpand.toFloat()) }
    var gap by remember { mutableFloatStateOf(controller.fillGap.toFloat()) }
    var all by remember { mutableStateOf(controller.fillAllLayers) }
    PanelPopup(onDismiss) {
        Column(Modifier.width(340.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.tool_fill), fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.fill_tolerance, (tol * 100).roundToInt()), fontSize = 14.sp)
            Slider(value = tol, onValueChange = { tol = it; controller.fillTolerance = it })
            Text(stringResource(R.string.fill_tolerance_desc), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.fill_gap, gap.roundToInt()), fontSize = 14.sp)
            Slider(
                value = gap,
                onValueChange = { gap = it; controller.fillGap = it.roundToInt() },
                valueRange = 0f..16f,
                steps = 15,
            )
            Text(stringResource(R.string.fill_gap_desc), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.fill_expand, expand.roundToInt()), fontSize = 14.sp)
            Slider(
                value = expand,
                onValueChange = { expand = it; controller.fillExpand = it.roundToInt() },
                valueRange = 0f..10f,
                steps = 9,
            )
            Text(stringResource(R.string.fill_expand_desc), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.fill_reference), fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = all, onClick = { all = true; controller.fillAllLayers = true }, label = { Text(stringResource(R.string.fill_ref_all)) })
                FilterChip(selected = !all, onClick = { all = false; controller.fillAllLayers = false }, label = { Text(stringResource(R.string.fill_ref_layer)) })
            }
            Text(stringResource(R.string.fill_hint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
