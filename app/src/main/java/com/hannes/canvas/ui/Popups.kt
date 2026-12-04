package com.hannes.canvas.ui

import android.graphics.Color as AColor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.hannes.canvas.R
import com.hannes.canvas.ui.theme.CanvasColors

@Composable
internal fun PanelPopup(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val dy = with(density) { 52.dp.roundToPx() }
    // stay above the bottom of the screen (the content scrolls inside)
    val maxH = with(density) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp() } - 52.dp - 12.dp
    Popup(
        alignment = Alignment.TopEnd,
        offset = IntOffset(0, dy),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            color = CanvasColors.Panel,
            // light text and icons on the dark panel (a Popup does not inherit the screen's content color)
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, CanvasColors.PanelBorder),
            shadowElevation = 8.dp,
            modifier = Modifier.heightIn(max = maxH.coerceAtLeast(200.dp)),
        ) { content() }
    }
}
