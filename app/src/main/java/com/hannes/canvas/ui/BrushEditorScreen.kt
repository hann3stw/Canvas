package com.hannes.canvas.ui

import android.graphics.ImageDecoder
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.BrushLibrary
import com.hannes.canvas.brush.BrushPreview
import com.hannes.canvas.brush.BrushTextures
import com.hannes.canvas.brush.BuiltinBrushes
import com.hannes.canvas.brush.RotationMode
import com.hannes.canvas.brush.TextureKind
import com.hannes.canvas.brush.displayName
import com.hannes.canvas.ui.theme.CanvasColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

private enum class EditorTab(val label: Int) {
    STROKE(R.string.tab_stroke),
    SHAPE(R.string.tab_shape),
    GRAIN(R.string.tab_grain),
    MEDIUM(R.string.tab_medium),
    TAPER(R.string.tab_taper),
    DYNAMICS(R.string.tab_dynamics),
    COLOR(R.string.tab_color),
    PROPERTIES(R.string.tab_properties),
}

@Composable
fun BrushEditorScreen(library: BrushLibrary, brushId: String, onBack: () -> Unit) {
    val original = remember(brushId) { library.byId(brushId) }
    if (original == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val builtinDefault = remember(brushId) { BuiltinBrushes.all.firstOrNull { it.id == brushId } }
    var draft by remember(brushId) { mutableStateOf(original) }
    var tab by remember { mutableStateOf(EditorTab.STROKE) }

    fun close() {
        when {
            builtinDefault != null && draft == builtinDefault -> library.reset(brushId)
            draft != original -> library.update(draft)
        }
        onBack()
    }
    BackHandler { close() }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Header
            Row(
                Modifier.fillMaxWidth().height(56.dp).background(CanvasColors.Bar).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { close() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = CanvasColors.Icon)
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.editor_title), fontSize = 12.sp, color = CanvasColors.IconDim)
                    Text(draft.displayName(), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = CanvasColors.Icon)
                }
                if (builtinDefault != null && draft != builtinDefault) {
                    TextButton(onClick = { draft = builtinDefault.copy(name = draft.name) }) {
                        Text(stringResource(R.string.brush_reset))
                    }
                }
                TextButton(onClick = { close() }) { Text(stringResource(R.string.done), fontWeight = FontWeight.SemiBold) }
            }
            Row(Modifier.fillMaxSize()) {
                // Section list
                Column(
                    Modifier.width(190.dp).fillMaxHeight().background(CanvasColors.Panel).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (t in EditorTab.entries) {
                        val sel = t == tab
                        Text(
                            stringResource(t.label),
                            color = if (sel) Color.White else CanvasColors.Icon,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (sel) CanvasColors.Accent else Color.Transparent)
                                .clickable { tab = t }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight().padding(16.dp)) {
                    EditorPreview(draft)
                    Spacer(Modifier.height(12.dp))
                    Column(
                        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val set: (Brush) -> Unit = { draft = it }
                        when (tab) {
                            EditorTab.STROKE -> StrokeTab(draft, set)
                            EditorTab.SHAPE -> ShapeTab(draft, set)
                            EditorTab.GRAIN -> GrainTab(draft, set)
                            EditorTab.MEDIUM -> MediumTab(draft, set)
                            EditorTab.TAPER -> TaperTab(draft, set)
                            EditorTab.DYNAMICS -> DynamicsTab(draft, set)
                            EditorTab.COLOR -> ColorTab(draft, set)
                            EditorTab.PROPERTIES -> PropertiesTab(draft, set)
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorPreview(brush: Brush) {
    Surface(
        color = Color(0xFF1A1A1D),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, CanvasColors.PanelBorder),
        modifier = Modifier.fillMaxWidth().height(170.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val d = LocalDensity.current
            val w = with(d) { maxWidth.roundToPx() }
            val h = with(d) { maxHeight.roundToPx() }
            var img by remember { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(brush, w, h) {
                delay(30) // coalesce slider drags
                img = withContext(Dispatchers.Default) {
                    val size = brush.defaultSize.coerceIn(h * 0.06f, h * 0.42f)
                    BrushPreview.render(brush, w, h, size, brush.defaultOpacity.coerceAtLeast(0.5f)).asImageBitmap()
                }
            }
            img?.let { Image(it, stringResource(R.string.editor_preview), Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
        }
    }
}

// ------------------------------------------------------------------- tabs

@Composable
private fun StrokeTab(b: Brush, set: (Brush) -> Unit) {
    PercentSlider(R.string.param_spacing, b.spacing, 0.01f, 1f) { set(b.copy(spacing = it)) }
    PercentSlider(R.string.param_scatter, b.scatter, 0f, 1f) { set(b.copy(scatter = it)) }
    PercentSlider(R.string.param_smoothing, b.smoothing, 0f, 1f) { set(b.copy(smoothing = it)) }
    PercentSlider(R.string.param_flow, b.flow, 0.01f, 1f) { set(b.copy(flow = it)) }
    SwitchRow(R.string.param_build_up, R.string.param_build_up_desc, b.buildUp) { set(b.copy(buildUp = it)) }
}

@Composable
private fun ShapeTab(b: Brush, set: (Brush) -> Unit) {
    Label(R.string.param_shape_source)
    TexturePicker(
        kind = TextureKind.SHAPE,
        options = BrushTextures.builtinShapes,
        selected = b.shape,
        allowNone = false,
        onSelect = { set(b.copy(shape = it ?: Brush.SHAPE_ROUND)) },
    )
    Hint(R.string.import_shape_hint)
    if (b.shape == Brush.SHAPE_ROUND) {
        PercentSlider(R.string.param_hardness, b.hardness, 0f, 1f) { set(b.copy(hardness = it)) }
    }
    PercentSlider(R.string.param_roundness, b.roundness, 0.05f, 1f) { set(b.copy(roundness = it)) }
    DegreeSlider(R.string.param_angle, b.angle, 0f, 180f) { set(b.copy(angle = it)) }
    Label(R.string.param_rotation)
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (m in RotationMode.entries) {
            RadioButton(selected = b.rotationMode == m, onClick = { set(b.copy(rotationMode = m)) })
            Text(stringResource(m.label), color = CanvasColors.Icon, modifier = Modifier.padding(end = 16.dp))
        }
    }
    DegreeSlider(R.string.param_rotation_jitter, b.rotationJitter, 0f, 180f) { set(b.copy(rotationJitter = it)) }
    ValueSlider(
        stringResource(R.string.param_shape_count),
        b.shapeCount.toString(),
        (b.shapeCount - 1) / 15f,
    ) { set(b.copy(shapeCount = 1 + (it * 15f).roundToInt())) }
    if (b.shapeCount > 1) {
        PercentSlider(R.string.param_shape_count_jitter, b.shapeCountJitter, 0f, 1f) { set(b.copy(shapeCountJitter = it)) }
    }
}

@Composable
private fun GrainTab(b: Brush, set: (Brush) -> Unit) {
    Label(R.string.param_grain_source)
    TexturePicker(
        kind = TextureKind.GRAIN,
        options = BrushTextures.builtinGrains,
        selected = b.grain,
        allowNone = true,
        onSelect = { set(b.copy(grain = it)) },
    )
    if (b.grain != null) {
        PercentSlider(R.string.param_grain_scale, b.grainScale, 0.1f, 4f) { set(b.copy(grainScale = it)) }
        PercentSlider(R.string.param_grain_depth, b.grainDepth, 0f, 1f) { set(b.copy(grainDepth = it)) }
        Label(R.string.param_grain_mode)
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = !b.grainMoving, onClick = { set(b.copy(grainMoving = false)) })
            Text(stringResource(R.string.grain_texturized), color = CanvasColors.Icon, modifier = Modifier.padding(end = 16.dp))
            RadioButton(selected = b.grainMoving, onClick = { set(b.copy(grainMoving = true)) })
            Text(stringResource(R.string.grain_moving), color = CanvasColors.Icon)
        }
        DegreeSlider(R.string.param_grain_rotation, b.grainRotation, 0f, 360f) { set(b.copy(grainRotation = it)) }
        PercentSlider(R.string.param_grain_depth_jitter, b.grainDepthJitter, 0f, 1f) { set(b.copy(grainDepthJitter = it)) }
        SwitchRow(R.string.param_grain_follow, R.string.param_grain_follow_desc, b.grainFollowSize) { set(b.copy(grainFollowSize = it)) }
        SwitchRow(R.string.param_grain_offset, R.string.param_grain_offset_desc, b.grainOffsetJitter) { set(b.copy(grainOffsetJitter = it)) }
    }
}

@Composable
private fun MediumTab(b: Brush, set: (Brush) -> Unit) {
    Hint(R.string.medium_hint)
    Section(R.string.section_dry_media)
    PercentSlider(R.string.param_paper_tooth, b.paperTooth, 0f, 1f) { set(b.copy(paperTooth = it)) }
    Hint(R.string.param_paper_tooth_desc)
    PercentSlider(R.string.param_tooth_fineness, b.toothFineness, 0f, 1f) { set(b.copy(toothFineness = it)) }
    Hint(R.string.param_tooth_fineness_desc)
    SwitchRow(R.string.param_pigment_layering, R.string.param_pigment_layering_desc, b.pigmentLayering) {
        set(b.copy(pigmentLayering = it))
    }
    Section(R.string.section_wet_media)
    PercentSlider(R.string.param_wet_edges, b.wetEdges, 0f, 1f) { set(b.copy(wetEdges = it)) }
    PercentSlider(R.string.param_granulation, b.granulation, 0f, 1f) { set(b.copy(granulation = it)) }
    PercentSlider(R.string.param_pigment_variation, b.pigmentVariation, 0f, 1f) { set(b.copy(pigmentVariation = it)) }
    SwitchRow(R.string.param_transparent, R.string.param_transparent_desc, b.transparentPigment) {
        set(b.copy(transparentPigment = it))
    }
}

@Composable
private fun TaperTab(b: Brush, set: (Brush) -> Unit) {
    Hint(R.string.taper_hint)
    PercentSlider(R.string.param_taper_start, b.taperStart, 0f, 1f) { set(b.copy(taperStart = it)) }
    PercentSlider(R.string.param_taper_end, b.taperEnd, 0f, 1f) { set(b.copy(taperEnd = it)) }
    PercentSlider(R.string.param_taper_size, b.taperSize, 0f, 1f) { set(b.copy(taperSize = it)) }
    PercentSlider(R.string.param_taper_opacity, b.taperOpacity, 0f, 1f) { set(b.copy(taperOpacity = it)) }
}

@Composable
private fun ColorTab(b: Brush, set: (Brush) -> Unit) {
    Section(R.string.section_stamp_jitter)
    PercentSlider(R.string.param_hue, b.colorJitterHue, 0f, 1f) { set(b.copy(colorJitterHue = it)) }
    PercentSlider(R.string.param_saturation, b.colorJitterSaturation, 0f, 1f) { set(b.copy(colorJitterSaturation = it)) }
    PercentSlider(R.string.param_lightness, b.colorJitterLightness, 0f, 1f) { set(b.copy(colorJitterLightness = it)) }
    PercentSlider(R.string.param_darkness, b.colorJitterDarkness, 0f, 1f) { set(b.copy(colorJitterDarkness = it)) }
    Section(R.string.section_stroke_jitter)
    PercentSlider(R.string.param_hue, b.strokeJitterHue, 0f, 1f) { set(b.copy(strokeJitterHue = it)) }
    PercentSlider(R.string.param_saturation, b.strokeJitterSaturation, 0f, 1f) { set(b.copy(strokeJitterSaturation = it)) }
    PercentSlider(R.string.param_lightness, b.strokeJitterLightness, 0f, 1f) { set(b.copy(strokeJitterLightness = it)) }
    PercentSlider(R.string.param_darkness, b.strokeJitterDarkness, 0f, 1f) { set(b.copy(strokeJitterDarkness = it)) }
    Section(R.string.section_color_pressure)
    PercentSlider(R.string.param_hue, b.pressureHue, 0f, 1f) { set(b.copy(pressureHue = it)) }
    PercentSlider(R.string.param_saturation, b.pressureSaturation, 0f, 1f) { set(b.copy(pressureSaturation = it)) }
    PercentSlider(R.string.param_brightness, b.pressureBrightness, 0f, 1f) { set(b.copy(pressureBrightness = it)) }
    PercentSlider(R.string.param_secondary, b.pressureSecondary, 0f, 1f) { set(b.copy(pressureSecondary = it)) }
    Section(R.string.section_color_tilt)
    PercentSlider(R.string.param_hue, b.tiltHue, 0f, 1f) { set(b.copy(tiltHue = it)) }
    PercentSlider(R.string.param_saturation, b.tiltSaturation, 0f, 1f) { set(b.copy(tiltSaturation = it)) }
    PercentSlider(R.string.param_brightness, b.tiltBrightness, 0f, 1f) { set(b.copy(tiltBrightness = it)) }
    PercentSlider(R.string.param_secondary, b.tiltSecondary, 0f, 1f) { set(b.copy(tiltSecondary = it)) }
    Section(R.string.section_color_mixing)
    Hint(R.string.color_mixing_hint)
    PercentSlider(R.string.param_color_pickup, b.colorPickup, 0f, 1f) { set(b.copy(colorPickup = it)) }
    PercentSlider(R.string.param_color_reload, b.colorReload, 0f, 1f) { set(b.copy(colorReload = it)) }
    PercentSlider(R.string.param_color_stretch, b.colorStretch, 0f, 1f) { set(b.copy(colorStretch = it)) }
    Section(R.string.section_wet_mix)
    Hint(R.string.wet_mix_hint)
    PercentSlider(R.string.param_dilution, b.wetDilution, 0f, 1f) { set(b.copy(wetDilution = it)) }
    PercentSlider(R.string.param_charge, b.wetCharge, 0f, 1f) { set(b.copy(wetCharge = it)) }
    PercentSlider(R.string.param_pull, b.wetPull, 0f, 1f) { set(b.copy(wetPull = it)) }
    PercentSlider(R.string.param_wetness_jitter, b.wetJitter, 0f, 1f) { set(b.copy(wetJitter = it)) }
}

@Composable
private fun Section(res: Int) {
    Text(
        stringResource(res),
        color = CanvasColors.Icon,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
    )
}

@Composable
private fun DynamicsTab(b: Brush, set: (Brush) -> Unit) {
    PercentSlider(R.string.param_pressure_size, b.pressureSize, 0f, 1f) { set(b.copy(pressureSize = it)) }
    PercentSlider(R.string.param_pressure_opacity, b.pressureOpacity, 0f, 1f) { set(b.copy(pressureOpacity = it)) }
    PercentSlider(R.string.param_tilt_size, b.tiltSize, 0f, 3f) { set(b.copy(tiltSize = it)) }
    PercentSlider(R.string.param_tilt_opacity, b.tiltOpacity, 0f, 1f) { set(b.copy(tiltOpacity = it)) }
    PercentSlider(R.string.param_tilt_roundness, b.tiltRoundness, 0f, 1f) { set(b.copy(tiltRoundness = it)) }
    PercentSlider(R.string.param_size_jitter, b.sizeJitter, 0f, 1f) { set(b.copy(sizeJitter = it)) }
    PercentSlider(R.string.param_opacity_jitter, b.opacityJitter, 0f, 1f) { set(b.copy(opacityJitter = it)) }
    PercentSlider(R.string.param_speed_size, b.speedSize, 0f, 1f) { set(b.copy(speedSize = it)) }
    PercentSlider(R.string.param_speed_opacity, b.speedOpacity, 0f, 1f) { set(b.copy(speedOpacity = it)) }
}

@Composable
private fun PropertiesTab(b: Brush, set: (Brush) -> Unit) {
    val shown = b.displayName()
    OutlinedTextField(
        value = b.name.ifEmpty { shown },
        onValueChange = { set(b.copy(name = it.take(40))) },
        singleLine = true,
        label = { Text(stringResource(R.string.brush_name)) },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
    SizeSlider(R.string.param_min_size, b.minSize) {
        val v = it.coerceAtMost(b.maxSize - 1f)
        set(b.copy(minSize = v, defaultSize = b.defaultSize.coerceAtLeast(v)))
    }
    SizeSlider(R.string.param_max_size, b.maxSize) {
        val v = it.coerceAtLeast(b.minSize + 1f)
        set(b.copy(maxSize = v, defaultSize = b.defaultSize.coerceAtMost(v)))
    }
    SizeSlider(R.string.param_default_size, b.defaultSize) {
        set(b.copy(defaultSize = it.coerceIn(b.minSize, b.maxSize)))
    }
    PercentSlider(R.string.param_default_opacity, b.defaultOpacity, 0.01f, 1f) { set(b.copy(defaultOpacity = it)) }
    ValueSlider(
        stringResource(R.string.param_density),
        "×" + b.densityBoost.roundToInt(),
        (ln(b.densityBoost.coerceIn(1f, 64f)) / ln(64f)),
    ) { set(b.copy(densityBoost = 64f.pow(it).coerceIn(1f, 64f))) }
    Hint(R.string.param_density_desc)
}

// --------------------------------------------------------------- controls

@Composable
private fun Label(res: Int) {
    Text(
        stringResource(res),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun Hint(res: Int) {
    Text(stringResource(res), color = CanvasColors.IconDim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
}

@Composable
private fun ValueSlider(label: String, value: String, t: Float, onT: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(label, color = CanvasColors.Icon, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        }
        Slider(value = t.coerceIn(0f, 1f), onValueChange = onT)
    }
}

@Composable
private fun PercentSlider(label: Int, value: Float, min: Float, max: Float, onChange: (Float) -> Unit) {
    ValueSlider(
        stringResource(label),
        stringResource(R.string.value_percent, (value * 100).roundToInt()),
        (value - min) / (max - min),
    ) { onChange(min + (max - min) * it) }
}

@Composable
private fun DegreeSlider(label: Int, value: Float, min: Float, max: Float, onChange: (Float) -> Unit) {
    ValueSlider(
        stringResource(label),
        stringResource(R.string.value_degrees, value.roundToInt()),
        (value - min) / (max - min),
    ) { onChange((min + (max - min) * it).roundToInt().toFloat()) }
}

/** Logarithmic 1..1000 px. */
@Composable
private fun SizeSlider(label: Int, value: Float, onChange: (Float) -> Unit) {
    val t = (ln(max(1f, value)) / ln(1000f))
    ValueSlider(stringResource(label), stringResource(R.string.size_px, value.roundToInt()), t) {
        onChange(1000f.pow(it).coerceIn(1f, 1000f).let { v -> if (v < 10f) (v * 2).roundToInt() / 2f else v.roundToInt().toFloat() })
    }
}

@Composable
private fun SwitchRow(label: Int, desc: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(label), color = CanvasColors.Icon, fontSize = 14.sp)
            Text(stringResource(desc), color = CanvasColors.IconDim, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TexturePicker(
    kind: TextureKind,
    options: List<String>,
    selected: String?,
    allowNone: Boolean,
    onSelect: (String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val imported = remember(version) { BrushTextures.imported(kind) }
    val errorText = stringResource(R.string.error_texture_import)
    val okText = stringResource(R.string.feedback_texture_imported)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val id = withContext(Dispatchers.IO) {
                runCatching {
                    val src = ImageDecoder.createSource(context.contentResolver, uri)
                    val bmp = ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val m = max(info.size.width, info.size.height)
                        if (m > 2048) dec.setTargetSampleSize((m + 2047) / 2048)
                    }
                    BrushTextures.import(bmp, kind)
                }.getOrNull()
            }
            if (id != null) {
                version++
                onSelect(id)
                Toast.makeText(context, okText, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, errorText, Toast.LENGTH_LONG).show()
            }
        }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (allowNone) {
            TextureTile(null, selected == null, label = stringResource(R.string.grain_none)) { onSelect(null) }
        }
        for (id in options + imported) {
            val label = if (id == Brush.SHAPE_ROUND) stringResource(R.string.shape_round) else null
            TextureTile(id, selected == id, label) { onSelect(id) }
        }
        Box(
            Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, CanvasColors.PanelBorder, RoundedCornerShape(10.dp))
                .clickable {
                    launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Add, null, tint = CanvasColors.Icon)
                Text(stringResource(R.string.import_image), fontSize = 10.sp, color = CanvasColors.IconDim, lineHeight = 11.sp)
            }
        }
    }
}

@Composable
private fun TextureTile(id: String?, selected: Boolean, label: String?, onClick: () -> Unit) {
    val px = with(LocalDensity.current) { 72.dp.roundToPx() }
    var img by remember(id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(id, px) {
        if (id != null) img = withContext(Dispatchers.Default) { BrushPreview.texture(id, px)?.asImageBitmap() }
    }
    Box(
        Modifier
            .size(72.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black)
            .border(if (selected) 3.dp else 1.dp, if (selected) CanvasColors.Accent else CanvasColors.PanelBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        img?.let { Image(it, label, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
        if (label != null) {
            Text(
                label,
                fontSize = 11.sp,
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).background(Color(0x99000000)).padding(horizontal = 4.dp),
            )
        }
    }
}
