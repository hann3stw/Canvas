package com.hannes.canvas.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object CanvasColors {
    val Bar = Color(0xF21A1A1C)
    val Panel = Color(0xF2242427)
    val PanelBorder = Color(0x33FFFFFF)
    val Accent = Color(0xFF3D8BFF)
    val Icon = Color(0xFFE6E6E8)
    val IconDim = Color(0xFF8A8A90)
    val Track = Color(0xFF3A3A3E)
}

private val scheme = darkColorScheme(
    primary = CanvasColors.Accent,
    onPrimary = Color.White,
    secondary = Color(0xFF8AB4FF),
    background = Color(0xFF141416),
    onBackground = Color(0xFFE6E6E8),
    surface = Color(0xFF1E1E21),
    onSurface = Color(0xFFE6E6E8),
    surfaceVariant = Color(0xFF2A2A2E),
    onSurfaceVariant = Color(0xFFB8B8BE),
    surfaceContainer = Color(0xFF232326),
    surfaceContainerHigh = Color(0xFF2A2A2E),
    outline = Color(0xFF4A4A50),
)

@Composable
fun CanvasTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
