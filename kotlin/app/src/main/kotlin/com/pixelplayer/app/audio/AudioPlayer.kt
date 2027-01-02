package com.pixelplayer.app.audio

import kotlinx.coroutines.flow.StateFlow

/** Lightweight source descriptor for playback. */
sealed interface AudioSource {
    val debugName: String

    data class LocalFile(val path: String) : AudioSource {
        override val debugName: String get() = path
    }

    data class RemoteUrl(val url: String) : AudioSource {
        override val debugName: String get() = url
    }
}

enum class PlaybackStatus {
    IDLE,
    LOADING,
    PLAYING,
    PAUSED,
    BUFFERING,
    ERROR,
}

data class PlaybackState(
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val source: AudioSource? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val message: String? = null,
) {
    val isPlaying: Boolean get() = status == PlaybackStatus.PLAYING
}

/**
 * Thin playback backend contract.
 *
 * Implementations must be safe to call from the UI/controller thread and must
 * not throw from normal control methods (errors are reported via [state]).
 */
interface AudioPlayer : AutoCloseable {
    /** Stable backend id/name for UI diagnostics (e.g. "mpv", "javasound", "noop"). */
    val backendName: String

    val state: StateFlow<PlaybackState>

    /** Loads a new source and starts playback. */
    fun loadAndPlay(source: AudioSource)

    fun play()
    fun pause()
    fun togglePlayPause()
    fun seekToFraction(fraction: Float)
    fun stop()

    /** Idempotent. Releases any threads/devices/resources. */
    override fun close()
}
