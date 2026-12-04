package com.hannes.canvas.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.BrushPreview
import com.hannes.canvas.brush.displayName
import com.hannes.canvas.ui.theme.CanvasColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Stroke preview of a brush, rendered off the main thread and cached. */
@Composable
fun BrushThumb(brush: Brush, width: Dp, height: Dp, modifier: Modifier = Modifier) {
    val d = LocalDensity.current
    val w = with(d) { width.roundToPx() }
    val h = with(d) { height.roundToPx() }
    var img by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(brush, w, h) {
        img = withContext(Dispatchers.Default) { BrushPreview.thumbnail(brush, w, h).asImageBitmap() }
    }
    Box(modifier.size(width, height)) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
    }
}

@Composable
fun BrushLibraryPopup(
    controller: CanvasController,
    onEditBrush: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val library = controller.library
    val tool by controller.tool.collectAsState()
    val brush by controller.brush.collectAsState()
    val eraser by controller.eraserBrush.collectAsState()
    val smoothingOverride by controller.smoothingOverride.collectAsState()
    val all by library.brushes.collectAsState()
    val favIds by library.favorites.collectAsState()
    val current = if (tool == Tool.ERASER) eraser else brush
    var favTab by remember { mutableStateOf(false) }
    val showFavTab = favTab && tool == Tool.BRUSH
    val list = if (showFavTab) favIds.mapNotNull { id -> all.firstOrNull { it.id == id } } else all

    var nameDialog by remember { mutableStateOf<Pair<Brush, Boolean>?>(null) } // brush, isDuplicate
    var deleteDialog by remember { mutableStateOf<Brush?>(null) }

    PanelPopup(onDismiss) {
        Column(Modifier.width(400.dp).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (tool == Tool.ERASER) R.string.eraser_library else R.string.brush_library),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (tool == Tool.BRUSH) {
                    TabChip(stringResource(R.string.brushes_all), !favTab) { favTab = false }
                    Spacer(Modifier.width(6.dp))
                    TabChip(stringResource(R.string.brushes_favorites), favTab) { favTab = true }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (showFavTab) {
                Text(
                    stringResource(if (list.isEmpty()) R.string.no_favorites else R.string.favorites_hint),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            LazyColumn(Modifier.heightIn(max = 440.dp)) {
                items(list, key = { it.id }) { b ->
                    BrushRow(
                        b = b,
                        selected = b.id == current.id,
                        favorite = b.id in favIds,
                        reorder = showFavTab,
                        modified = library.isModified(b.id),
                        onSelect = { controller.selectBrush(b) },
                        onToggleFavorite = { library.toggleFavorite(b.id) },
                        onMove = { library.moveFavorite(b.id, it) },
                        onEdit = { onDismiss(); onEditBrush(b.id) },
                        onDuplicate = { nameDialog = b to true },
                        onRename = { nameDialog = b to false },
                        onReset = { controller.resetBrush(b.id) },
                        onDelete = { deleteDialog = b },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            val sm = smoothingOverride ?: current.smoothing
            Text(
                stringResource(R.string.smoothing_value, (sm * 100).roundToInt()),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(value = sm, onValueChange = { controller.setSmoothing(it) })
        }
    }

    nameDialog?.let { (b, duplicate) ->
        val base = b.displayName()
        val initial = if (duplicate) stringResource(R.string.brush_copy_name, base) else base
        NameDialog(
            title = stringResource(if (duplicate) R.string.brush_duplicate else R.string.brush_rename),
            initial = initial,
            onDismiss = { nameDialog = null },
            onConfirm = { name ->
                nameDialog = null
                if (duplicate) {
                    val copy = controller.duplicateBrush(b, name.ifBlank { initial })
                    controller.selectBrush(copy)
                } else if (name.isNotBlank()) {
                    library.rename(b.id, name)
                }
            },
        )
    }
    deleteDialog?.let { b ->
        AlertDialog(
            onDismissRequest = { deleteDialog = null },
            text = { Text(stringResource(R.string.brush_delete_confirm, b.displayName())) },
            confirmButton = {
                TextButton(onClick = { deleteDialog = null; controller.deleteBrush(b.id) }) {
                    Text(stringResource(R.string.brush_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteDialog = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun TabChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 13.sp,
        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) CanvasColors.Accent else CanvasColors.Track)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun BrushRow(
    b: Brush,
    selected: Boolean,
    favorite: Boolean,
    reorder: Boolean,
    modified: Boolean,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMove: (Int) -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onRename: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) CanvasColors.Accent.copy(alpha = 0.25f) else Color.Transparent)
            .clickable(onClick = onSelect)
            .padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                b.displayName() + if (modified) " •" else "",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BrushThumb(b, 170.dp, 36.dp)
        }
        if (reorder) {
            IconButton(onClick = { onMove(-1) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.move_up), tint = CanvasColors.Icon)
            }
            IconButton(onClick = { onMove(1) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.move_down), tint = CanvasColors.Icon)
            }
        }
        IconButton(onClick = onToggleFavorite, modifier = Modifier.size(40.dp)) {
            Icon(
                if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                stringResource(if (favorite) R.string.favorite_remove else R.string.favorite_add),
                tint = if (favorite) Color(0xFFFFC53D) else CanvasColors.IconDim,
            )
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Filled.MoreVert, stringResource(R.string.brush_more), tint = CanvasColors.Icon)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.brush_edit)) }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text(stringResource(R.string.brush_duplicate)) }, onClick = { menu = false; onDuplicate() })
                DropdownMenuItem(text = { Text(stringResource(R.string.brush_rename)) }, onClick = { menu = false; onRename() })
                if (b.isBuiltin && modified) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.brush_reset)) }, onClick = { menu = false; onReset() })
                }
                if (!b.isBuiltin) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.brush_delete)) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(40) },
                singleLine = true,
                label = { Text(stringResource(R.string.brush_name)) },
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text.trim()) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
