package com.hannes.canvas.ui

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.LocalContentColor
import com.hannes.canvas.R
import com.hannes.canvas.ui.theme.CanvasColors
import kotlinx.coroutines.delay
import java.io.File

/** Full-screen timelapse player with the video options. */
@Composable
fun TimelapseScreen(controller: CanvasController) {
    val tl = controller.timelapse
    val ui by tl.ui.collectAsState()
    val s = ui ?: return
    val recording by tl.recording.collectAsState()
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler { tl.closePlayer() }

    CompositionLocalProvider(LocalContentColor provides CanvasColors.Icon) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color(0xF5111113))
                .pointerInput(Unit) {} // nothing reaches the canvas
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.timelapse), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(stringResource(R.string.timelapse_record), fontSize = 14.sp)
                Spacer(Modifier.width(8.dp))
                Switch(checked = recording, onCheckedChange = { tl.setRecording(it) })
                Box {
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, null) }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.timelapse_delete)) },
                            onClick = { menuOpen = false; confirmDelete = true },
                        )
                    }
                }
                IconButton(onClick = { tl.closePlayer() }) { Icon(Icons.Filled.Close, stringResource(R.string.ref_close)) }
            }

            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                when {
                    s.rendering -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.timelapse_preparing, (s.progress * 100).toInt()))
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.width(280.dp))
                    }
                    s.failed -> Text(stringResource(R.string.timelapse_failed), color = Color(0xFFFF8A80))
                    s.video == null -> Text(
                        stringResource(if (recording) R.string.timelapse_empty else R.string.timelapse_off_hint),
                        color = CanvasColors.IconDim,
                    )
                    else -> VideoPlayer(s.video, Modifier.fillMaxSize())
                }
            }

            if (s.recordedFrames > 0 && !s.rendering) {
                Text(
                    stringResource(R.string.timelapse_info, s.recordedFrames, formatTime(s.durationMs)),
                    fontSize = 12.sp, color = CanvasColors.IconDim,
                )
                Spacer(Modifier.height(6.dp))
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.timelapse_length), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                for (l in TimelapseLength.entries) {
                    FilterChip(
                        selected = s.length == l,
                        onClick = { tl.setLength(l) },
                        label = {
                            Text(
                                if (l == TimelapseLength.FULL) stringResource(R.string.timelapse_full)
                                else stringResource(R.string.timelapse_max, l.seconds)
                            )
                        },
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = s.hold, onCheckedChange = { tl.setHold(it) })
                Text(stringResource(R.string.timelapse_hold, TimelapseController.HOLD_SECONDS), fontSize = 14.sp)
                Spacer(Modifier.width(12.dp))
                val ready = s.video != null && !s.rendering && !s.saving
                OutlinedButton(enabled = ready, onClick = { tl.saveVideo() }) {
                    if (s.saving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.FileDownload, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export_save))
                }
                Button(enabled = ready, onClick = { tl.shareVideo() }) {
                    Icon(Icons.Filled.IosShare, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export_share))
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.timelapse_delete)) },
            text = { Text(stringResource(R.string.timelapse_delete_confirm)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; tl.deleteRecording() }) { Text(stringResource(R.string.gallery_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun formatTime(ms: Long): String {
    val s = (ms + 500) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

/** Plays [file] with play/pause and a seek bar. */
@Composable
private fun VideoPlayer(file: File, modifier: Modifier) {
    val player = remember(file) { MediaPlayer() }
    var playing by remember(file) { mutableStateOf(false) }
    var position by remember(file) { mutableIntStateOf(0) }
    var duration by remember(file) { mutableIntStateOf(0) }
    var aspect by remember(file) { mutableFloatStateOf(16f / 9f) }
    var dragging by remember(file) { mutableStateOf<Float?>(null) }

    DisposableEffect(player) {
        try {
            player.setDataSource(file.path)
            player.setOnPreparedListener {
                duration = it.duration
                it.start()
                playing = true
            }
            player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) aspect = w.toFloat() / h }
            player.setOnCompletionListener {
                playing = false
                position = duration
            }
            player.prepareAsync()
        } catch (e: Exception) {
            android.util.Log.w("Timelapse", "player failed", e)
        }
        onDispose { player.release() }
    }
    LaunchedEffect(player, playing) {
        while (playing) {
            if (dragging == null) position = try { player.currentPosition } catch (e: Exception) { 0 }
            delay(40)
        }
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            var surface: Surface? = null
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                surface = Surface(st).also { s -> try { player.setSurface(s) } catch (_: Exception) {} }
                            }
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                try { player.setSurface(null) } catch (_: Exception) {}
                                surface?.release()
                                return true
                            }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                },
                modifier = Modifier.aspectRatio(aspect),
            )
        }
        Row(Modifier.widthIn(max = 900.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = {
                try {
                    if (playing) {
                        player.pause()
                        playing = false
                    } else {
                        if (position >= duration - 50) player.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
                        player.start()
                        playing = true
                    }
                } catch (_: Exception) {}
            }) {
                Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null, Modifier.size(30.dp))
            }
            Slider(
                value = (dragging ?: position.toFloat()).coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
                valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                onValueChange = { v ->
                    dragging = v
                    try { player.seekTo(v.toLong(), MediaPlayer.SEEK_CLOSEST) } catch (_: Exception) {}
                },
                onValueChangeFinished = {
                    dragging?.let { position = it.toInt() }
                    dragging = null
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${formatTime((dragging?.toLong() ?: position.toLong()))} / ${formatTime(duration.toLong())}",
                fontSize = 13.sp,
            )
        }
    }
}
