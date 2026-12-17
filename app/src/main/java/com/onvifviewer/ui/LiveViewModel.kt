package com.onvifviewer.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.onvifviewer.AppContainer
import com.onvifviewer.data.Camera
import com.onvifviewer.onvif.MediaProfile
import com.onvifviewer.onvif.OnvifClient
import com.onvifviewer.onvif.PtzStatus
import com.onvifviewer.player.PlayerState
import com.onvifviewer.player.VlcPlayerHolder
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

sealed interface LiveState {
    data class Connecting(val step: String) : LiveState
    data object Streaming : LiveState
    data class Failed(val message: String) : LiveState
}

sealed interface PtzSupport {
    data object Checking : PtzSupport
    data object Supported : PtzSupport
    data class Unsupported(val reason: String) : PtzSupport
}

data class PtzUi(
    val support: PtzSupport = PtzSupport.Checking,
    val moving: Boolean = false,
    val status: PtzStatus? = null,
    val error: String? = null,
)

class LiveViewModel(private val container: AppContainer, private val cameraId: String) : ViewModel() {

    val player = VlcPlayerHolder(container.app)

    private val _camera = MutableStateFlow<Camera?>(null)
    val camera: StateFlow<Camera?> = _camera.asStateFlow()

    private val _live = MutableStateFlow<LiveState>(LiveState.Connecting("Loading camera…"))
    val live: StateFlow<LiveState> = _live.asStateFlow()

    private val _profiles = MutableStateFlow<List<MediaProfile>>(emptyList())
    val profiles: StateFlow<List<MediaProfile>> = _profiles.asStateFlow()

    private val _selectedProfile = MutableStateFlow<MediaProfile?>(null)
    val selectedProfile: StateFlow<MediaProfile?> = _selectedProfile.asStateFlow()

    private val _ptz = MutableStateFlow(PtzUi())
    val ptz: StateFlow<PtzUi> = _ptz.asStateFlow()

    private var client: OnvifClient? = null
    private var connectJob: Job? = null
    private var ptzChecked = false
    private var wantPlaying = true
    private var inBackground = false

    private val ptzMutex = Mutex()
    private var moveJob: Job? = null
    private var ptzToken: String? = null

    init {
        connect()
        // Surface stream drops (camera rebooted, Wi-Fi/tailnet path gone) as a reconnectable state.
        viewModelScope.launch {
            player.state.collect { s ->
                if (_live.value == LiveState.Streaming && (s == PlayerState.Error || s == PlayerState.Ended)) {
                    _live.value = LiveState.Failed("Stream lost — camera unreachable or stream ended")
                }
            }
        }
    }

    /** (Re)connect: always re-fetch the stream URI rather than reusing a cached one. */
    fun connect() {
        connectJob?.cancel()
        wantPlaying = true
        connectJob = viewModelScope.launch {
            try {
                val cam = _camera.value ?: container.repository.get(cameraId)
                    ?: run { _live.value = LiveState.Failed("Camera not found"); return@launch }
                _camera.value = cam
                val c = client ?: container.onvifClient(cam).also { client = it }

                if (_profiles.value.isEmpty()) {
                    _live.value = LiveState.Connecting("Fetching profiles…")
                    val list = c.getProfiles()
                    _profiles.value = list
                    if (_selectedProfile.value == null) _selectedProfile.value = list.first()
                    ptzToken = (list.firstOrNull { it.hasPtzConfiguration } ?: list.first()).token
                }
                if (!ptzChecked) {
                    ptzChecked = true
                    checkPtz(c)
                }

                _live.value = LiveState.Connecting("Requesting stream…")
                val uri = c.getStreamUri(_selectedProfile.value!!.token)

                _live.value = LiveState.Connecting("Connecting to stream…")
                player.play(uri.uri, cam.rtspOverTcp)
                val result = withTimeoutOrNull(cam.timeoutSeconds * 1000L + 3000) {
                    player.state.first {
                        it == PlayerState.Playing || it == PlayerState.Error || it == PlayerState.Ended
                    }
                }
                _live.value = when (result) {
                    PlayerState.Playing -> LiveState.Streaming
                    null -> {
                        player.stop()
                        LiveState.Failed("Camera unreachable — video didn't start within ${cam.timeoutSeconds + 3}s")
                    }
                    else -> LiveState.Failed("The player couldn't open the camera's RTSP stream")
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                _live.value = LiveState.Failed(e.userMessage())
            }
        }
    }

    fun selectProfile(profile: MediaProfile) {
        if (profile == _selectedProfile.value) return
        _selectedProfile.value = profile
        connect()
    }

    fun pause() {
        wantPlaying = false
        player.pause()
    }

    fun resume() {
        wantPlaying = true
        if (player.state.value == PlayerState.Paused) player.resume() else connect()
    }

    fun onBackground() {
        inBackground = true
        connectJob?.cancel()
        if (_ptz.value.moving) ptzStop()
        player.stop()
        player.suspendViews()
    }

    fun onForeground() {
        if (!inBackground) return
        inBackground = false
        player.resumeViews()
        if (wantPlaying) connect()
    }

    // ------------------------------------------------------------------- PTZ

    private fun checkPtz(c: OnvifClient) {
        viewModelScope.launch {
            val support = try {
                if (c.getPtzNodes().isNotEmpty()) PtzSupport.Supported
                else PtzSupport.Unsupported("Camera reports no PTZ node")
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                PtzSupport.Unsupported(e.userMessage())
            }
            _ptz.update { it.copy(support = support) }
        }
    }

    /**
     * Button pressed: ContinuousMove, re-sent every [REPEAT_MS] so a long hold outlasts the
     * camera's own PT5S timeout, capped at [MAX_HOLD_MS] as a safety net.
     * Commands go through [ptzMutex] on the app scope so a Stop is never reordered
     * ahead of a Move and is never cancelled by leaving the screen.
     */
    fun ptzStart(pan: Float, tilt: Float) {
        val c = client ?: return
        val token = ptzToken ?: return
        _ptz.update { it.copy(moving = true, error = null) }
        moveJob?.cancel()
        moveJob = viewModelScope.launch {
            withTimeoutOrNull(MAX_HOLD_MS) {
                while (true) {
                    // The camera ignores the velocity magnitude (fixed motor speed); only the sign matters.
                    sendPtz { c.ptzContinuousMove(token, pan * SPEED, tilt * SPEED, 0f) }
                    delay(REPEAT_MS)
                }
            }
            ptzStop()
        }
    }

    fun ptzStop() {
        moveJob?.cancel()
        moveJob = null
        val c = client ?: return
        val token = ptzToken ?: return
        sendPtz { c.ptzStop(token) }
        _ptz.update { it.copy(moving = false) }
        viewModelScope.launch {
            delay(400)
            ptzMutex.withLock {
                runCatching { c.getPtzStatus(token) }.getOrNull()
            }?.let { st -> _ptz.update { it.copy(status = st) } }
        }
    }

    private fun sendPtz(block: suspend () -> Unit) {
        container.appScope.launch {
            ptzMutex.withLock {
                try {
                    block()
                } catch (e: Exception) {
                    e.rethrowIfCancellation()
                    _ptz.update { it.copy(error = e.userMessage()) }
                }
            }
        }
    }

    override fun onCleared() {
        if (_ptz.value.moving) ptzStop()
        player.release()
    }

    private companion object {
        const val SPEED = 0.5f
        const val REPEAT_MS = 3_000L
        const val MAX_HOLD_MS = 30_000L
    }
}
