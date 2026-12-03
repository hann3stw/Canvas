package com.hannes.canvas.ui

import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.input.PenEventHub
import com.hannes.canvas.input.StylusButtonDetector
import com.hannes.canvas.settings.SettingsRepository
import com.hannes.canvas.ui.theme.CanvasColors
import java.util.Locale

private fun actionName(a: Int): String = when (a) {
    StylusButtonDetector.SAMSUNG_PEN_DOWN -> "SPEN_DOWN(211)"
    StylusButtonDetector.SAMSUNG_PEN_UP -> "SPEN_UP(212)"
    StylusButtonDetector.SAMSUNG_PEN_MOVE -> "SPEN_MOVE(213)"
    else -> MotionEvent.actionToString(a).removePrefix("ACTION_")
}

private fun buttonsName(bs: Int): String {
    if (bs == 0) return "-"
    val parts = ArrayList<String>()
    if (bs and MotionEvent.BUTTON_STYLUS_PRIMARY != 0) parts += "STYLUS_PRIMARY"
    if (bs and MotionEvent.BUTTON_STYLUS_SECONDARY != 0) parts += "STYLUS_SECONDARY"
    if (bs and MotionEvent.BUTTON_PRIMARY != 0) parts += "PRIMARY"
    if (bs and MotionEvent.BUTTON_SECONDARY != 0) parts += "SECONDARY"
    if (bs and MotionEvent.BUTTON_TERTIARY != 0) parts += "TERTIARY"
    return parts.joinToString("|").ifEmpty { "0x" + Integer.toHexString(bs) }
}

private fun toolName(t: Int) = when (t) {
    MotionEvent.TOOL_TYPE_STYLUS -> "STYLUS"
    MotionEvent.TOOL_TYPE_ERASER -> "ERASER"
    MotionEvent.TOOL_TYPE_FINGER -> "FINGER"
    MotionEvent.TOOL_TYPE_MOUSE -> "MOUSE"
    else -> "T$t"
}

/** Shows which S Pen events reach the app (Air Command may intercept hover clicks). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ButtonTestScreen(hub: PenEventHub, repo: SettingsRepository, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val log = remember { mutableStateListOf<String>() }
    var buttonDown by remember { mutableStateOf(false) }
    var lastGesture by remember { mutableStateOf<Int?>(null) }
    var gestureSeq by remember { mutableStateOf(0) }
    var moves by remember { mutableStateOf(0) }

    val gestureSingle = R.string.gesture_single
    val gestureDouble = R.string.gesture_double
    val gestureTriple = R.string.gesture_triple

    DisposableEffect(hub) {
        val detector = StylusButtonDetector(
            listener = object : StylusButtonDetector.Listener {
                override fun onClicks(count: Int) {
                    lastGesture = when (count) {
                        1 -> gestureSingle
                        2 -> gestureDouble
                        else -> gestureTriple
                    }
                    gestureSeq++
                }
            },
            clickWindowMs = { repo.current.clickWindowMs.toLong() },
            maxClickPressMs = { repo.current.maxClickPressMs.toLong() },
        )
        var lastButtons = -1
        fun add(line: String) {
            log.add(0, line)
            if (log.size > 80) log.removeAt(log.size - 1)
        }
        hub.stylusSink = { e ->
            val a = e.actionMasked
            val down = StylusButtonDetector.isButtonDown(e)
            buttonDown = down
            if (a == MotionEvent.ACTION_DOWN || a == StylusButtonDetector.SAMSUNG_PEN_DOWN) {
                if (detector.onPenDown(e)) {
                    lastGesture = R.string.gesture_hold
                    gestureSeq++
                }
            } else {
                val touching = a == MotionEvent.ACTION_MOVE || a == StylusButtonDetector.SAMSUNG_PEN_MOVE ||
                    a == MotionEvent.ACTION_POINTER_DOWN
                detector.onStylusEvent(e, touching)
            }
            val isMove = a == MotionEvent.ACTION_MOVE || a == MotionEvent.ACTION_HOVER_MOVE ||
                a == StylusButtonDetector.SAMSUNG_PEN_MOVE
            if (isMove && e.buttonState == lastButtons) {
                moves++
            } else {
                lastButtons = e.buttonState
                add(
                    String.format(
                        Locale.US, "%-18s tool=%-7s buttons=%-16s p=%.2f",
                        actionName(a), toolName(e.getToolType(0)), buttonsName(e.buttonState), e.pressure
                    )
                )
            }
        }
        hub.keySink = { k ->
            add("KEY ${KeyEvent.keyCodeToString(k.keyCode)} ${if (k.action == KeyEvent.ACTION_DOWN) "DOWN" else "UP"}")
        }
        onDispose {
            detector.reset()
            hub.stylusSink = null
            hub.keySink = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.button_test)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                },
                actions = { TextButton(onClick = { log.clear(); moves = 0 }) { Text(stringResource(R.string.clear)) } },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Row(Modifier.fillMaxSize().padding(pad).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.button_test_instructions), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.button_test_air_command), color = Color(0xFFFFC66D), fontSize = 13.sp)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(Color(0xFF1A1A1C), RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            stringResource(if (buttonDown) R.string.button_pressed else R.string.button_released),
                            color = if (buttonDown) CanvasColors.Accent else Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            lastGesture?.let { stringResource(R.string.detected_gesture, stringResource(it), gestureSeq) }
                                ?: stringResource(R.string.no_gesture_yet),
                            color = Color.White,
                            fontSize = 18.sp,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        Text(
                            stringResource(R.string.move_events, moves),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }
            LazyColumn(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .background(Color(0xFF101012), RoundedCornerShape(12.dp))
                    .padding(10.dp)
            ) {
                items(log) { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color(0xFFCFCFD4))
                }
            }
        }
    }
}
