package com.hannes.canvas.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.storage.CanvasLimits
import com.hannes.canvas.storage.ExportFormat

private data class SizePreset(val label: Int, val w: Int, val h: Int)

private enum class BgKind { WHITE, TRANSPARENT, COLOR, IMAGE }

@Composable
fun NewCanvasDialog(
    controller: CanvasController,
    screenCanvas: Pair<Int, Int>,
    defaultName: String,
    onDismiss: () -> Unit,
    onCreate: (NewCanvasSpec) -> Unit,
) {
    val presets = remember(screenCanvas) {
        listOf(
            SizePreset(R.string.size_screen, screenCanvas.first, screenCanvas.second),
            SizePreset(R.string.size_square, 2048, 2048),
            SizePreset(R.string.size_square_large, 4096, 4096),
            SizePreset(R.string.size_a4_portrait, 2480, 3508),
            SizePreset(R.string.size_a4_landscape, 3508, 2480),
            SizePreset(R.string.size_4k, 3840, 2160),
            SizePreset(R.string.size_full_hd, 1920, 1080),
            SizePreset(R.string.size_portrait_45, 2160, 2700),
        )
    }
    var name by remember { mutableStateOf(defaultName) }
    var preset by remember { mutableStateOf<Int?>(0) }
    var wText by remember { mutableStateOf(screenCanvas.first.toString()) }
    var hText by remember { mutableStateOf(screenCanvas.second.toString()) }
    var bg by remember { mutableStateOf(BgKind.WHITE) }
    val brushColor by controller.color.collectAsState()
    var bgColor by remember { mutableStateOf(brushColor) }
    var bgImage by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { bgImage = uri; bg = BgKind.IMAGE }
    }

    val w = wText.toIntOrNull() ?: 0
    val h = hText.toIntOrNull() ?: 0
    val valid = CanvasLimits.valid(w, h) && name.isNotBlank() && (bg != BgKind.IMAGE || bgImage != null)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.new_canvas)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.new_canvas_name)) }, modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.new_canvas_size), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    presets.forEachIndexed { i, p ->
                        FilterChip(
                            selected = preset == i,
                            onClick = { preset = i; wText = p.w.toString(); hText = p.h.toString() },
                            label = { Text("${stringResource(p.label)}  ${p.w}×${p.h}", fontSize = 12.sp) },
                        )
                    }
                    FilterChip(
                        selected = preset == null,
                        onClick = { preset = null },
                        label = { Text(stringResource(R.string.size_custom), fontSize = 12.sp) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = wText, onValueChange = { wText = it.filter(Char::isDigit).take(5); preset = null },
                        label = { Text(stringResource(R.string.new_canvas_width)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(130.dp),
                    )
                    IconButton(onClick = { val t = wText; wText = hText; hText = t; preset = null }) {
                        Icon(Icons.Filled.SwapHoriz, stringResource(R.string.new_canvas_swap))
                    }
                    OutlinedTextField(
                        value = hText, onValueChange = { hText = it.filter(Char::isDigit).take(5); preset = null },
                        label = { Text(stringResource(R.string.new_canvas_height)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(130.dp),
                    )
                }
                if (CanvasLimits.valid(w, h)) {
                    HintText(stringResource(R.string.new_canvas_layers, CanvasLimits.maxLayers(w, h)))
                } else {
                    Text(
                        stringResource(R.string.new_canvas_invalid, CanvasLimits.MIN_SIDE, CanvasLimits.MAX_SIDE, (CanvasLimits.MAX_PIXELS / 1_000_000).toInt()),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                    )
                }

                Text(stringResource(R.string.new_canvas_background), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = bg == BgKind.WHITE, onClick = { bg = BgKind.WHITE }, label = { Text(stringResource(R.string.bg_white)) })
                    FilterChip(selected = bg == BgKind.TRANSPARENT, onClick = { bg = BgKind.TRANSPARENT }, label = { Text(stringResource(R.string.bg_transparent)) })
                    FilterChip(selected = bg == BgKind.COLOR, onClick = { bg = BgKind.COLOR }, label = { Text(stringResource(R.string.bg_color)) })
                    FilterChip(
                        selected = bg == BgKind.IMAGE,
                        onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        label = { Text(stringResource(R.string.bg_image)) },
                    )
                }
                if (bg == BgKind.COLOR) {
                    val swatches = listOf(brushColor, 0xFFF5F0E6.toInt(), 0xFFEDE6D6.toInt(), 0xFFBDBDBD.toInt(), 0xFF808080.toInt(), 0xFF303030.toInt(), 0xFF000000.toInt(), 0xFF1E2A44.toInt())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in swatches.distinct()) {
                            Box(
                                Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color(c))
                                    .border(if (bgColor == c) 3.dp else 1.dp, if (bgColor == c) Color(0xFF3D8BFF) else Color(0x55FFFFFF), CircleShape)
                                    .clickable { bgColor = c },
                            )
                        }
                    }
                    HintText(stringResource(R.string.bg_color_hint))
                }
                if (bg == BgKind.IMAGE) {
                    HintText(stringResource(if (bgImage != null) R.string.bg_image_hint else R.string.bg_image_pick))
                }
                Spacer(Modifier.height(4.dp))
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    onCreate(
                        NewCanvasSpec(
                            name = name.trim(), width = w, height = h,
                            bgColor = when (bg) {
                                BgKind.WHITE, BgKind.IMAGE -> 0xFFFFFFFF.toInt()
                                BgKind.TRANSPARENT -> null
                                BgKind.COLOR -> bgColor or 0xFF000000.toInt()
                            },
                            bgImage = if (bg == BgKind.IMAGE) bgImage else null,
                        )
                    )
                },
            ) { Text(stringResource(R.string.new_canvas_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun ExportDialog(count: Int, onDismiss: () -> Unit, onExport: (ExportFormat, ExportTarget) -> Unit) {
    var format by remember { mutableStateOf(ExportFormat.PNG) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count > 1) stringResource(R.string.export_title_many, count) else stringResource(R.string.export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in ExportFormat.entries) {
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { format = f },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = format == f, onClick = { format = f })
                        Column {
                            Text(f.ext.uppercase(), fontWeight = FontWeight.SemiBold)
                            HintText(stringResource(formatHint(f)))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { onExport(format, ExportTarget.DEVICE) }) {
                    Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export_save))
                }
                TextButton(onClick = { onExport(format, ExportTarget.SHARE) }) {
                    Icon(Icons.Filled.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export_share))
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun formatHint(f: ExportFormat) = when (f) {
    ExportFormat.PNG -> R.string.export_png_hint
    ExportFormat.JPG -> R.string.export_jpg_hint
    ExportFormat.PSD -> R.string.export_psd_hint
    ExportFormat.PDF -> R.string.export_pdf_hint
    ExportFormat.CANVAS -> R.string.export_canvas_hint
}
