package com.hannes.canvas.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.BuildConfig
import com.hannes.canvas.R
import com.hannes.canvas.input.PressureCurve
import com.hannes.canvas.settings.AppLanguage
import com.hannes.canvas.settings.LocaleHelper
import com.hannes.canvas.settings.PenAction
import com.hannes.canvas.settings.PenGesture
import com.hannes.canvas.settings.SettingsRepository
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(repo: SettingsRepository, onBack: () -> Unit, onOpenButtonTest: () -> Unit) {
    BackHandler(onBack = onBack)
    val s by repo.state.collectAsState()
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
                item { Section(stringResource(R.string.settings_language)) }
                item {
                    Column {
                        for (lang in AppLanguage.entries) {
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    repo.update { it.copy(language = lang) }
                                    LocaleHelper.apply(context, lang)
                                }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = s.language == lang, onClick = null)
                                Spacer(Modifier.padding(start = 12.dp))
                                Text(stringResource(lang.label))
                            }
                        }
                    }
                }

                item { Section(stringResource(R.string.settings_spen)) }
                item {
                    Text(
                        stringResource(R.string.settings_spen_hint),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                for (g in PenGesture.entries) {
                    item {
                        ActionRow(stringResource(g.label), s.actionFor(g)) { a ->
                            repo.update { it.copy(penActions = it.penActions + (g to a)) }
                        }
                    }
                }
                item {
                    SliderRow(
                        stringResource(R.string.settings_click_window, s.clickWindowMs),
                        s.clickWindowMs.toFloat(), 200f..800f, steps = 11,
                    ) { v -> repo.update { it.copy(clickWindowMs = (v / 50).roundToInt() * 50) } }
                }
                item {
                    SliderRow(
                        stringResource(R.string.settings_max_click_press, s.maxClickPressMs),
                        s.maxClickPressMs.toFloat(), 200f..1000f, steps = 15,
                    ) { v -> repo.update { it.copy(maxClickPressMs = (v / 50).roundToInt() * 50) } }
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = onOpenButtonTest).padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.button_test))
                            Text(
                                stringResource(R.string.button_test_desc),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                    }
                }

                item { Section(stringResource(R.string.settings_drawing)) }
                item {
                    Text(stringResource(R.string.pressure_curve), modifier = Modifier.padding(bottom = 8.dp))
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        PressureCurveEditor(s.pressureCurve, { c -> repo.update { it.copy(pressureCurve = c) } })
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { repo.update { it.copy(pressureCurve = PressureCurve.DEFAULT) } }) {
                                Text(stringResource(R.string.curve_linear))
                            }
                            OutlinedButton(onClick = { repo.update { it.copy(pressureCurve = PressureCurve.SOFT) } }) {
                                Text(stringResource(R.string.curve_soft))
                            }
                            OutlinedButton(onClick = { repo.update { it.copy(pressureCurve = PressureCurve.FIRM) } }) {
                                Text(stringResource(R.string.curve_firm))
                            }
                            Text(
                                stringResource(R.string.pressure_curve_hint),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item { PenTestPad() }
                item {
                    SwitchRow(stringResource(R.string.settings_prediction), stringResource(R.string.settings_prediction_desc), s.motionPrediction) { v ->
                        repo.update { it.copy(motionPrediction = v) }
                    }
                }
                item {
                    SwitchRow(stringResource(R.string.settings_one_finger_pan), null, s.oneFingerPan) { v ->
                        repo.update { it.copy(oneFingerPan = v) }
                    }
                }
                item {
                    SwitchRow(stringResource(R.string.settings_finger_taps), stringResource(R.string.settings_finger_taps_desc), s.fingerTapGestures) { v ->
                        repo.update { it.copy(fingerTapGestures = v) }
                    }
                }

                item { Section(stringResource(R.string.settings_interface)) }
                item {
                    SwitchRow(stringResource(R.string.settings_sidebar_right), null, s.sidebarRight) { v ->
                        repo.update { it.copy(sidebarRight = v) }
                    }
                }
                item {
                    SwitchRow(stringResource(R.string.settings_feedback), null, s.showFeedback) { v ->
                        repo.update { it.copy(showFeedback = v) }
                    }
                }
                item {
                    Section(stringResource(R.string.settings_about))
                    Text(stringResource(R.string.version, BuildConfig.VERSION_NAME))
                    Spacer(Modifier.height(48.dp))
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Column(Modifier.padding(top = 24.dp, bottom = 8.dp)) {
        Text(title, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        HorizontalDivider()
    }
}

@Composable
private fun ActionRow(label: String, value: PenAction, onSelect: (PenAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) {
                Text(stringResource(value.label))
                Icon(Icons.Filled.ArrowDropDown, null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (a in PenAction.entries) {
                    DropdownMenuItem(
                        text = { Text(stringResource(a.label)) },
                        onClick = { open = false; onSelect(a) },
                        modifier = if (a == value) Modifier.background(MaterialTheme.colorScheme.surfaceVariant) else Modifier,
                    )
                }
            }
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label)
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
private fun SwitchRow(label: String, desc: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (desc != null) {
                Text(desc, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
