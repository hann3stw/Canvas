package com.hannes.canvas.ui

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.reference.RefGeometry
import com.hannes.canvas.reference.RefItem
import com.hannes.canvas.reference.RefWindow
import com.hannes.canvas.ui.theme.CanvasColors
import kotlin.math.roundToInt

private val grayFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

@Composable
private fun SmallIcon(icon: ImageVector, desc: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(36.dp),
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (selected) CanvasColors.Accent else CanvasColors.Icon,
            disabledContentColor = CanvasColors.IconDim.copy(alpha = 0.4f),
        ),
    ) { Icon(icon, contentDescription = desc, modifier = Modifier.size(20.dp)) }
}

/** Menu to add a reference: gallery, camera or the drawing itself. */
@Composable
private fun AddReferenceButton(controller: CanvasController) {
    val refs = controller.refs
    var open by remember { mutableStateOf(false) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) refs.importPicture(uri)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = cameraUri
        if (ok && u != null) refs.importPicture(u)
    }
    Box {
        SmallIcon(Icons.Filled.Add, stringResource(R.string.ref_add)) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ref_add_gallery)) },
                onClick = {
                    open = false
                    gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ref_add_camera)) },
                onClick = {
                    open = false
                    val u = refs.cameraUri()
                    cameraUri = u
                    try {
                        camera.launch(u)
                    } catch (e: ActivityNotFoundException) {
                        controller.showImportant(R.string.ref_camera_failed)
                    }
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ref_add_canvas)) },
                onClick = { open = false; refs.addCanvas() },
            )
        }
    }
}

/** The floating reference window: tabs of pictures, pen picks colors, fingers zoom and move. */
@Composable
fun ReferenceWindow(controller: CanvasController) {
    val refs = controller.refs
    val state by refs.state.collectAsState()
    if (!state.open) return
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenW = constraints.maxWidth.toFloat()
        val screenH = constraints.maxHeight.toFloat()
        val top = with(density) { 52.dp.toPx() }
        val minW = with(density) { 240.dp.toPx() }
        val minH = with(density) { 180.dp.toPx() }
        fun clamp(w: RefWindow): RefWindow {
            val c = RefGeometry.clampWindow(RefWindow(w.x, w.y - top, w.w, w.h), screenW, screenH - top, minW, minH)
            return c.copy(y = c.y + top)
        }
        val initial = state.window ?: with(density) {
            RefWindow(screenW - 420.dp.toPx() - 80.dp.toPx(), top + 16.dp.toPx(), 420.dp.toPx(), 340.dp.toPx())
        }
        var win by remember { mutableStateOf(clamp(initial)) }
        // the screen turned or the size changed: keep the window on it
        LaunchedEffect(screenW, screenH) { win = clamp(win) }

        Surface(
            color = CanvasColors.Panel,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, CanvasColors.PanelBorder),
            shadowElevation = 6.dp,
            modifier = Modifier
                .offset { IntOffset(win.x.roundToInt(), win.y.roundToInt()) }
                .size(with(density) { win.w.toDp() }, with(density) { win.h.toDp() }),
        ) {
            Box {
                Column(Modifier.fillMaxSize()) {
                    WindowHeader(controller, state.items, state.activeItem, state.gray, state.flip,
                        onMove = { dx, dy -> win = clamp(win.copy(x = win.x + dx, y = win.y + dy)) },
                        onMoveEnd = { refs.setWindow(win) },
                    )
                    HorizontalDivider(color = CanvasColors.PanelBorder)
                    Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))) {
                        val item = state.activeItem
                        if (item == null) {
                            Text(
                                stringResource(R.string.ref_empty),
                                color = CanvasColors.IconDim,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                            )
                        } else {
                            ReferenceImage(controller, item, state.gray, state.flip)
                        }
                    }
                }
                // resize handle (bottom right corner)
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(28.dp)
                        .pointerInput(screenW, screenH) {
                            detectDragGestures(
                                onDrag = { change, d ->
                                    change.consume()
                                    win = clamp(win.copy(w = win.w + d.x, h = win.h + d.y))
                                },
                                onDragEnd = { refs.setWindow(win) },
                            )
                        },
                ) {
                    Canvas(Modifier.fillMaxSize().padding(7.dp)) {
                        val c = CanvasColors.IconDim
                        for (i in 1..3) {
                            val o = size.width * i / 3f
                            drawLine(c, Offset(size.width, size.height - o), Offset(size.width - o, size.height), strokeWidth = 1.5.dp.toPx())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WindowHeader(
    controller: CanvasController,
    items: List<RefItem>,
    active: RefItem?,
    gray: Boolean,
    flip: Boolean,
    onMove: (Float, Float) -> Unit,
    onMoveEnd: () -> Unit,
) {
    val refs = controller.refs
    val thumbs by refs.thumbs.collectAsState()
    val canvasImage by refs.canvasImage.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }
    val move by rememberUpdatedState(onMove)
    val moveEnd by rememberUpdatedState(onMoveEnd)
    Row(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDrag = { change, d -> change.consume(); move(d.x, d.y) },
                    onDragEnd = { moveEnd() },
                )
            }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.DragIndicator, null, tint = CanvasColors.IconDim, modifier = Modifier.size(20.dp))
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (it in items) {
                val selected = it.id == active?.id
                val mod = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(CanvasColors.Track)
                    .border(2.dp, if (selected) CanvasColors.Accent else Color.Transparent, RoundedCornerShape(6.dp))
                    .clickable { refs.select(it.id) }
                if (it.canvas) {
                    Box(mod, contentAlignment = Alignment.Center) {
                        val img = canvasImage
                        if (img != null) {
                            val ib = remember(img) { img.asImageBitmap() }
                            Image(ib, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        Icon(Icons.Filled.Palette, stringResource(R.string.ref_canvas_label), tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                } else {
                    val t = thumbs[it.id]
                    Box(mod) {
                        if (t != null) Image(t, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
        AddReferenceButton(controller)
        SmallIcon(Icons.Filled.Contrast, stringResource(R.string.ref_gray), selected = gray, enabled = active != null) { refs.toggleGray() }
        SmallIcon(Icons.Filled.Flip, stringResource(R.string.ref_flip), selected = flip, enabled = active != null) { refs.toggleFlip() }
        Box {
            SmallIcon(Icons.Filled.MoreVert, stringResource(R.string.ref_more), enabled = active != null) { menuOpen = true }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                val a = active
                if (a != null && !a.canvas) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ref_place)) },
                        onClick = { menuOpen = false; refs.placeOnCanvas(a.id) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ref_as_layer)) },
                        onClick = { menuOpen = false; refs.importAsLayer(a.id) },
                    )
                }
                if (a != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ref_remove)) },
                        leadingIcon = { Icon(Icons.Filled.Delete, null) },
                        onClick = { menuOpen = false; refs.remove(a.id) },
                    )
                }
            }
        }
        SmallIcon(Icons.Filled.Close, stringResource(R.string.ref_close)) { refs.setOpen(false) }
    }
}

/** The picture: fingers zoom and move it, the pen picks a color (with the loupe). */
@Composable
private fun ReferenceImage(controller: CanvasController, item: RefItem, gray: Boolean, flip: Boolean) {
    val refs = controller.refs
    val images by refs.images.collectAsState()
    val canvasImage by refs.canvasImage.collectAsState()
    LaunchedEffect(item.id) { if (!item.canvas) refs.ensureImage(item.id) }
    val bmp: Bitmap? = if (item.canvas) canvasImage else images[item.id]
    if (bmp == null) {
        Text(
            stringResource(R.string.ref_loading),
            color = CanvasColors.IconDim,
            modifier = Modifier.fillMaxSize().padding(24.dp),
            textAlign = TextAlign.Center,
        )
        return
    }
    val img = remember(bmp) { bmp.asImageBitmap() }
    // view of this picture (kept while the tab is shown)
    var zoom by remember(item.id) { mutableFloatStateOf(1f) }
    var panX by remember(item.id) { mutableFloatStateOf(0f) }
    var panY by remember(item.id) { mutableFloatStateOf(0f) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    fun colorAt(p: Offset): Int? {
        val px = RefGeometry.imagePixel(
            p.x, p.y, boxSize.width.toFloat(), boxSize.height.toFloat(), bmp.width, bmp.height, zoom, panX, panY, flip,
        ) ?: return null
        val c = bmp.getPixel(px[0], px[1])
        if (!gray) return c
        val l = (0.213f * android.graphics.Color.red(c) + 0.715f * android.graphics.Color.green(c) +
            0.072f * android.graphics.Color.blue(c)).roundToInt().coerceIn(0, 255)
        return android.graphics.Color.argb(255, l, l, l)
    }

    Canvas(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF2A2A2E))
            .onGloballyPositioned { origin = it.positionInRoot(); boxSize = it.size }
            .pointerInput(bmp, flip, gray) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.type == PointerType.Stylus || down.type == PointerType.Eraser) {
                        // pen: pick a color, the loupe follows the pen
                        down.consume()
                        var last = colorAt(down.position)
                        last?.let { controller.updateLoupe(Loupe(origin.x + down.position.x, origin.y + down.position.y, it)) }
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            if (!c.pressed) break
                            val col = colorAt(c.position)
                            if (col != null) {
                                last = col
                                controller.updateLoupe(Loupe(origin.x + c.position.x, origin.y + c.position.y, col))
                            }
                        }
                        val picked = last
                        if (picked != null) refs.pickColor(picked) else controller.updateLoupe(null)
                    } else {
                        // fingers: zoom and move the view
                        do {
                            val ev = awaitPointerEvent()
                            val z = ev.calculateZoom()
                            val pan = ev.calculatePan()
                            val c = ev.calculateCentroid(useCurrent = true)
                            if (c != Offset.Unspecified && (z != 1f || pan != Offset.Zero)) {
                                val r = RefGeometry.zoomPan(
                                    boxSize.width.toFloat(), boxSize.height.toFloat(), bmp.width, bmp.height,
                                    zoom, panX, panY, z, c.x, c.y, pan.x, pan.y,
                                )
                                zoom = r[0]; panX = r[1]; panY = r[2]
                            }
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        } while (ev.changes.any { it.pressed })
                    }
                }
            },
    ) {
        val base = RefGeometry.fitScale(bmp.width, bmp.height, size.width, size.height)
        val s = base * zoom
        val left = (size.width - bmp.width * s) / 2f + panX
        val topY = (size.height - bmp.height * s) / 2f + panY
        withTransform({
            translate(left, topY)
            scale(s, s, pivot = Offset.Zero)
            if (flip) scale(-1f, 1f, pivot = Offset(bmp.width / 2f, bmp.height / 2f))
        }) {
            drawImage(
                img,
                dstSize = IntSize(bmp.width, bmp.height),
                colorFilter = if (gray) grayFilter else null,
                filterQuality = FilterQuality.Medium,
            )
        }
    }
}

/** Controls of the template placed on the canvas. */
@Composable
fun TemplateBar(controller: CanvasController, modifier: Modifier) {
    val refs = controller.refs
    val state by refs.state.collectAsState()
    val adjusting by refs.adjusting.collectAsState()
    val o = state.overlay ?: return
    Surface(
        color = CanvasColors.Panel,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, CanvasColors.PanelBorder),
        modifier = modifier,
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ref_template), color = CanvasColors.Icon, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp))
            SmallIcon(
                if (o.visible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                stringResource(R.string.ref_template_show),
            ) { refs.toggleOverlayVisible() }
            Slider(
                value = o.opacity,
                onValueChange = { refs.setOverlayOpacity(it) },
                valueRange = 0.05f..1f,
                enabled = o.visible,
                modifier = Modifier.width(130.dp),
            )
            SmallIcon(Icons.Filled.Contrast, stringResource(R.string.ref_gray), selected = o.gray, enabled = o.visible) { refs.toggleOverlayGray() }
            SmallIcon(Icons.Filled.Flip, stringResource(R.string.ref_flip), enabled = o.visible) { refs.flipOverlay() }
            SmallIcon(Icons.Filled.OpenWith, stringResource(R.string.ref_template_adjust), selected = adjusting, enabled = o.visible) {
                refs.setAdjusting(!adjusting)
            }
            SmallIcon(Icons.Filled.Delete, stringResource(R.string.ref_remove)) { refs.removeOverlay() }
        }
    }
}

/** Hint while the template is being moved, with a button to finish. */
@Composable
fun TemplateAdjustHint(controller: CanvasController, modifier: Modifier) {
    val adjusting by controller.refs.adjusting.collectAsState()
    if (!adjusting) return
    Surface(color = Color(0xE6202024), shape = RoundedCornerShape(20.dp), modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 18.dp, end = 6.dp)) {
            Text(stringResource(R.string.ref_template_adjust_hint), color = Color.White, fontSize = 14.sp)
            TextButton(onClick = { controller.refs.setAdjusting(false) }) {
                Text(stringResource(R.string.ref_template_done))
            }
        }
    }
}
