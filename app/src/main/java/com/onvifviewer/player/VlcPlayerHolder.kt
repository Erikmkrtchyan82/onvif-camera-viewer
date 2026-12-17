package com.onvifviewer.player

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

sealed interface PlayerState {
    data object Idle : PlayerState
    data object Opening : PlayerState
    data class Buffering(val percent: Float) : PlayerState
    data object Playing : PlayerState
    data object Paused : PlayerState
    data object Stopped : PlayerState
    data object Ended : PlayerState
    data object Error : PlayerState
}

/**
 * Owns one LibVLC + MediaPlayer. Lives in a ViewModel so it survives rotation;
 * the video surface is attached/detached by the composable hosting [VLCVideoLayout].
 */
class VlcPlayerHolder(context: Context) {

    private val libVlc = LibVLC(context.applicationContext, arrayListOf("--no-drop-late-frames", "--no-skip-frames"))
    private val player = MediaPlayer(libVlc)
    private var attachedLayout: VLCVideoLayout? = null
    private var released = false

    private val _state = MutableStateFlow<PlayerState>(PlayerState.Idle)
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    init {
        player.setEventListener { e ->
            _state.value = when (e.type) {
                MediaPlayer.Event.Opening -> PlayerState.Opening
                // Live RTSP emits buffering ticks while playing; don't flicker the UI.
                MediaPlayer.Event.Buffering ->
                    if (_state.value == PlayerState.Playing) PlayerState.Playing
                    else PlayerState.Buffering(e.buffering)
                MediaPlayer.Event.Playing -> PlayerState.Playing
                MediaPlayer.Event.Paused -> PlayerState.Paused
                MediaPlayer.Event.Stopped ->
                    if (_state.value == PlayerState.Error) PlayerState.Error else PlayerState.Stopped
                MediaPlayer.Event.EndReached -> PlayerState.Ended
                MediaPlayer.Event.EncounteredError -> PlayerState.Error
                else -> _state.value
            }
        }
    }

    fun attach(layout: VLCVideoLayout) {
        if (released || attachedLayout === layout) return
        if (attachedLayout != null && !viewsSuspended) player.detachViews()
        attachedLayout = layout
        if (!viewsSuspended) player.attachViews(layout, null, false, false)
    }

    fun detach(layout: VLCVideoLayout) {
        if (released || attachedLayout !== layout) return
        if (!viewsSuspended) player.detachViews()
        attachedLayout = null
    }

    /**
     * Android destroys the video surface when the app goes to the background. libVLC must
     * be detached then (onStop) and re-attached on return (onStart), or it keeps rendering
     * into the dead surface and the picture stays black, even after reconnecting.
     */
    private var viewsSuspended = false

    fun suspendViews() {
        if (released || viewsSuspended) return
        if (attachedLayout != null) player.detachViews()
        viewsSuspended = true
    }

    fun resumeViews() {
        if (released || !viewsSuspended) return
        attachedLayout?.let { player.attachViews(it, null, false, false) }
        viewsSuspended = false
    }

    fun play(url: String, rtspOverTcp: Boolean, networkCachingMs: Int = 500) {
        if (released) return
        player.stop()
        _state.value = PlayerState.Opening
        val media = Media(libVlc, Uri.parse(url)).apply {
            setHWDecoderEnabled(true, false)
            addOption(":network-caching=$networkCachingMs")
            if (rtspOverTcp) addOption(":rtsp-tcp")
        }
        player.media = media
        media.release()
        player.play()
    }

    fun pause() {
        if (!released && player.isPlaying) player.pause()
    }

    fun resume() {
        if (!released && _state.value == PlayerState.Paused) player.play()
    }

    fun stop() {
        if (released) return
        player.stop()
        _state.value = PlayerState.Stopped
    }

    fun release() {
        if (released) return
        released = true
        player.setEventListener(null)
        player.stop()
        if (attachedLayout != null) player.detachViews()
        player.release()
        libVlc.release()
    }
}
