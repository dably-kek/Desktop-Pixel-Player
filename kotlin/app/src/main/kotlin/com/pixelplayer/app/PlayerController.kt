package com.pixelplayer.app

import com.pixelplayer.app.audio.AudioPlayer
import com.pixelplayer.app.audio.AudioSource
import com.pixelplayer.app.audio.NoopAudioPlayer
import com.pixelplayer.app.audio.PlaybackStatus
import com.pixelplayer.core.CoreBridge
import com.pixelplayer.core.CoreException
import com.pixelplayer.core.FallbackCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * State/controller layer between the Compose UI and [CoreBridge].
 *
 * - No network/FFI calls on init.
 * - All bridge calls run off the UI thread.
 * - Fast search requests cancel the previous in-flight search.
 * - Errors degrade to UI state; demo tracks remain available as fallback.
 */
class PlayerController(
    private val bridge: CoreBridge,
    parentScope: CoroutineScope? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val closeBridgeOnClose: Boolean = true,
    private val audioPlayer: AudioPlayer = NoopAudioPlayer(),
    private val closeAudioOnClose: Boolean = true,
) : AutoCloseable {

    private val ownsScope = parentScope == null
    private val scope: CoroutineScope = parentScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closed = AtomicBoolean(false)
    private val searchRequestSeq = AtomicLong(0)
    private val resolveRequestSeq = AtomicLong(0)

    private var searchJob: Job? = null
    private var resolveJob: Job? = null
    private var cacheJob: Job? = null
    private var playbackPrepareJob: Job? = null

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    init {
        scope.launch {
            audioPlayer.state.collect { playback ->
                if (closed.get()) return@collect
                _state.update { st ->
                    st.copy(
                        isPlaying = playback.status == PlaybackStatus.PLAYING,
                        playbackStatus = playback.status.toUiStatus(),
                        playbackPositionMs = playback.positionMs.coerceAtLeast(0L),
                        playbackDurationMs = maxOf(st.playbackDurationMs, playback.durationMs.coerceAtLeast(0L), st.selectedTrack?.durationMs ?: 0L)
                            .let { maxKnown ->
                                if (playback.durationMs > 0L) playback.durationMs else maxKnown
                            },
                        playbackMessage = playback.message,
                    )
                }
            }
        }
    }

    private fun initialState(): PlayerUiState {
        val mode = if (bridge.isNative) BackendMode.NATIVE else BackendMode.FALLBACK
        val reason = (bridge as? FallbackCoreBridge)?.unavailableReason
        return PlayerUiState(
            backendMode = mode,
            backendReason = reason,
            audioBackendName = audioPlayer.backendName,
            searchMessage = if (mode == BackendMode.FALLBACK) {
                "Нативное ядро недоступно — используется demo/fallback режим"
            } else {
                "Rust core подключён (C ABI)"
            },
        )
    }

    fun updateQuery(query: String) {
        _state.update { it.copy(query = query) }
    }

    fun selectTrack(index: Int) {
        val wasPlaying = _state.value.isPlaying ||
            _state.value.playbackStatus == PlaybackUiStatus.LOADING ||
            _state.value.playbackStatus == PlaybackUiStatus.BUFFERING
        selectTrackInternal(index, autoplay = wasPlaying)
    }

    /** Triggered by explicit user action. Does not run at startup. */
    fun search(query: String = _state.value.query) {
        if (closed.get()) return
        val normalized = query.trim()
        _state.update { it.copy(query = query, searchStatus = SearchStatus.LOADING, searchMessage = "Поиск...") }

        val requestId = searchRequestSeq.incrementAndGet()
        searchJob?.cancel()
        searchJob = scope.launch {
            try {
                if (normalized.isEmpty()) {
                    _state.update {
                        it.copy(
                            searchStatus = SearchStatus.IDLE,
                            searchMessage = "Пустой запрос — показаны демо-треки",
                            tracks = PlayerUiState.demoTracks(),
                            selectedIndex = 0,
                            resolve = ResolveUiState(),
                        )
                    }
                    return@launch
                }

                val raw = withContext(ioDispatcher) { bridge.searchJson(normalized) }
                val parsed = try {
                    SearchJsonParser.parseTracks(raw)
                } catch (e: Exception) {
                    throw SearchParseException("Некорректный ответ поиска", e)
                }

                if (requestId != searchRequestSeq.get() || closed.get()) return@launch
                _state.update { prev ->
                    if (parsed.isEmpty()) {
                        prev.copy(
                            searchStatus = SearchStatus.SUCCESS,
                            searchMessage = "Ничего не найдено — оставлены демо-треки",
                            tracks = PlayerUiState.demoTracks(),
                            selectedIndex = 0,
                            resolve = ResolveUiState(),
                        )
                    } else {
                        prev.copy(
                            searchStatus = SearchStatus.SUCCESS,
                            searchMessage = "Найдено треков: ${parsed.size}",
                            tracks = parsed,
                            selectedIndex = 0,
                            resolve = ResolveUiState(),
                        )
                    }
                }
                refreshSelectedCacheStatus()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (requestId != searchRequestSeq.get() || closed.get()) return@launch
                _state.update { prev ->
                    prev.copy(
                        searchStatus = SearchStatus.ERROR,
                        searchMessage = t.toUiMessage("Поиск не выполнен"),
                        tracks = prev.tracks.ifEmpty { PlayerUiState.demoTracks() },
                    )
                }
            }
        }
    }

    /** Refreshes local cache/artwork paths for the selected track (no network). */
    fun refreshSelectedCacheStatus() {
        val track = _state.value.selectedTrack ?: return
        if (track.source != TrackSource.REMOTE) return

        val requestTrackId = track.id
        cacheJob?.cancel()
        cacheJob = scope.launch {
            try {
                val cached = runCatching { withContext(ioDispatcher) { bridge.cachedPath(requestTrackId) } }.getOrNull()
                val art = runCatching { withContext(ioDispatcher) { bridge.artworkPath(requestTrackId) } }.getOrNull()
                if (closed.get()) return@launch
                _state.update { st ->
                    val idx = st.selectedIndex
                    val cur = st.tracks.getOrNull(idx) ?: return@update st
                    if (cur.id != requestTrackId) return@update st
                    val updated = cur.copy(cachedPath = cached, artworkPath = art)
                    st.copy(tracks = st.tracks.toMutableList().also { it[idx] = updated })
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Cache status is best-effort; do not surface as a hard UI error.
            }
        }
    }

    /** Explicit user action: resolve selected remote track via core. */
    fun resolveSelected() {
        if (closed.get()) return
        val track = _state.value.selectedTrack ?: return
        if (track.source != TrackSource.REMOTE) {
            _state.update {
                it.copy(resolve = ResolveUiState(status = ResolveStatus.ERROR, trackId = track.id, message = "Демо-трек: resolve не требуется"))
            }
            return
        }
        val requestId = resolveRequestSeq.incrementAndGet()
        val trackId = track.id
        resolveJob?.cancel()
        resolveJob = scope.launch {
            _state.update { it.copy(resolve = ResolveUiState(status = ResolveStatus.LOADING, trackId = trackId, message = "Resolve...")) }
            try {
                val resolved = withContext(ioDispatcher) { bridge.resolve(trackId) }
                if (requestId != resolveRequestSeq.get() || closed.get()) return@launch
                _state.update {
                    it.copy(
                        resolve = ResolveUiState(
                            status = ResolveStatus.SUCCESS,
                            trackId = trackId,
                            url = resolved.url,
                            kind = resolved.kind,
                            mime = resolved.mime,
                            message = "Resolve OK: ${resolved.kind} (${resolved.mime})",
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (requestId != resolveRequestSeq.get() || closed.get()) return@launch
                _state.update {
                    it.copy(
                        resolve = ResolveUiState(
                            status = ResolveStatus.ERROR,
                            trackId = trackId,
                            message = t.toUiMessage("Resolve не выполнен"),
                        )
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        if (closed.get()) return
        val st = _state.value
        when (st.playbackStatus) {
            PlaybackUiStatus.PLAYING, PlaybackUiStatus.LOADING, PlaybackUiStatus.BUFFERING -> {
                audioPlayer.pause()
            }
            else -> {
                playSelected(forceRestart = false)
            }
        }
    }

    fun nextTrack() {
        val st = _state.value
        if (st.tracks.isEmpty()) return
        val next = (st.selectedIndex + 1) % st.tracks.size
        val wasPlaying = st.isPlaying || st.playbackStatus == PlaybackUiStatus.LOADING || st.playbackStatus == PlaybackUiStatus.BUFFERING
        selectTrackInternal(next, autoplay = wasPlaying)
    }

    fun previousTrack() {
        val st = _state.value
        if (st.tracks.isEmpty()) return
        val prev = (st.selectedIndex - 1 + st.tracks.size) % st.tracks.size
        val wasPlaying = st.isPlaying || st.playbackStatus == PlaybackUiStatus.LOADING || st.playbackStatus == PlaybackUiStatus.BUFFERING
        selectTrackInternal(prev, autoplay = wasPlaying)
    }

    fun beginScrub() {
        val st = _state.value
        if (st.scrubFraction == null) {
            _state.update { it.copy(scrubFraction = it.progressFraction) }
        }
    }

    fun scrubTo(fraction: Float) {
        _state.update { it.copy(scrubFraction = fraction.coerceIn(0f, 1f)) }
    }

    fun commitScrub(fraction: Float? = null) {
        val target = (fraction ?: _state.value.scrubFraction ?: return).coerceIn(0f, 1f)
        _state.update { it.copy(scrubFraction = target) }
        // Apply seek to backend if there is an active/known source; then clear scrub.
        audioPlayer.seekToFraction(target)
        val dur = _state.value.effectiveDurationMs
        if (dur > 0L) {
            _state.update { it.copy(playbackPositionMs = (dur * target).toLong(), scrubFraction = null) }
        } else {
            _state.update { it.copy(scrubFraction = null) }
        }
    }

    fun endScrub() {
        commitScrub(_state.value.scrubFraction)
    }

    private fun selectTrackInternal(index: Int, autoplay: Boolean) {
        val safe = index.coerceIn(0, (_state.value.tracks.size - 1).coerceAtLeast(0))
        playbackPrepareJob?.cancel()
        if (autoplay) {
            audioPlayer.stop()
        }
        _state.update {
            it.copy(
                selectedIndex = safe,
                resolve = ResolveUiState(),
                scrubFraction = null,
                playbackPositionMs = 0L,
                playbackDurationMs = 0L,
            )
        }
        refreshSelectedCacheStatus()
        if (autoplay) {
            playSelected(forceRestart = true)
        } else {
            audioPlayer.stop()
            _state.update {
                it.copy(
                    playbackPositionMs = 0L,
                    playbackDurationMs = it.selectedTrack?.durationMs ?: 0L,
                    playbackStatus = PlaybackUiStatus.IDLE,
                    isPlaying = false,
                    playbackMessage = null,
                    scrubFraction = null,
                )
            }
        }
    }

    private fun playSelected(forceRestart: Boolean) {
        if (closed.get()) return
        val track = _state.value.selectedTrack ?: return
        val st = _state.value

        // If already playing/paused same context and no restart requested, just delegate to player.
        if (!forceRestart && st.playbackStatus == PlaybackUiStatus.PAUSED) {
            audioPlayer.play()
            return
        }

        playbackPrepareJob?.cancel()
        playbackPrepareJob = scope.launch {
            _state.update {
                it.copy(
                    playbackStatus = PlaybackUiStatus.LOADING,
                    isPlaying = false,
                    playbackMessage = "Подготовка воспроизведения...",
                    playbackPositionMs = if (forceRestart) 0L else it.playbackPositionMs,
                    playbackDurationMs = track.durationMs,
                    scrubFraction = null,
                )
            }
            try {
                val source = withContext(ioDispatcher) { resolveAudioSourceForTrack(track) }
                if (closed.get()) return@launch
                if (source == null) {
                    _state.update {
                        it.copy(
                            playbackStatus = PlaybackUiStatus.ERROR,
                            isPlaying = false,
                            playbackMessage = "Нет доступного источника для воспроизведения (кэш/resolve недоступен)",
                        )
                    }
                    return@launch
                }
                audioPlayer.loadAndPlay(source)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (closed.get()) return@launch
                _state.update {
                    it.copy(
                        playbackStatus = PlaybackUiStatus.ERROR,
                        isPlaying = false,
                        playbackMessage = t.toUiMessage("Воспроизведение не запущено"),
                    )
                }
            }
        }
    }

    private fun resolveAudioSourceForTrack(track: TrackUiModel): AudioSource? {
        // 1) Local cached file (best for real playback)
        val cached = track.cachedPath?.takeIf { it.isNotBlank() }
            ?: runCatching { bridge.cachedPath(track.id) }.getOrNull()
        if (!cached.isNullOrBlank() && File(cached).exists()) {
            updateTrackCache(track.id, cachedPath = cached, artworkPath = track.artworkPath)
            return AudioSource.LocalFile(cached)
        }

        // 2) If resolve already has a URL for this track, use it.
        val resolvedState = _state.value.resolve
        if (resolvedState.trackId == track.id && resolvedState.status == ResolveStatus.SUCCESS && !resolvedState.url.isNullOrBlank()) {
            return AudioSource.RemoteUrl(resolvedState.url)
        }

        // 3) Demo track without local source: cannot be played by audio backend.
        if (track.source != TrackSource.REMOTE) {
            return null
        }

        // 4) Resolve remote track on demand.
        val resolved = bridge.resolve(track.id)
        _state.update {
            it.copy(
                resolve = ResolveUiState(
                    status = ResolveStatus.SUCCESS,
                    trackId = track.id,
                    url = resolved.url,
                    kind = resolved.kind,
                    mime = resolved.mime,
                    message = "Resolve OK: ${resolved.kind} (${resolved.mime})",
                )
            )
        }
        return AudioSource.RemoteUrl(resolved.url)
    }

    private fun updateTrackCache(trackId: Long, cachedPath: String?, artworkPath: String?) {
        _state.update { st ->
            val idx = st.tracks.indexOfFirst { it.id == trackId }
            if (idx < 0) return@update st
            val cur = st.tracks[idx]
            val updated = cur.copy(
                cachedPath = cachedPath ?: cur.cachedPath,
                artworkPath = artworkPath ?: cur.artworkPath,
            )
            if (updated == cur) st else st.copy(tracks = st.tracks.toMutableList().also { it[idx] = updated })
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        searchJob?.cancel()
        resolveJob?.cancel()
        cacheJob?.cancel()
        playbackPrepareJob?.cancel()
        if (closeAudioOnClose) {
            runCatching { audioPlayer.close() }
        }
        if (ownsScope) {
            scope.cancel()
        }
        if (closeBridgeOnClose) {
            runCatching { bridge.close() }
        }
    }
}

private fun PlaybackStatus.toUiStatus(): PlaybackUiStatus = when (this) {
    PlaybackStatus.IDLE -> PlaybackUiStatus.IDLE
    PlaybackStatus.LOADING -> PlaybackUiStatus.LOADING
    PlaybackStatus.PLAYING -> PlaybackUiStatus.PLAYING
    PlaybackStatus.PAUSED -> PlaybackUiStatus.PAUSED
    PlaybackStatus.BUFFERING -> PlaybackUiStatus.BUFFERING
    PlaybackStatus.ERROR -> PlaybackUiStatus.ERROR
}

internal class SearchParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
