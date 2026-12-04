package com.hannes.canvas.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixNormal
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.GridView
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.HighlightAlt
import androidx.compose.material.icons.filled.Transform
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.brush.PaperType
import com.hannes.canvas.ui.theme.CanvasColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun CanvasScreen(
    controller: CanvasController,
    onOpenSettings: () -> Unit,
    onEditBrush: (String) -> Unit,
    onGallery: () -> Unit,
    onExport: (com.hannes.canvas.storage.ExportFormat, ExportTarget) -> Unit,
    busy: Boolean,
) {
    val settings by controller.settings.state.collectAsState()
    var exportOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        TopBar(controller, onOpenSettings, onEditBrush, onGallery, { exportOpen = true }, Modifier.align(Alignment.TopCenter))
        SideBar(
            controller,
            Modifier
                .align(if (settings.sidebarRight) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 8.dp)
        )
        TemplateBar(controller, Modifier.align(Alignment.TopStart).padding(top = 56.dp, start = 8.dp))
        ReferenceWindow(controller)
        TemplateAdjustHint(controller, Modifier.align(Alignment.TopCenter).padding(top = 112.dp))
        FeedbackPill(controller, Modifier.align(Alignment.TopCenter).padding(top = 64.dp))
        EyedropperHint(controller, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
        SizePreview(controller, Modifier.align(Alignment.Center))
        LoupeOverlay(controller)
        SelectionDraftOverlay(controller)
        TransformOverlayView(controller)
        SelectionBar(controller, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
        TransformBar(controller, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
        ColorDropOverlay(controller)
        TimelapseScreen(controller)
        if (busy) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)).pointerInput(Unit) {}, contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator()
            }
        }
    }
    if (exportOpen) {
        ExportDialog(1, onDismiss = { exportOpen = false }, onExport = { f, t -> exportOpen = false; onExport(f, t) })
    }
}

/** The color being dragged from the color button (color drop). */
@Composable
private fun ColorDropOverlay(controller: CanvasController) {
    val at by controller.colorDrop.collectAsState()
    val color by controller.color.collectAsState()
    val p = at ?: return
    val d = with(LocalDensity.current) { 40.dp.toPx() }
    Box(
        Modifier
            .offset { IntOffset((p.x - d / 2).roundToInt(), (p.y - d / 2).roundToInt()) }
            .size(40.dp)
            .clip(CircleShape)
            .background(Color(color))
            .border(3.dp, Color.White, CircleShape)
    )
}

@Composable
private fun BarIcon(
    icon: ImageVector,
    desc: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (selected) CanvasColors.Accent else CanvasColors.Icon,
            disabledContentColor = CanvasColors.IconDim.copy(alpha = 0.4f),
        ),
    ) { Icon(icon, contentDescription = desc, modifier = Modifier.size(24.dp)) }
}

@Composable
private fun TopBar(
    controller: CanvasController,
    onOpenSettings: () -> Unit,
    onEditBrush: (String) -> Unit,
    onGallery: () -> Unit,
    onExport: () -> Unit,
    modifier: Modifier,
) {
    val tool by controller.tool.collectAsState()
    val color by controller.color.collectAsState()
    var actionsOpen by remember { mutableStateOf(false) }
    var paperOpen by remember { mutableStateOf(false) }
    val paper by controller.paper.collectAsState()
    var brushOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.importBrushes(context, uri)
    }
    val onImport = { importPicker.launch(arrayOf("*/*")) }
    var colorOpen by remember { mutableStateOf(false) }
    var layersOpen by remember { mutableStateOf(false) }
    var fillOpen by remember { mutableStateOf(false) }
    var selectOpen by remember { mutableStateOf(false) }
    var colorButtonPos by remember { mutableStateOf(Offset.Zero) }
    val refState by controller.refs.state.collectAsState()
    val refsOpen = refState.open

    Surface(color = CanvasColors.Bar, modifier = modifier.fillMaxWidth().height(48.dp)) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarIcon(Icons.Filled.GridView, stringResource(R.string.gallery_title)) { onGallery() }
            Text(
                controller.session.meta?.name ?: stringResource(R.string.app_name),
                color = CanvasColors.Icon,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp).widthIn(max = 220.dp),
            )
            Box {
                BarIcon(Icons.Filled.Build, stringResource(R.string.actions)) { actionsOpen = true }
                DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_fit_screen)) },
                        onClick = { actionsOpen = false; controller.bridge?.fitToScreen() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_clear_layer)) },
                        onClick = {
                            actionsOpen = false
                            controller.clearCurrentLayer()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.paper)) },
                        onClick = { actionsOpen = false; paperOpen = true },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.export) + "…") },
                        onClick = { actionsOpen = false; onExport() },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.timelapse) + "…") },
                        onClick = {
                            actionsOpen = false
                            if (controller.tool.value == Tool.TRANSFORM) controller.doneTransform()
                            controller.timelapse.openPlayer()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings)) },
                        onClick = { actionsOpen = false; onOpenSettings() },
                    )
                }
            }
            Box {
                DropdownMenu(expanded = paperOpen, onDismissRequest = { paperOpen = false }) {
                    Text(
                        stringResource(R.string.paper_hint),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).width(240.dp),
                    )
                    for (p in PaperType.entries) {
                        DropdownMenuItem(
                            text = { Text(stringResource(p.label)) },
                            leadingIcon = {
                                RadioButton(selected = p == paper, onClick = null)
                            },
                            onClick = { controller.setPaper(p); paperOpen = false },
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Box {
                BarIcon(Icons.Filled.Brush, stringResource(R.string.tool_brush), selected = tool == Tool.BRUSH) {
                    if (tool == Tool.BRUSH) brushOpen = true else controller.setTool(Tool.BRUSH)
                }
                if (brushOpen && tool == Tool.BRUSH) BrushLibraryPopup(controller, onEditBrush, onImport) { brushOpen = false }
            }
            Box {
                BarIcon(Icons.Filled.TouchApp, stringResource(R.string.tool_smudge), selected = tool == Tool.SMUDGE) {
                    if (tool == Tool.SMUDGE) brushOpen = true else controller.setTool(Tool.SMUDGE)
                }
                if (brushOpen && tool == Tool.SMUDGE) BrushLibraryPopup(controller, onEditBrush, onImport) { brushOpen = false }
            }
            Box {
                BarIcon(Icons.Filled.AutoFixNormal, stringResource(R.string.tool_eraser), selected = tool == Tool.ERASER) {
                    if (tool == Tool.ERASER) brushOpen = true else controller.setTool(Tool.ERASER)
                }
                if (brushOpen && tool == Tool.ERASER) BrushLibraryPopup(controller, onEditBrush, onImport) { brushOpen = false }
            }
            Box {
                BarIcon(Icons.Filled.FormatColorFill, stringResource(R.string.tool_fill), selected = tool == Tool.FILL) {
                    if (tool == Tool.FILL) fillOpen = true else controller.setTool(Tool.FILL)
                }
                if (fillOpen) FillOptionsPopup(controller) { fillOpen = false }
            }
            Box {
                BarIcon(Icons.Filled.HighlightAlt, stringResource(R.string.tool_select), selected = tool == Tool.SELECT) {
                    if (tool == Tool.SELECT) selectOpen = true else controller.setTool(Tool.SELECT)
                }
                if (selectOpen) SelectionPopup(controller) { selectOpen = false }
            }
            BarIcon(Icons.Filled.Transform, stringResource(R.string.tool_transform), selected = tool == Tool.TRANSFORM) {
                if (tool != Tool.TRANSFORM) controller.setTool(Tool.TRANSFORM)
            }
            BarIcon(Icons.Filled.Image, stringResource(R.string.references), selected = refsOpen) {
                controller.refs.toggleOpen()
            }
            Box {
                BarIcon(Icons.Filled.Layers, stringResource(R.string.layers), selected = layersOpen) { layersOpen = true }
                if (layersOpen) LayersPopup(controller) { layersOpen = false }
            }
            Box(Modifier.padding(start = 6.dp, end = 6.dp)) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(color))
                        .border(2.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                        .onGloballyPositioned { colorButtonPos = it.positionInRoot() }
                        // drag the color onto the canvas to fill an area (color drop)
                        .pointerInput(Unit) {
                            var pos = Offset.Zero
                            detectDragGestures(
                                onDragStart = { pos = colorButtonPos + it; controller.dragColor(pos) },
                                onDrag = { change, amount ->
                                    change.consume()
                                    pos += amount
                                    controller.dragColor(pos)
                                },
                                onDragEnd = { controller.dropColor() },
                                onDragCancel = { controller.dragColor(null) },
                            )
                        }
                        .clickable { colorOpen = true }
                )
                if (colorOpen) ColorPopup(controller) { colorOpen = false }
            }
        }
    }
}

@Composable
private fun SideBar(controller: CanvasController, modifier: Modifier) {
    val size by controller.size.collectAsState()
    val opacity by controller.opacity.collectAsState()
    val tool by controller.tool.collectAsState()
    val canUndo by controller.canUndo.collectAsState()
    val canRedo by controller.canRedo.collectAsState()
    val eyedropper by controller.eyedropper.collectAsState()
    // re-read fraction when size / tool changes
    val sizeFrac = remember(size, tool) { controller.sizeFraction() }

    Surface(
        color = CanvasColors.Panel,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, CanvasColors.PanelBorder),
        modifier = modifier,
    ) {
        Column(
            Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VerticalSlider(
                value = sizeFrac,
                onValueChange = { controller.setSizeFraction(it) },
                onDragStart = { controller.setSizePreview(true) },
                onDragEnd = { controller.setSizePreview(false) },
            )
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (eyedropper) CanvasColors.Accent else CanvasColors.Track)
                    .clickable { if (eyedropper) controller.cancelEyedropper() else controller.startEyedropper() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Colorize, stringResource(R.string.action_eyedropper),
                    tint = Color.White, modifier = Modifier.size(18.dp)
                )
            }
            VerticalSlider(value = opacity, onValueChange = { controller.setOpacity(it) })
            Spacer(Modifier.height(4.dp))
            BarIcon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo), enabled = canUndo) {
                controller.undo()
            }
            BarIcon(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.action_redo), enabled = canRedo) {
                controller.redo()
            }
        }
    }
}

@Composable
internal fun FeedbackPill(controller: CanvasController, modifier: Modifier) {
    val fb by controller.feedback.collectAsState()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(fb?.seq) {
        if (fb != null) {
            visible = true
            delay(fb!!.durationMs)
            visible = false
        }
    }
    AnimatedVisibility(visible, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        val f = fb ?: return@AnimatedVisibility
        val text = when {
            f.args != null -> stringResource(f.res, *f.args.toTypedArray())
            f.argRes != null -> stringResource(f.res, stringResource(f.argRes))
            f.arg != null -> stringResource(f.res, f.arg)
            else -> stringResource(f.res)
        }
        Surface(color = Color(0xE6202024), shape = RoundedCornerShape(20.dp)) {
            Text(
                text,
                color = Color.White,
                fontSize = 15.sp,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
            )
        }
    }
}

@Composable
private fun EyedropperHint(controller: CanvasController, modifier: Modifier) {
    val active by controller.eyedropper.collectAsState()
    val loupe by controller.loupe.collectAsState()
    AnimatedVisibility(active && loupe == null, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        Surface(color = Color(0xE6202024), shape = RoundedCornerShape(20.dp)) {
            Text(
                stringResource(R.string.eyedropper_hint),
                color = Color.White,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
            )
        }
    }
}

@Composable
private fun SizePreview(controller: CanvasController, modifier: Modifier) {
    val show by controller.sizePreview.collectAsState()
    val size by controller.size.collectAsState()
    val scale by controller.viewScale.collectAsState()
    if (!show) return
    val density = LocalDensity.current
    val diameterDp = with(density) { (size * scale).toDp() }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(maxOf(diameterDp, 4.dp))) {
            drawCircle(Color.White, radius = this.size.minDimension / 2, style = Stroke(2.dp.toPx()))
            drawCircle(Color.Black, radius = this.size.minDimension / 2 - 2.dp.toPx(), style = Stroke(1.dp.toPx()))
        }
        Spacer(Modifier.height(8.dp))
        Surface(color = Color(0xE6202024), shape = RoundedCornerShape(12.dp)) {
            Text(
                stringResource(R.string.size_px, size.roundToInt()),
                color = Color.White,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun LoupeOverlay(controller: CanvasController) {
    val l by controller.loupe.collectAsState()
    val loupe = l ?: return
    val density = LocalDensity.current
    val r = with(density) { 44.dp.toPx() }
    val lift = with(density) { 90.dp.toPx() }
    Canvas(
        Modifier
            .offset { IntOffset((loupe.x - r).roundToInt(), (loupe.y - lift - r).roundToInt()) }
            .size(with(density) { (r * 2).toDp() })
    ) {
        val c = Offset(r, r)
        drawCircle(Color(loupe.color), radius = r - 6.dp.toPx(), center = c, style = Stroke(16.dp.toPx()))
        drawCircle(Color.White, radius = r, center = c, style = Stroke(2.dp.toPx()))
        drawCircle(Color.Black.copy(alpha = 0.4f), radius = r - 14.dp.toPx(), center = c, style = Stroke(1.dp.toPx()))
    }
}

