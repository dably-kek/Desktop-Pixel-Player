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
    val query: String = "",
    val searchStatus: SearchStatus = SearchStatus.IDLE,
    val searchMessage: String? = null,
    val tracks: List<TrackUiModel> = demoTracks(),
    val selectedIndex: Int = 0,
    val resolve: ResolveUiState = ResolveUiState(),
    val isBusy: Boolean = false,
) {
    val selectedTrack: TrackUiModel? get() = tracks.getOrNull(selectedIndex)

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
