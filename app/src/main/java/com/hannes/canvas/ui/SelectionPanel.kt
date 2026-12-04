package com.hannes.canvas.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.hannes.canvas.R
import com.hannes.canvas.engine.SelectOp
import com.hannes.canvas.ui.theme.CanvasColors
import kotlin.math.roundToInt

private fun shapeIcon(s: SelectShape): ImageVector = when (s) {
    SelectShape.LASSO -> Icons.Filled.Gesture
    SelectShape.RECT -> Icons.Filled.CropSquare
    SelectShape.ELLIPSE -> Icons.Filled.RadioButtonUnchecked
    SelectShape.WAND -> Icons.Filled.AutoFixHigh
    SelectShape.PAINT -> Icons.Filled.Brush
    SelectShape.MOVE -> Icons.Filled.OpenWith
}

private fun shapeLabel(s: SelectShape) = when (s) {
    SelectShape.LASSO -> R.string.select_lasso
    SelectShape.RECT -> R.string.select_rect
    SelectShape.ELLIPSE -> R.string.select_ellipse
    SelectShape.WAND -> R.string.select_wand
    SelectShape.PAINT -> R.string.select_paint
    SelectShape.MOVE -> R.string.select_move
}

private fun shapeHint(s: SelectShape) = when (s) {
    SelectShape.LASSO -> R.string.select_hint_lasso
    SelectShape.RECT, SelectShape.ELLIPSE -> R.string.select_hint_rect
    SelectShape.WAND -> R.string.select_hint_wand
    SelectShape.PAINT -> R.string.select_hint_paint
    SelectShape.MOVE -> R.string.select_hint_move
}

/** Options of the selection tool: kind, mode, magic wand settings and whole-selection actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SelectionPopup(controller: CanvasController, onDismiss: () -> Unit) {
    val shape by controller.selectShape.collectAsState()
    val op by controller.selectOp.collectAsState()
    val has by controller.hasSelection.collectAsState()
    var tol by remember { mutableFloatStateOf(controller.fillTolerance) }
    var gap by remember { mutableFloatStateOf(controller.fillGap.toFloat()) }
    var all by remember { mutableStateOf(controller.fillAllLayers) }
    PanelPopup(onDismiss) {
        Column(Modifier.width(380.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.tool_select), fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (s in SelectShape.entries) {
                    FilterChip(
                        selected = s == shape,
                        onClick = { controller.setSelectShape(s) },
                        label = { Text(stringResource(shapeLabel(s))) },
                        leadingIcon = { Icon(shapeIcon(s), null, Modifier.size(18.dp)) },
                    )
                }
            }
            if (shape != SelectShape.MOVE) {
                Text(stringResource(R.string.select_mode), fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val ops = listOf(
                        SelectOp.NEW to R.string.select_op_new,
                        SelectOp.ADD to R.string.select_op_add,
                        SelectOp.SUBTRACT to R.string.select_op_subtract,
                    )
                    for ((o, label) in ops) {
                        FilterChip(selected = o == op, onClick = { controller.setSelectOp(o) }, label = { Text(stringResource(label)) })
                    }
                }
            }
            Text(stringResource(shapeHint(shape)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (shape == SelectShape.WAND) {
                Text(stringResource(R.string.fill_tolerance, (tol * 100).roundToInt()), fontSize = 14.sp)
                Slider(value = tol, onValueChange = { tol = it; controller.fillTolerance = it })
                Text(stringResource(R.string.fill_gap, gap.roundToInt()), fontSize = 14.sp)
                Slider(
                    value = gap,
                    onValueChange = { gap = it; controller.fillGap = it.roundToInt() },
                    valueRange = 0f..16f,
                    steps = 15,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = all, onClick = { all = true; controller.fillAllLayers = true }, label = { Text(stringResource(R.string.fill_ref_all)) })
                    FilterChip(selected = !all, onClick = { all = false; controller.fillAllLayers = false }, label = { Text(stringResource(R.string.fill_ref_layer)) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { controller.selectAll() }) { Text(stringResource(R.string.select_all)) }
                OutlinedButton(onClick = { controller.invertSelection() }, enabled = has) { Text(stringResource(R.string.select_invert)) }
                OutlinedButton(onClick = { controller.deselect() }, enabled = has) { Text(stringResource(R.string.select_none)) }
            }
        }
    }
}

@Composable
private fun BarAction(icon: ImageVector, label: Int, onClick: () -> Unit) {
    Column(
        Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = CanvasColors.Icon)
        Text(stringResource(label), fontSize = 11.sp, color = CanvasColors.Icon)
    }
}

/**
 * Actions for the current selection, at the bottom of the screen: the full bar with the
 * selection tool, otherwise just "deselect".
 */
@Composable
fun SelectionBar(controller: CanvasController, modifier: Modifier) {
    val has by controller.hasSelection.collectAsState()
    val tool by controller.tool.collectAsState()
    if (!has || tool == Tool.TRANSFORM) return
    var featherOpen by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier,
        color = CanvasColors.Panel,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, CanvasColors.PanelBorder),
        shadowElevation = 6.dp,
    ) {
        if (tool != Tool.SELECT) {
            Row(Modifier.padding(horizontal = 4.dp)) {
                BarAction(Icons.Filled.Deselect, R.string.select_none) { controller.deselect() }
            }
            return@Surface
        }
        Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
            BarAction(Icons.Filled.InvertColors, R.string.select_invert) { controller.invertSelection() }
            BarAction(Icons.Filled.ContentCopy, R.string.select_copy) { controller.selectionToLayer(cut = false) }
            BarAction(Icons.Filled.ContentCut, R.string.select_cut) { controller.selectionToLayer(cut = true) }
            BarAction(Icons.Filled.FormatColorFill, R.string.select_fill) { controller.fillSelection() }
            BarAction(Icons.Filled.Delete, R.string.select_clear) { controller.clearSelection() }
            Box {
                BarAction(Icons.Filled.BlurOn, R.string.select_feather) { featherOpen = true }
                if (featherOpen) FeatherPopup(controller) { featherOpen = false }
            }
            BarAction(Icons.Filled.SelectAll, R.string.select_all) { controller.selectAll() }
            BarAction(Icons.Filled.Deselect, R.string.select_none) { controller.deselect() }
        }
    }
}

@Composable
private fun FeatherPopup(controller: CanvasController, onDismiss: () -> Unit) {
    var r by remember { mutableFloatStateOf(controller.featherRadius.toFloat()) }
    Popup(
        alignment = Alignment.BottomCenter,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            color = CanvasColors.Panel,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, CanvasColors.PanelBorder),
            shadowElevation = 8.dp,
            modifier = Modifier.padding(bottom = 64.dp),
        ) {
            Column(Modifier.width(300.dp).padding(14.dp)) {
                Text(stringResource(R.string.select_feather_radius, r.roundToInt()), fontSize = 14.sp)
                Slider(value = r, onValueChange = { r = it }, valueRange = 1f..150f)
                Text(stringResource(R.string.select_feather_desc), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.align(Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
                    TextButton(onClick = {
                        controller.featherRadius = r.roundToInt()
                        controller.featherSelection()
                        onDismiss()
                    }) { Text(stringResource(R.string.select_apply)) }
                }
            }
        }
    }
}

/** The lasso / rectangle / ellipse outline while it is being drawn. */
@Composable
fun SelectionDraftOverlay(controller: CanvasController) {
    val pts by controller.selectionDraft.collectAsState()
    val p = pts ?: return
    if (p.size < 2) return
    Canvas(Modifier.fillMaxSize()) {
        val path = Path().apply {
            moveTo(p[0].x, p[0].y)
            for (i in 1 until p.size) lineTo(p[i].x, p[i].y)
            close()
        }
        drawPath(path, Color.White, style = Stroke(width = 3.dp.toPx()))
        drawPath(
            path, Color(0xFF202024),
            style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
        )
        drawCircle(Color.White, 4.dp.toPx(), p[0])
        drawCircle(Color(0xFF202024), 2.5.dp.toPx(), p[0])
    }
}
