package com.pixelplayer.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/** Safe fallback when no real audio backend is available. */
class NoopAudioPlayer(
    private val reason: String = "Аудио-бэкенд недоступен",
    override val backendName: String = "noop",
) : AudioPlayer {
    private val closed = AtomicBoolean(false)
    private val _state = MutableStateFlow(PlaybackState(status = PlaybackStatus.IDLE, message = reason))
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    override fun loadAndPlay(source: AudioSource) {
        if (closed.get()) return
        _state.value = PlaybackState(
            status = PlaybackStatus.ERROR,
            source = source,
            message = reason,
        )
    }

    override fun play() {
        if (closed.get()) return
        _state.value = _state.value.copy(status = PlaybackStatus.ERROR, message = reason)
    }

    override fun pause() {
        if (closed.get()) return
        val st = _state.value
        if (st.status == PlaybackStatus.PLAYING) _state.value = st.copy(status = PlaybackStatus.PAUSED)
    }

    override fun togglePlayPause() {
        val st = _state.value
        if (st.status == PlaybackStatus.PLAYING) pause() else play()
    }

    override fun seekToFraction(fraction: Float) {
        if (closed.get()) return
        val st = _state.value
        val dur = st.durationMs.coerceAtLeast(0L)
        val pos = (dur * fraction.coerceIn(0f, 1f)).toLong()
        _state.value = st.copy(positionMs = pos)
    }

    override fun stop() {
        if (closed.get()) return
        _state.value = PlaybackState(status = PlaybackStatus.IDLE, message = reason)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        _state.value = PlaybackState(status = PlaybackStatus.IDLE, message = reason)
    }
}
