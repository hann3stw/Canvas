package com.hannes.canvas.ui

import android.graphics.Color as AColor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import kotlin.math.roundToInt

private fun hsv(h: Float, s: Float, v: Float) = AColor.HSVToColor(floatArrayOf(h, s, v))

private fun toHsv(c: Int) = FloatArray(3).also { AColor.colorToHSV(c, it) }

private val paletteRows: List<List<Int>> = buildList {
    add(listOf(0xFFFFFFFF, 0xFFD9D9D9, 0xFFAFAFAF, 0xFF808080, 0xFF555555, 0xFF2B2B2B, 0xFF141418, 0xFF000000).map { it.toInt() })
    val hues = listOf(0f, 20f, 40f, 55f, 90f, 140f, 175f, 200f, 220f, 260f, 290f, 330f)
    for ((s, v) in listOf(0.35f to 1f, 0.7f to 0.95f, 0.95f to 0.85f, 0.9f to 0.55f)) {
        add(hues.map { hsv(it, s, v) })
    }
}

private val hueStops = (0..6).map { Color(hsv(it * 60f % 360f, 1f, 1f)) }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Swatch(c: Int, selected: Boolean, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(Color(c))
            .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Color(0x55FFFFFF), CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    )
}

/** Reports the touch position (clamped to the element) while the finger / pen is down. */
private fun Modifier.dragPick(onPick: (Offset, IntSize) -> Unit, onEnd: () -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        onPick(down.position, size)
        while (true) {
            val e = awaitPointerEvent()
            val ch = e.changes.firstOrNull() ?: break
            if (!ch.pressed) break
            ch.consume()
            onPick(ch.position, size)
        }
        onEnd()
    }
}

/** Color panel: compare swatch, classic (saturation/brightness square + hue), values and palettes. */
@Composable
fun ColorPopup(controller: CanvasController, onDismiss: () -> Unit) {
    val color by controller.color.collectAsState()
    val recent by controller.recentColors.collectAsState()
    val initial = remember { color }
    // Hue / saturation are kept locally: an RGB color loses its hue at black, white and gray.
    var hsvState by remember { mutableStateOf(toHsv(color)) }
    var lastSet by remember { mutableIntStateOf(color) }
    LaunchedEffect(color) {
        if (color != lastSet) {
            hsvState = toHsv(color)
            lastSet = color
        }
    }
    var tab by remember { mutableIntStateOf(controller.colorTab) }

    fun preview(h: FloatArray) {
        hsvState = h
        val c = AColor.HSVToColor(h) or 0xFF000000.toInt()
        lastSet = c
        controller.setColor(c, remember = false)
    }
    fun commit() = controller.setColor(lastSet, remember = true)
    fun set(c: Int) {
        val opaque = c or 0xFF000000.toInt()
        hsvState = toHsv(opaque)
        lastSet = opaque
        controller.setColor(opaque)
    }

    PanelPopup(onDismiss) {
        Column(Modifier.width(400.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.colors), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                // previous (tap = back) | current
                Row(Modifier.size(84.dp, 30.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(8.dp))) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(initial)).clickable { set(initial) })
                    Box(Modifier.weight(1f).fillMaxHeight().background(Color(color)))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((i, label) in listOf(R.string.color_tab_classic, R.string.color_tab_values, R.string.color_tab_palettes).withIndex()) {
                    FilterChip(
                        selected = tab == i,
                        onClick = { tab = i; controller.colorTab = i },
                        label = { Text(stringResource(label)) },
                    )
                }
            }
            when (tab) {
                0 -> Classic(hsvState, ::preview, ::commit)
                1 -> Values(hsvState, color, ::preview, ::commit, ::set)
                else -> Palettes(controller, color, ::set)
            }
            if (recent.isNotEmpty()) {
                Text(stringResource(R.string.recent_colors), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in recent) Swatch(c, c == color) { set(c) }
                }
            }
        }
    }
}

@Composable
private fun Classic(h: FloatArray, preview: (FloatArray) -> Unit, commit: () -> Unit) {
    val hue = h[0]
    // the drag handlers live across recompositions: read the latest color through this
    val cur by rememberUpdatedState(h)
    Box(
        Modifier
            .fillMaxWidth()
            .height(240.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.horizontalGradient(listOf(Color.White, Color(hsv(hue, 1f, 1f)))))
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            .dragPick({ p, size ->
                val s = (p.x / size.width).coerceIn(0f, 1f)
                val v = 1f - (p.y / size.height).coerceIn(0f, 1f)
                preview(floatArrayOf(cur[0], s, v))
            }, commit)
            .drawWithContent {
                drawContent()
                val c = Offset(h[1] * size.width, (1f - h[2]) * size.height)
                drawCircle(Color.Black.copy(alpha = 0.5f), 13.dp.toPx(), c, style = Stroke(4.dp.toPx()))
                drawCircle(Color.White, 12.dp.toPx(), c, style = Stroke(2.5.dp.toPx()))
            }
    )
    Box(
        Modifier
            .fillMaxWidth()
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(Brush.horizontalGradient(hueStops))
            .dragPick({ p, size ->
                val nh = ((p.x / size.width).coerceIn(0f, 1f) * 360f).coerceAtMost(359.9f)
                preview(floatArrayOf(nh, cur[1], cur[2]))
            }, commit)
            .drawWithContent {
                drawContent()
                val x = (hue / 360f) * size.width
                val c = Offset(x.coerceIn(size.height / 2, size.width - size.height / 2), size.height / 2)
                drawCircle(Color(hsv(hue, 1f, 1f)), size.height * 0.36f, c)
                drawCircle(Color.White, size.height * 0.42f, c, style = Stroke(2.5.dp.toPx()))
            }
    )
}

@Composable
private fun ValueSlider(label: String, value: Float, max: Float, onChange: (Float) -> Unit, onDone: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(22.dp), fontSize = 13.sp)
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onDone,
            valueRange = 0f..max,
            modifier = Modifier.weight(1f).height(32.dp),
        )
        Text(value.roundToInt().toString(), Modifier.width(36.dp), fontSize = 13.sp)
    }
}

@Composable
private fun Values(h: FloatArray, color: Int, preview: (FloatArray) -> Unit, commit: () -> Unit, set: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    ValueSlider("H", h[0], 360f, { preview(floatArrayOf(it.coerceAtMost(359.9f), h[1], h[2])) }, commit)
    ValueSlider("S", h[1] * 100f, 100f, { preview(floatArrayOf(h[0], it / 100f, h[2])) }, commit)
    ValueSlider("B", h[2] * 100f, 100f, { preview(floatArrayOf(h[0], h[1], it / 100f)) }, commit)
    val r = AColor.red(color); val g = AColor.green(color); val b = AColor.blue(color)
    ValueSlider("R", r.toFloat(), 255f, { preview(toHsv(AColor.rgb(it.roundToInt(), g, b))) }, commit)
    ValueSlider("G", g.toFloat(), 255f, { preview(toHsv(AColor.rgb(r, it.roundToInt(), b))) }, commit)
    ValueSlider("B", b.toFloat(), 255f, { preview(toHsv(AColor.rgb(r, g, it.roundToInt()))) }, commit)
    var hex by remember(color) { mutableStateOf("%06X".format(color and 0xFFFFFF)) }
    OutlinedTextField(
        value = hex,
        onValueChange = { v -> hex = v.uppercase().filter { it in "0123456789ABCDEF" }.take(6) },
        label = { Text(stringResource(R.string.color_hex)) },
        prefix = { Text("#") },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, capitalization = KeyboardCapitalization.Characters),
        keyboardActions = KeyboardActions(onDone = {
            if (hex.length == 6) set(hex.toInt(16))
            focus.clearFocus()
        }),
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Palettes(controller: CanvasController, color: Int, set: (Int) -> Unit) {
    val custom by controller.customColors.collectAsState()
    for (row in paletteRows) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (c in row) Swatch(c, c == color) { set(c) }
        }
    }
    Text(stringResource(R.string.color_my_colors), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (c in custom) Swatch(c, c == color, onLongClick = { controller.removeCustomColor(c) }) { set(c) }
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .border(1.dp, Color(0x88FFFFFF), CircleShape)
                .clickable { controller.addCustomColor(color) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Add, stringResource(R.string.color_add), Modifier.size(18.dp)) }
    }
    Text(stringResource(R.string.color_my_colors_hint), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
