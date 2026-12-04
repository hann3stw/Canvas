package com.hannes.canvas.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.hannes.canvas.R
import com.hannes.canvas.engine.BlendMode
import com.hannes.canvas.engine.LayerInfo
import com.hannes.canvas.engine.LayersState
import com.hannes.canvas.ui.theme.CanvasColors
import kotlin.math.roundToInt

private val ROW_HEIGHT = 56.dp
private val THUMB_W = 64.dp
private val THUMB_H = 40.dp

/** Layers panel: list (top layer first), background, and the options of the current layer. */
@Composable
fun LayersPopup(controller: CanvasController, onDismiss: () -> Unit) {
    DisposableEffect(Unit) {
        controller.setLayersPanelOpen(true)
        onDispose { controller.setLayersPanelOpen(false) }
    }
    val state by controller.layers.collectAsState()
    val s = state ?: return
    PanelPopup(onDismiss) {
        Column(Modifier.width(360.dp).padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.layers), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.layer_count, s.layers.size, s.maxLayers),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { controller.addLayer() }, enabled = s.layers.size < s.maxLayers) {
                    Icon(Icons.Filled.Add, stringResource(R.string.layer_add))
                }
            }
            LayerList(controller, s)
            BackgroundRow(controller, s)
            Text(
                stringResource(R.string.layer_drag_hint),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            // the options scroll when the panel is taller than the screen
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                s.layers.firstOrNull { it.id == s.currentId }?.let { LayerOptions(controller, s, it) }
            }
        }
    }
}

@Composable
private fun LayerList(controller: CanvasController, s: LayersState) {
    val thumbs by controller.thumbnails.collectAsState()
    val top = s.layers.asReversed() // display order: top layer first
    val currentTop by rememberUpdatedState(top)
    val rowPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }
    var dragId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    fun targetIndex(list: List<LayerInfo>): Int {
        val from = list.indexOfFirst { it.id == dragId }
        return (from + (dragOffset / rowPx).roundToInt()).coerceIn(0, list.size - 1)
    }

    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        val from = top.indexOfFirst { it.id == dragId }
        val target = if (dragId != null && from >= 0) targetIndex(top) else -1
        for ((i, info) in top.withIndex()) {
            key(info.id) {
                val dragging = info.id == dragId
                val shift = when {
                    dragId == null || dragging || from < 0 -> 0f
                    i in (from + 1)..target -> -rowPx
                    i in target until from -> rowPx
                    else -> 0f
                }
                LayerRow(
                    info = info,
                    selected = info.id == s.currentId,
                    thumb = thumbs[info.id],
                    background = if (s.backgroundVisible) Color(s.backgroundColor) else Color(0xFFBDBDBD),
                    onSelect = { controller.selectLayer(info.id) },
                    onVisible = { controller.setLayerProps(info.id, info.props.copy(visible = it)) },
                    onLock = { controller.toggleLayerLock(info.id) },
                    modifier = Modifier
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (dragging) dragOffset else shift
                            if (dragging) { scaleX = 1.03f; scaleY = 1.03f; shadowElevation = 12f }
                        }
                        .pointerInput(info.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragId = info.id; dragOffset = 0f },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragOffset += amount.y
                                },
                                onDragEnd = {
                                    val list = currentTop
                                    val t = targetIndex(list)
                                    val id = dragId
                                    dragId = null
                                    dragOffset = 0f
                                    // display index -> document index (bottom = 0)
                                    if (id != null) controller.moveLayer(id, list.size - 1 - t)
                                },
                                onDragCancel = { dragId = null; dragOffset = 0f },
                            )
                        },
                )
            }
        }
    }
}

@Composable
private fun LayerRow(
    info: LayerInfo,
    selected: Boolean,
    thumb: androidx.compose.ui.graphics.ImageBitmap?,
    background: Color,
    onSelect: () -> Unit,
    onVisible: (Boolean) -> Unit,
    onLock: () -> Unit,
    modifier: Modifier,
) {
    val p = info.props
    Row(
        modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) CanvasColors.Accent.copy(alpha = 0.85f) else CanvasColors.Track.copy(alpha = 0.55f))
            .clickable(onClick = onSelect)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (p.clipping) {
            Icon(
                Icons.Filled.SubdirectoryArrowRight, null,
                Modifier.size(18.dp), tint = CanvasColors.Icon,
            )
            Spacer(Modifier.width(4.dp))
        }
        Box(
            Modifier
                .size(THUMB_W, THUMB_H)
                .clip(RoundedCornerShape(4.dp))
                .background(background)
                .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(4.dp)),
        ) {
            if (thumb != null) {
                Image(thumb, null, Modifier.size(THUMB_W, THUMB_H), contentScale = ContentScale.Fit)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, color = Color.White)
            val details = buildList {
                if (p.blendMode != BlendMode.NORMAL) add(stringResource(p.blendMode.label))
                if (p.opacity < 0.995f) add("${(p.opacity * 100).roundToInt()} %")
            }
            if (details.isNotEmpty()) {
                Text(details.joinToString(" · "), fontSize = 11.sp, color = Color(0xCCFFFFFF), maxLines = 1)
            }
        }
        if (p.alphaLock) {
            Icon(Icons.Filled.Opacity, stringResource(R.string.layer_alpha_lock), Modifier.size(16.dp), tint = Color.White)
        }
        IconButton(onClick = onLock, modifier = Modifier.size(36.dp)) {
            Icon(
                if (p.locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                stringResource(R.string.layer_lock),
                Modifier.size(18.dp),
                tint = if (p.locked) Color.White else Color(0x66FFFFFF),
            )
        }
        Checkbox(
            checked = p.visible,
            onCheckedChange = onVisible,
            colors = CheckboxDefaults.colors(checkedColor = Color.White, checkmarkColor = CanvasColors.Accent, uncheckedColor = Color.White),
        )
    }
}

@Composable
private fun BackgroundRow(controller: CanvasController, s: LayersState) {
    val brushColor by controller.color.collectAsState()
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(CanvasColors.Track.copy(alpha = 0.55f))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Box(
                Modifier
                    .size(THUMB_W, THUMB_H)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(s.backgroundColor))
                    .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(4.dp))
                    .clickable { menu = true },
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.layer_bg_current)) },
                    leadingIcon = { Box(Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).background(Color(brushColor))) },
                    onClick = { menu = false; controller.setBackground(true, brushColor) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.layer_bg_white)) },
                    leadingIcon = { Box(Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).background(Color.White)) },
                    onClick = { menu = false; controller.setBackground(true, android.graphics.Color.WHITE) },
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.layer_background), Modifier.weight(1f), fontSize = 15.sp)
        Checkbox(
            checked = s.backgroundVisible,
            onCheckedChange = { controller.setBackground(it, s.backgroundColor) },
        )
    }
}

@Composable
private fun LayerOptions(controller: CanvasController, s: LayersState, info: LayerInfo) {
    val p = info.props
    val index = s.layers.indexOfFirst { it.id == info.id }
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var name by remember(info.id, p.name) { mutableStateOf(p.name) }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.layer_name)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (name.isNotBlank()) controller.setLayerProps(info.id, p.copy(name = name.trim()))
                focus.clearFocus()
            }),
            modifier = Modifier.fillMaxWidth(),
        )

        // while dragging the slider shows the local value, otherwise the layer's (undo may change it)
        var dragOpacity by remember(info.id) { mutableStateOf<Float?>(null) }
        val opacity = dragOpacity ?: p.opacity
        Text(stringResource(R.string.layer_opacity, (opacity * 100).roundToInt()), fontSize = 13.sp)
        Slider(
            value = opacity,
            onValueChange = {
                dragOpacity = it
                controller.setLayerProps(info.id, p.copy(opacity = it), commit = false)
            },
            onValueChangeFinished = {
                dragOpacity?.let { controller.setLayerProps(info.id, p.copy(opacity = it), commit = true) }
                dragOpacity = null
            },
            modifier = Modifier.height(32.dp),
        )

        Text(stringResource(R.string.layer_blend), fontSize = 13.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (m in BlendMode.entries) {
                FilterChip(
                    selected = p.blendMode == m,
                    onClick = { controller.setLayerProps(info.id, p.copy(blendMode = m)) },
                    label = { Text(stringResource(m.label), fontSize = 12.sp) },
                )
            }
        }

        OptionSwitch(R.string.layer_lock, R.string.layer_lock_desc, p.locked, true) {
            controller.setLayerProps(info.id, p.copy(locked = it))
        }
        OptionSwitch(R.string.layer_alpha_lock, R.string.layer_alpha_lock_desc, p.alphaLock, true) {
            controller.setLayerProps(info.id, p.copy(alphaLock = it))
        }
        OptionSwitch(R.string.layer_clipping, R.string.layer_clipping_desc, p.clipping, index > 0) {
            controller.setLayerProps(info.id, p.copy(clipping = it))
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            ActionButton(Icons.Filled.ContentCopy, R.string.layer_duplicate, s.layers.size < s.maxLayers) {
                controller.duplicateLayer(info.id)
            }
            ActionButton(Icons.Filled.MergeType, R.string.layer_merge_down, index > 0) { controller.mergeDown(info.id) }
            ActionButton(Icons.Filled.LayersClear, R.string.layer_clear, true) { controller.clearLayer(info.id) }
            ActionButton(Icons.Filled.Delete, R.string.layer_delete, s.layers.size > 1) { controller.deleteLayer(info.id) }
        }
    }
}

@Composable
private fun OptionSwitch(label: Int, desc: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), fontSize = 14.sp)
            Text(stringResource(desc), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(20.dp))
            Text(stringResource(label), fontSize = 11.sp, maxLines = 1)
        }
    }
}
