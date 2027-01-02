package com.pixelplayer.app

import com.pixelplayer.core.CoreErrorCode
import com.pixelplayer.core.CoreException

/** Lightweight UI model for a track shown in the Kotlin preview/player state. */
data class TrackUiModel(
    val id: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val artworkUrl: String = "",
    val permalink: String = "",
    val source: TrackSource = TrackSource.DEMO,
    val cachedPath: String? = null,
    val artworkPath: String? = null,
) {
    val durationLabel: String
        get() = formatDurationMs(durationMs)

    companion object {
        fun demo(index: Int, title: String, artist: String, minutes: Int, seconds: Int): TrackUiModel {
            val totalSec = minutes * 60 + seconds
            return TrackUiModel(
                id = -(index + 1L),
                title = title,
                artist = artist,
                durationMs = totalSec * 1000L,
                source = TrackSource.DEMO,
            )
        }
    }
}

enum class TrackSource { DEMO, REMOTE }

enum class BackendMode { NATIVE, FALLBACK }

enum class SearchStatus { IDLE, LOADING, SUCCESS, ERROR }

enum class ResolveStatus { IDLE, LOADING, SUCCESS, ERROR }

enum class PlaybackUiStatus { IDLE, LOADING, PLAYING, PAUSED, BUFFERING, ERROR }

data class ResolveUiState(
    val status: ResolveStatus = ResolveStatus.IDLE,
    val trackId: Long? = null,
    val url: String? = null,
    val kind: String? = null,
    val mime: String? = null,
    val message: String? = null,
)

data class PlayerUiState(
    val backendMode: BackendMode = BackendMode.FALLBACK,
    val backendReason: String? = null,
    val audioBackendName: String = "noop",
    val query: String = "",
    val searchStatus: SearchStatus = SearchStatus.IDLE,
    val searchMessage: String? = null,
    val tracks: List<TrackUiModel> = demoTracks(),
    val selectedIndex: Int = 0,
    val resolve: ResolveUiState = ResolveUiState(),
    val isBusy: Boolean = false,
    val isPlaying: Boolean = false,
    val playbackStatus: PlaybackUiStatus = PlaybackUiStatus.IDLE,
    val playbackPositionMs: Long = 0L,
    val playbackDurationMs: Long = 0L,
    val playbackMessage: String? = null,
    val scrubFraction: Float? = null,
) {
    val selectedTrack: TrackUiModel? get() = tracks.getOrNull(selectedIndex)

    val effectiveDurationMs: Long
        get() = when {
            playbackDurationMs > 0L -> playbackDurationMs
            else -> selectedTrack?.durationMs?.coerceAtLeast(0L) ?: 0L
        }

    val displayPositionMs: Long
        get() {
            val scrub = scrubFraction
            val dur = effectiveDurationMs
            return if (scrub != null && dur > 0L) {
                (dur * scrub.coerceIn(0f, 1f)).toLong()
            } else {
                playbackPositionMs.coerceIn(0L, maxOf(dur, playbackPositionMs, 0L))
            }
        }

    val progressFraction: Float
        get() {
            val dur = effectiveDurationMs
            if (dur <= 0L) return 0f
            val pos = displayPositionMs.coerceIn(0L, dur)
            return (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        }

    companion object {
        fun demoTracks(): List<TrackUiModel> = listOf(
            TrackUiModel.demo(0, "Neon Drift", "Pixel Player", 3, 24),
            TrackUiModel.demo(1, "Midnight Signal", "Synth Archive", 4, 1),
            TrackUiModel.demo(2, "Soft Static", "Low Frequency", 2, 58),
            TrackUiModel.demo(3, "Afterglow", "Glass Waves", 3, 47),
        )
    }
}

fun formatDurationMs(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000).coerceAtLeast(0)
    val m = totalSeconds / 60
    val sec = totalSeconds % 60
    return "%d:%02d".format(m, sec)
}

fun Throwable.toUiMessage(prefix: String = "Ошибка"): String = when (this) {
    is CoreException -> when (errorCode) {
        CoreErrorCode.UNAVAILABLE -> "$prefix: нативное ядро недоступно (${message ?: "fallback"})"
        CoreErrorCode.NOT_FOUND -> "$prefix: не найдено"
        CoreErrorCode.INVALID_ARGUMENT -> "$prefix: некорректный запрос"
        CoreErrorCode.INTERNAL, CoreErrorCode.PANIC, CoreErrorCode.UNKNOWN, CoreErrorCode.OK ->
            "$prefix: ${message ?: "внутренняя ошибка"}"
    }
    else -> "$prefix: ${message ?: this::class.java.simpleName}"
}
