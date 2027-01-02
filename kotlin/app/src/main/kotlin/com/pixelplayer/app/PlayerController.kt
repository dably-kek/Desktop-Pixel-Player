package com.pixelplayer.app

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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
) : AutoCloseable {

    private val ownsScope = parentScope == null
    private val scope: CoroutineScope = parentScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closed = AtomicBoolean(false)
    private val searchRequestSeq = AtomicLong(0)
    private val resolveRequestSeq = AtomicLong(0)

    private var searchJob: Job? = null
    private var resolveJob: Job? = null
    private var cacheJob: Job? = null

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private fun initialState(): PlayerUiState {
        val mode = if (bridge.isNative) BackendMode.NATIVE else BackendMode.FALLBACK
        val reason = (bridge as? FallbackCoreBridge)?.unavailableReason
        return PlayerUiState(
            backendMode = mode,
            backendReason = reason,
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
        val safe = index.coerceIn(0, (_state.value.tracks.size - 1).coerceAtLeast(0))
        _state.update {
            if (it.selectedIndex == safe) it else it.copy(
                selectedIndex = safe,
                resolve = ResolveUiState(), // stale resolve result does not belong to new selection
            )
        }
        refreshSelectedCacheStatus()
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

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        searchJob?.cancel()
        resolveJob?.cancel()
        cacheJob?.cancel()
        if (ownsScope) {
            scope.cancel()
        }
        if (closeBridgeOnClose) {
            runCatching { bridge.close() }
        }
    }
}

internal class SearchParseException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
