package com.hannes.canvas.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.storage.DrawingMeta
import com.hannes.canvas.storage.GalleryFolder
import com.hannes.canvas.storage.GallerySort
import com.hannes.canvas.ui.theme.CanvasColors
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/** Something the user is asked about in a dialog. */
private sealed interface GalleryDialog {
    data class Rename(val id: String, val name: String, val folder: Boolean) : GalleryDialog
    data class Delete(val ids: List<String>) : GalleryDialog
    data class Move(val ids: List<String>) : GalleryDialog
    data class Export(val ids: List<String>) : GalleryDialog
    data object NewCanvas : GalleryDialog
}

@Composable
fun GalleryScreen(
    controller: CanvasController,
    gallery: GalleryController,
    screenCanvas: Pair<Int, Int>,
    opening: Boolean,
    onOpen: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val drawings by gallery.drawings.collectAsState()
    val index by gallery.index.collectAsState()
    val folderId by gallery.folder.collectAsState()
    val selection by gallery.selection.collectAsState()
    val busy by gallery.busy.collectAsState()
    val thumbs by gallery.thumbs.collectAsState()
    var dialog by remember { mutableStateOf<GalleryDialog?>(null) }
    LaunchedEffect(Unit) { gallery.refresh() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) gallery.importArchive(uri)
    }

    val folder = index.folders.firstOrNull { it.id == folderId }
    val sorted = when (index.sort) {
        GallerySort.DATE -> drawings.sortedByDescending { it.modified }
        GallerySort.NAME -> drawings.sortedBy { it.name.lowercase() }
    }
    val shown = sorted.filter { it.folder == folderId }
    val folders = if (folderId == null) {
        index.folders.map { f -> f to sorted.filter { it.folder == f.id } }.filter { it.second.isNotEmpty() }.let { list ->
            when (index.sort) {
                GallerySort.DATE -> list.sortedByDescending { it.second.maxOf { d -> d.modified } }
                GallerySort.NAME -> list.sortedBy { it.first.name.lowercase() }
            }
        }
    } else emptyList()

    // drag and drop (top level): card bounds in the root, the card being dragged and where it is
    val cardBounds = remember { mutableStateMapOf<String, Rect>() }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(shown, folders) {
        val keys = shown.map { it.id }.toSet() + folders.map { "f:" + it.first.id }
        cardBounds.keys.retainAll(keys)
    }
    fun dropTarget(): String? = cardBounds.entries.firstOrNull { (k, r) -> k != dragId && r.contains(dragPos) }?.key

    // light text on the dark gallery
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides CanvasColors.Icon) {
    Box(Modifier.fillMaxSize().background(Color(0xFF121214))) {
        Column(Modifier.fillMaxSize()) {
            GalleryTopBar(
                title = folder?.name ?: stringResource(R.string.gallery_title),
                inFolder = folder != null,
                selection = selection,
                sort = index.sort,
                onBack = { gallery.openFolder(null) },
                onSort = { gallery.setSort(it) },
                onSelect = { gallery.startSelecting() },
                onImport = { importer.launch(arrayOf("*/*")) },
                onSettings = onOpenSettings,
                onNew = { dialog = GalleryDialog.NewCanvas },
                onCancelSelect = { gallery.stopSelecting() },
                onMoveSelected = { selection?.takeIf { it.isNotEmpty() }?.let { dialog = GalleryDialog.Move(it.toList()) } },
                onExportSelected = { selection?.takeIf { it.isNotEmpty() }?.let { dialog = GalleryDialog.Export(it.toList()) } },
                onDeleteSelected = { selection?.takeIf { it.isNotEmpty() }?.let { dialog = GalleryDialog.Delete(it.toList()) } },
            )
            if (shown.isEmpty() && folders.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.gallery_empty), color = CanvasColors.IconDim)
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = { dialog = GalleryDialog.NewCanvas }) { Text(stringResource(R.string.gallery_new)) }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(210.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(folders, key = { "f:" + it.first.id }) { (f, content) ->
                        FolderCard(
                            folder = f,
                            content = content,
                            thumbs = thumbs,
                            highlighted = dragId != null && dropTarget() == "f:" + f.id,
                            modifier = Modifier.onGloballyPositioned { cardBounds["f:" + f.id] = it.boundsInRoot() },
                            onOpen = { gallery.openFolder(f.id) },
                            onRename = { dialog = GalleryDialog.Rename(f.id, f.name, folder = true) },
                            onDissolve = { gallery.dissolveFolder(f.id) },
                        )
                    }
                    items(shown, key = { it.id }) { m ->
                        val selected = selection?.contains(m.id)
                        DrawingCard(
                            meta = m,
                            thumb = thumbs[m.id]?.second,
                            selected = selected,
                            dragging = dragId == m.id,
                            highlighted = dragId != null && dropTarget() == m.id,
                            modifier = Modifier
                                .onGloballyPositioned { cardBounds[m.id] = it.boundsInRoot() }
                                .then(
                                    if (folderId == null && selection == null) {
                                        Modifier.pointerInput(m.id) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = { p ->
                                                    dragId = m.id
                                                    dragPos = (cardBounds[m.id]?.topLeft ?: Offset.Zero) + p
                                                },
                                                onDrag = { c, d -> c.consume(); dragPos += d },
                                                onDragEnd = {
                                                    val t = dropTarget()
                                                    when {
                                                        t == null -> Unit
                                                        t.startsWith("f:") -> gallery.dropOnFolder(m.id, t.removePrefix("f:"))
                                                        else -> gallery.dropOnDrawing(m.id, t)
                                                    }
                                                    dragId = null
                                                },
                                                onDragCancel = { dragId = null },
                                            )
                                        }
                                    } else Modifier,
                                ),
                            onClick = { if (selection != null) gallery.toggleSelected(m.id) else onOpen(m.id) },
                            onRename = { dialog = GalleryDialog.Rename(m.id, m.name, folder = false) },
                            onDuplicate = { gallery.duplicate(m.id) },
                            onMove = { dialog = GalleryDialog.Move(listOf(m.id)) },
                            onExport = { dialog = GalleryDialog.Export(listOf(m.id)) },
                            onDelete = { dialog = GalleryDialog.Delete(listOf(m.id)) },
                        )
                    }
                }
            }
        }

        // the card being dragged follows the finger
        dragId?.let { id ->
            val t = thumbs[id]?.second
            Box(
                Modifier
                    .offset { IntOffset((dragPos.x - 90.dp.toPx()).roundToInt(), (dragPos.y - 60.dp.toPx()).roundToInt()) }
                    .size(180.dp, 120.dp)
                    .alpha(0.85f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(CanvasColors.Track)
                    .border(2.dp, CanvasColors.Accent, RoundedCornerShape(10.dp)),
            ) {
                if (t != null) Image(t, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }

        if (busy || opening) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)).pointerInput(Unit) {}, contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        FeedbackPill(controller, Modifier.align(Alignment.TopCenter).padding(top = 64.dp))
    }
    }

    when (val d = dialog) {
        null -> Unit
        is GalleryDialog.Rename -> TextDialog(
            title = stringResource(R.string.gallery_rename),
            initial = d.name,
            onDismiss = { dialog = null },
            onOk = {
                if (d.folder) gallery.renameFolder(d.id, it) else gallery.rename(d.id, it)
                dialog = null
            },
        )
        is GalleryDialog.Delete -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.gallery_delete_title)) },
            text = { Text(stringResource(R.string.gallery_delete_text, d.ids.size)) },
            confirmButton = {
                TextButton(onClick = { gallery.delete(d.ids); dialog = null }) { Text(stringResource(R.string.gallery_delete)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) } },
        )
        is GalleryDialog.Move -> MoveDialog(
            folders = index.folders,
            current = folderId,
            onDismiss = { dialog = null },
            onMove = { gallery.moveTo(d.ids, it); dialog = null },
            onNewFolder = { gallery.newFolder(it, d.ids); dialog = null },
        )
        is GalleryDialog.Export -> ExportDialog(
            count = d.ids.size,
            onDismiss = { dialog = null },
            onExport = { f, t -> gallery.export(d.ids, f, t); dialog = null },
        )
        GalleryDialog.NewCanvas -> NewCanvasDialog(
            controller = controller,
            screenCanvas = screenCanvas,
            defaultName = stringResource(R.string.gallery_untitled, drawings.size + 1),
            onDismiss = { dialog = null },
            onCreate = { spec ->
                dialog = null
                gallery.create(spec) { onOpen(it) }
            },
        )
    }
}

@Composable
private fun GalleryTopBar(
    title: String,
    inFolder: Boolean,
    selection: Set<String>?,
    sort: GallerySort,
    onBack: () -> Unit,
    onSort: (GallerySort) -> Unit,
    onSelect: () -> Unit,
    onImport: () -> Unit,
    onSettings: () -> Unit,
    onNew: () -> Unit,
    onCancelSelect: () -> Unit,
    onMoveSelected: () -> Unit,
    onExportSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
) {
    var sortOpen by remember { mutableStateOf(false) }
    Surface(color = CanvasColors.Bar, contentColor = CanvasColors.Icon, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selection != null) {
                IconButton(onClick = onCancelSelect) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
                Text(
                    stringResource(R.string.gallery_selected, selection.size),
                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                )
                val any = selection.isNotEmpty()
                TextButton(onClick = onMoveSelected, enabled = any) {
                    Icon(Icons.Filled.DriveFileMove, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.gallery_move))
                }
                TextButton(onClick = onExportSelected, enabled = any) {
                    Icon(Icons.Filled.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export))
                }
                TextButton(onClick = onDeleteSelected, enabled = any) {
                    Icon(Icons.Filled.Delete, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.gallery_delete))
                }
                return@Row
            }
            if (inFolder) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            } else {
                Spacer(Modifier.width(8.dp))
            }
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Box {
                IconButton(onClick = { sortOpen = true }) { Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.gallery_sort)) }
                DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                    for ((s, label) in listOf(GallerySort.DATE to R.string.gallery_sort_date, GallerySort.NAME to R.string.gallery_sort_name)) {
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            leadingIcon = { RadioButton(selected = sort == s, onClick = null) },
                            onClick = { onSort(s); sortOpen = false },
                        )
                    }
                }
            }
            TextButton(onClick = onSelect) {
                Icon(Icons.Filled.Checklist, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.gallery_select))
            }
            TextButton(onClick = onImport) {
                Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.gallery_import))
            }
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, stringResource(R.string.settings)) }
            Spacer(Modifier.width(4.dp))
            Surface(
                color = CanvasColors.Accent,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onNew),
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Add, null, Modifier.size(20.dp), tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.gallery_new), color = Color.White)
                }
            }
        }
    }
}

private fun formatDate(t: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t))

@Composable
private fun DrawingCard(
    meta: DrawingMeta,
    thumb: ImageBitmap?,
    selected: Boolean?,
    dragging: Boolean,
    highlighted: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onMove: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column(modifier.alpha(if (dragging) 0.4f else 1f)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF26262A))
                .border(
                    if (highlighted || selected == true) 3.dp else 1.dp,
                    if (highlighted || selected == true) CanvasColors.Accent else CanvasColors.PanelBorder,
                    RoundedCornerShape(10.dp),
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) Image(thumb, meta.name, Modifier.fillMaxSize().padding(6.dp), contentScale = ContentScale.Fit)
            if (selected != null) {
                Icon(
                    if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, null,
                    tint = if (selected) CanvasColors.Accent else Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).background(Color(0x66000000), CircleShape),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 6.dp, start = 2.dp)) {
                Text(meta.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${meta.width} × ${meta.height} · ${formatDate(meta.modified)}",
                    fontSize = 11.sp, color = CanvasColors.IconDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected == null) Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.ref_more), tint = CanvasColors.IconDim) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.gallery_rename)) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.gallery_duplicate)) }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.gallery_move)) }, onClick = { menu = false; onMove() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.export)) }, onClick = { menu = false; onExport() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.gallery_delete)) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun FolderCard(
    folder: GalleryFolder,
    content: List<DrawingMeta>,
    thumbs: Map<String, Pair<Long, ImageBitmap>>,
    highlighted: Boolean,
    modifier: Modifier,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDissolve: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1E1E22))
                .border(if (highlighted) 3.dp else 1.dp, if (highlighted) CanvasColors.Accent else CanvasColors.PanelBorder, RoundedCornerShape(10.dp))
                .clickable(onClick = onOpen)
                .padding(10.dp),
        ) {
            // a small stack of the newest pictures
            val top = content.take(3).reversed()
            for ((i, m) in top.withIndex()) {
                val t = thumbs[m.id]?.second
                val shift = (top.size - 1 - i) * 10
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(start = (20 - shift).dp, top = shift.dp, end = shift.dp, bottom = (20 - shift).dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF2E2E33))
                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(6.dp)),
                ) {
                    if (t != null) Image(t, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Folder, null, tint = CanvasColors.IconDim, modifier = Modifier.padding(start = 2.dp, top = 6.dp).size(16.dp))
            Column(Modifier.weight(1f).padding(top = 6.dp, start = 6.dp)) {
                Text(folder.name, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.gallery_folder_count, content.size), fontSize = 11.sp, color = CanvasColors.IconDim)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.ref_more), tint = CanvasColors.IconDim) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.gallery_rename)) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.gallery_dissolve)) }, onClick = { menu = false; onDissolve() })
                }
            }
        }
    }
}

@Composable
fun TextDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = { onOk(text.trim()) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun MoveDialog(
    folders: List<GalleryFolder>,
    current: String?,
    onDismiss: () -> Unit,
    onMove: (String?) -> Unit,
    onNewFolder: (String) -> Unit,
) {
    var newName by remember { mutableStateOf<String?>(null) }
    val nn = newName
    if (nn != null) {
        TextDialog(stringResource(R.string.gallery_new_folder), nn, onDismiss = { newName = null }, onOk = onNewFolder)
        return
    }
    val defaultFolderName = stringResource(R.string.gallery_folder_default)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gallery_move)) },
        text = {
            Column {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.gallery_new_folder)) },
                    leadingIcon = { Icon(Icons.Filled.Add, null) },
                    onClick = { newName = defaultFolderName },
                )
                if (current != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.gallery_no_folder)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
                        onClick = { onMove(null) },
                    )
                }
                for (f in folders.filter { it.id != current }) {
                    DropdownMenuItem(
                        text = { Text(f.name) },
                        leadingIcon = { Icon(Icons.Filled.Folder, null) },
                        onClick = { onMove(f.id) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Small helper so dialogs can show secondary text in the theme's muted color. */
@Composable
internal fun HintText(text: String) {
    Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
