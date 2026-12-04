package com.hannes.canvas.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hannes.canvas.R
import com.hannes.canvas.engine.TransformMode
import com.hannes.canvas.ui.theme.CanvasColors

@Composable
private fun TAction(icon: ImageVector, label: Int, iconRotation: Float = 0f, tint: Color = CanvasColors.Icon, onClick: () -> Unit) {
    Column(
        Modifier.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(22.dp).rotate(iconRotation), tint = tint)
        Text(stringResource(label), fontSize = 11.sp, color = CanvasColors.Icon)
    }
}

/** Modes and actions of the transform tool, at the bottom of the screen. */
@Composable
fun TransformBar(controller: CanvasController, modifier: Modifier) {
    val active by controller.transformActive.collectAsState()
    val tool by controller.tool.collectAsState()
    val mode by controller.transformMode.collectAsState()
    val uniform by controller.transformUniform.collectAsState()
    if (!active || tool != Tool.TRANSFORM) return
    Surface(
        modifier = modifier,
        color = CanvasColors.Panel,
        contentColor = CanvasColors.Icon,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, CanvasColors.PanelBorder),
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val modes = listOf(
                    TransformMode.FREE to R.string.transform_free,
                    TransformMode.DISTORT to R.string.transform_distort,
                    TransformMode.WARP to R.string.transform_warp,
                )
                for ((m, label) in modes) {
                    FilterChip(selected = m == mode, onClick = { controller.setTransformMode(m) }, label = { Text(stringResource(label)) })
                }
                if (mode == TransformMode.FREE) {
                    FilterChip(
                        selected = uniform,
                        onClick = { controller.setTransformUniform(!uniform) },
                        label = { Text(stringResource(R.string.transform_uniform)) },
                    )
                }
            }
            VerticalDivider(Modifier.height(36.dp).padding(horizontal = 6.dp))
            TAction(Icons.Filled.Flip, R.string.transform_flip_h) { controller.transformAction(TransformAction.FLIP_H) }
            TAction(Icons.Filled.Flip, R.string.transform_flip_v, iconRotation = 90f) { controller.transformAction(TransformAction.FLIP_V) }
            TAction(Icons.Filled.Rotate90DegreesCw, R.string.transform_rotate_90) { controller.transformAction(TransformAction.ROTATE_90) }
            TAction(Icons.Filled.RestartAlt, R.string.transform_reset) { controller.transformAction(TransformAction.RESET) }
            VerticalDivider(Modifier.height(36.dp).padding(horizontal = 6.dp))
            TAction(Icons.Filled.Close, R.string.transform_cancel) { controller.cancelTransform() }
            TAction(Icons.Filled.Check, R.string.transform_done, tint = CanvasColors.Accent) { controller.doneTransform() }
        }
    }
}

/** The transform box with its handles over the canvas. */
@Composable
fun TransformOverlayView(controller: CanvasController) {
    val o by controller.transformOverlay.collectAsState()
    val ov = o ?: return
    Canvas(Modifier.fillMaxSize()) {
        fun poly(pts: List<Offset>, closed: Boolean): Path = Path().apply {
            if (pts.isEmpty()) return@apply
            moveTo(pts[0].x, pts[0].y)
            for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
            if (closed) close()
        }
        val dark = Color(0xFF202024)
        val accent = Color(0xFF4C8DFF)
        val outline = poly(ov.outline, closed = true)
        drawPath(outline, dark.copy(alpha = 0.6f), style = Stroke(width = 3.dp.toPx()))
        drawPath(outline, accent, style = Stroke(width = 1.5.dp.toPx()))
        for (g in ov.grid) {
            val p = poly(g, closed = false)
            drawPath(p, dark.copy(alpha = 0.5f), style = Stroke(width = 2.5.dp.toPx()))
            drawPath(p, accent.copy(alpha = 0.85f), style = Stroke(width = 1.dp.toPx()))
        }
        val from = ov.rotateFrom
        val rot = ov.rotate
        if (from != null && rot != null) {
            drawLine(accent, from, rot, strokeWidth = 1.5.dp.toPx())
            drawCircle(dark, 9.dp.toPx(), rot)
            drawCircle(Color.White, 7.dp.toPx(), rot)
            drawCircle(accent, 4.dp.toPx(), rot)
        }
        for (h in ov.handles) {
            drawCircle(dark, 8.dp.toPx(), h)
            drawCircle(Color.White, 6.5.dp.toPx(), h)
            drawCircle(accent, 4.dp.toPx(), h)
        }
    }
}
