package com.onvifviewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.SouthEast
import androidx.compose.material.icons.filled.SouthWest
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private data class Dir(val icon: ImageVector, val label: String, val pan: Float, val tilt: Float)

// The XM530 camera's pan axis is reversed vs. the ONVIF convention (+x = right),
// verified on the real device: positive pan turns the view left.
private const val LEFT = 1f
private const val RIGHT = -1f

private val GRID = listOf(
    listOf(
        Dir(Icons.Filled.NorthWest, "Up-left", LEFT, 1f),
        Dir(Icons.Filled.KeyboardArrowUp, "Up", 0f, 1f),
        Dir(Icons.Filled.NorthEast, "Up-right", RIGHT, 1f),
    ),
    listOf(
        Dir(Icons.Filled.KeyboardArrowLeft, "Left", LEFT, 0f),
        null,
        Dir(Icons.Filled.KeyboardArrowRight, "Right", RIGHT, 0f),
    ),
    listOf(
        Dir(Icons.Filled.SouthWest, "Down-left", LEFT, -1f),
        Dir(Icons.Filled.KeyboardArrowDown, "Down", 0f, -1f),
        Dir(Icons.Filled.SouthEast, "Down-right", RIGHT, -1f),
    ),
)

/**
 * 8-way pan/tilt pad. Press = start moving, release = stop.
 * [onMove] receives (pan, tilt) unit directions.
 */
@Composable
fun PtzPad(
    enabled: Boolean,
    moving: Boolean,
    onMove: (Float, Float) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    buttonSize: Dp = 52.dp,
    translucent: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GRID.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { d ->
                    if (d == null) {
                        Box(Modifier.size(buttonSize), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.size(10.dp).clip(CircleShape).background(
                                    if (moving) Color(0xFF43A047) else Color(0xFF9E9E9E),
                                ),
                            )
                        }
                    } else {
                        HoldButton(d.icon, d.label, enabled, buttonSize, translucent,
                            onPress = { onMove(d.pan, d.tilt) }, onRelease = onStop)
                    }
                }
            }
        }
    }
}

@Composable
private fun HoldButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    size: Dp,
    translucent: Boolean,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val bg = when {
        !enabled -> scheme.surfaceVariant.copy(alpha = 0.4f)
        pressed -> scheme.primary
        translucent -> Color.Black.copy(alpha = 0.45f)
        else -> scheme.secondaryContainer
    }
    val fg = when {
        !enabled -> scheme.onSurfaceVariant.copy(alpha = 0.4f)
        pressed -> scheme.onPrimary
        translucent -> Color.White
        else -> scheme.onSecondaryContainer
    }
    Box(
        Modifier.size(size).clip(CircleShape).background(bg)
            .semantics { contentDescription = label }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(onPress = {
                    pressed = true
                    onPress()
                    try {
                        tryAwaitRelease()
                    } finally {
                        pressed = false
                        onRelease()
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = fg)
    }
}
