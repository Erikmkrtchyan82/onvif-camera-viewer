package com.onvifviewer.ui

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.onvifviewer.player.PlayerState
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveViewScreen(cameraId: String, onBack: () -> Unit) {
    val vm = appViewModel(key = "live-$cameraId") { LiveViewModel(it, cameraId) }
    val camera by vm.camera.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val playerState by vm.player.state.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val selected by vm.selectedProfile.collectAsStateWithLifecycle()
    val ptz by vm.ptz.collectAsStateWithLifecycle()
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var overlayVisible by remember { mutableStateOf(true) }

    // Stop the stream in the background, reconnect (fresh stream URI) on return.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vm.onBackground()
                Lifecycle.Event.ON_START -> vm.onForeground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    FullscreenEffect(fullscreen)
    BackHandler(enabled = fullscreen) { fullscreen = false }

    Scaffold(
        topBar = {
            if (!fullscreen) TopAppBar(
                title = { Text(camera?.displayName ?: "Live view") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (profiles.size > 1) {
                        var open by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { open = true }) { Icon(Icons.Filled.HighQuality, "Stream quality") }
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                profiles.forEach { p ->
                                    DropdownMenuItem(
                                        text = { Text((if (p == selected) "✓ " else "") + p.label) },
                                        onClick = { open = false; vm.selectProfile(p) },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        containerColor = if (fullscreen) Color.Black else MaterialTheme.colorScheme.background,
    ) { padding ->
        // Same tree shape in both modes so the video surface isn't recreated on toggle.
        Column(
            Modifier.fillMaxSize()
                .then(if (fullscreen) Modifier else Modifier.padding(padding))
                .then(if (fullscreen) Modifier else Modifier.verticalScroll(rememberScrollState())),
        ) {
            Box(
                (if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    .background(Color.Black)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { overlayVisible = !overlayVisible },
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    factory = { ctx -> VLCVideoLayout(ctx).apply { keepScreenOn = true } },
                    modifier = Modifier.fillMaxSize(),
                    update = { vm.player.attach(it) },
                    onRelease = { vm.player.detach(it) },
                )
                VideoStatusOverlay(live, playerState, onReconnect = vm::connect)

                if (fullscreen && overlayVisible) {
                    FilledTonalIconButton(
                        onClick = { fullscreen = false },
                        modifier = Modifier.align(Alignment.TopStart).padding(16.dp),
                    ) { Icon(Icons.Filled.FullscreenExit, "Exit fullscreen") }
                    if (ptz.support == PtzSupport.Supported) {
                        PtzPad(
                            enabled = true,
                            moving = ptz.moving,
                            onMove = vm::ptzStart,
                            onStop = vm::ptzStop,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                            buttonSize = 44.dp,
                            translucent = true,
                        )
                    }
                }
            }

            if (!fullscreen) {
                PlaybackControls(
                    playerState = playerState,
                    onPlay = vm::resume,
                    onPause = vm::pause,
                    onReconnect = vm::connect,
                    onFullscreen = { fullscreen = true; overlayVisible = true },
                )
                PtzSection(ptz, vm)
            }
        }
    }
}

@Composable
private fun VideoStatusOverlay(live: LiveState, playerState: PlayerState, onReconnect: () -> Unit) {
    val textColor = Color.White
    when {
        live is LiveState.Failed -> Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(live.message, color = textColor, textAlign = TextAlign.Center)
            Button(onClick = onReconnect) {
                Icon(Icons.Filled.Refresh, null)
                Spacer(Modifier.width(8.dp))
                Text("Reconnect")
            }
        }
        live is LiveState.Connecting -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = textColor)
            Spacer(Modifier.height(12.dp))
            Text(live.step, color = textColor)
        }
        playerState is PlayerState.Buffering -> CircularProgressIndicator(color = textColor)
        playerState == PlayerState.Paused -> Text("Paused", color = textColor)
    }
}

@Composable
private fun PlaybackControls(
    playerState: PlayerState,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onReconnect: () -> Unit,
    onFullscreen: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        if (playerState == PlayerState.Playing) {
            IconButton(onClick = onPause) { Icon(Icons.Filled.Pause, "Pause") }
        } else {
            IconButton(onClick = onPlay) { Icon(Icons.Filled.PlayArrow, "Play") }
        }
        IconButton(onClick = onReconnect) { Icon(Icons.Filled.Refresh, "Reconnect") }
        IconButton(onClick = onFullscreen) { Icon(Icons.Filled.Fullscreen, "Fullscreen") }
    }
}

@Composable
private fun PtzSection(ptz: PtzUi, vm: LiveViewModel) {
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Pan / tilt / zoom", style = MaterialTheme.typography.titleSmall)
        when (val s = ptz.support) {
            PtzSupport.Checking -> Text("Checking PTZ support…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            is PtzSupport.Unsupported -> Text(
                "PTZ not supported on this camera (${s.reason})",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            PtzSupport.Supported -> {
                PtzPad(enabled = true, moving = ptz.moving, onMove = vm::ptzStart, onStop = vm::ptzStop)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Speed", Modifier.width(56.dp))
                    Slider(
                        value = ptz.speed,
                        onValueChange = vm::setPtzSpeed,
                        valueRange = 0.1f..1f,
                        modifier = Modifier.weight(1f),
                    )
                    Text(String.format(Locale.US, "%.1f", ptz.speed), Modifier.width(36.dp))
                }
                ptz.status?.let { st ->
                    Text(
                        String.format(
                            Locale.US, "Position  pan %.2f · tilt %.2f · zoom %.2f%s",
                            st.pan ?: 0f, st.tilt ?: 0f, st.zoom ?: 0f,
                            if (st.isMoving) " · moving" else "",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ptz.error?.let { Text("PTZ error: $it", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/** Hides system bars and locks landscape while fullscreen. */
@Composable
private fun FullscreenEffect(fullscreen: Boolean) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(fullscreen) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (fullscreen) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}
