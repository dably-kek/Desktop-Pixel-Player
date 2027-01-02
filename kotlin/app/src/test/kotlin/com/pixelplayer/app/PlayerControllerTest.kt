package com.pixelplayer.app

import com.pixelplayer.core.CoreBridge
import com.pixelplayer.core.CoreErrorCode
import com.pixelplayer.core.CoreException
import com.pixelplayer.core.FallbackCoreBridge
import com.pixelplayer.core.ResolveResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerControllerTest {

    @Test
    fun `search success maps json to ui tracks and refreshes cache status`() = runBlocking {
        val bridge = FakeCoreBridge(
            searchJsonResult = """
                [
                  {"id": 101, "title": "Track A", "artist": "Artist A", "duration": 123000, "artwork": "https://img/a.jpg", "permalink": "https://sc/a"},
                  {"id": 102, "title": "Track B", "artist": "Artist B", "duration": 45000, "artwork": "", "permalink": ""}
                ]
            """.trimIndent(),
            cached = mapOf(101L to "/tmp/a.mp3"),
            artwork = mapOf(101L to "/tmp/a.webp"),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlayerController(bridge, parentScope = scope, ioDispatcher = Dispatchers.Unconfined)

        controller.search("lofi")
        yield()

        val state = controller.state.value
        assertEquals(SearchStatus.SUCCESS, state.searchStatus)
        assertEquals(2, state.tracks.size)
        assertEquals("Track A", state.tracks[0].title)
        assertEquals("Artist A", state.tracks[0].artist)
        assertEquals(101L, state.tracks[0].id)
        assertEquals(TrackSource.REMOTE, state.tracks[0].source)
        assertEquals("2:03", state.tracks[0].durationLabel)
        assertEquals("/tmp/a.mp3", state.tracks[0].cachedPath)
        assertEquals("/tmp/a.webp", state.tracks[0].artworkPath)
        assertEquals(BackendMode.NATIVE, state.backendMode)

        controller.close()
        scope.cancel()
        assertTrue(bridge.closed)
    }

    @Test
    fun `search on fallback bridge degrades to error but keeps demo tracks`() = runBlocking {
        val bridge = FallbackCoreBridge("native missing")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlayerController(bridge, parentScope = scope, ioDispatcher = Dispatchers.Unconfined)

        val initial = controller.state.value
        assertEquals(BackendMode.FALLBACK, initial.backendMode)
        assertTrue(initial.tracks.isNotEmpty())
        assertEquals(TrackSource.DEMO, initial.tracks.first().source)

        controller.search("test")
        yield()

        val state = controller.state.value
        assertEquals(SearchStatus.ERROR, state.searchStatus)
        assertTrue(state.searchMessage?.contains("недоступно") == true)
        assertTrue(state.tracks.isNotEmpty())
        assertEquals(TrackSource.DEMO, state.tracks.first().source)

        controller.close()
        scope.cancel()
        val err = runCatching { bridge.scanClientId("x") }.exceptionOrNull()
        assertIs<CoreException>(err)
        assertEquals(CoreErrorCode.UNAVAILABLE, err.errorCode)
    }

    @Test
    fun `malformed search json surfaces parse error and preserves existing tracks`() = runBlocking {
        val bridge = FakeCoreBridge(searchJsonResult = "{not-json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlayerController(bridge, parentScope = scope, ioDispatcher = Dispatchers.Unconfined)
        val before = controller.state.value.tracks

        controller.search("broken")
        yield()

        val state = controller.state.value
        assertEquals(SearchStatus.ERROR, state.searchStatus)
        assertTrue(state.searchMessage?.contains("Поиск не выполнен") == true)
        assertEquals(before, state.tracks)

        controller.close()
        scope.cancel()
    }

    @Test
    fun `resolve uses core bridge and maps result to ui state`() = runBlocking {
        val bridge = FakeCoreBridge(
            searchJsonResult = """[{"id": 77, "title": "Song", "artist": "A", "duration": 1000, "artwork": "", "permalink": ""}]""",
            resolve = mapOf(77L to ResolveResult("https://audio.example/77.mp3", "direct", "audio/mpeg")),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlayerController(bridge, parentScope = scope, ioDispatcher = Dispatchers.Unconfined)

        controller.search("song")
        yield()
        controller.resolveSelected()
        yield()

        val state = controller.state.value
        assertEquals(ResolveStatus.SUCCESS, state.resolve.status)
        assertEquals(77L, state.resolve.trackId)
        assertEquals("https://audio.example/77.mp3", state.resolve.url)
        assertEquals("direct", state.resolve.kind)
        assertEquals("audio/mpeg", state.resolve.mime)
        assertTrue(state.resolve.message?.contains("Resolve OK") == true)

        controller.close()
        scope.cancel()
    }

    @Test
    fun `resolve maps CoreException to readable ui error`() = runBlocking {
        val bridge = FakeCoreBridge(
            searchJsonResult = """[{"id": 88, "title": "Song", "artist": "A", "duration": 1000, "artwork": "", "permalink": ""}]""",
            resolveError = CoreException(CoreErrorCode.NOT_FOUND, "track missing"),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlayerController(bridge, parentScope = scope, ioDispatcher = Dispatchers.Unconfined)

        controller.search("song")
        yield()
        controller.resolveSelected()
        yield()

        val state = controller.state.value
        assertEquals(ResolveStatus.ERROR, state.resolve.status)
        assertEquals(88L, state.resolve.trackId)
        assertTrue(state.resolve.message?.contains("не найдено") == true)

        controller.close()
        scope.cancel()
    }

    @Test
    fun `close is idempotent and closes bridge`() = runBlocking {
        val bridge = FakeCoreBridge(searchJsonResult = "[]")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlayerController(bridge, parentScope = scope, ioDispatcher = Dispatchers.Unconfined)

        controller.close()
        controller.close()

        assertTrue(bridge.closed)
        // no-op after close should not throw
        controller.search("x")
        controller.resolveSelected()
        scope.cancel()
    }

    @Test
    fun `empty query resets to safe demo tracks`() = runBlocking {
        val bridge = FakeCoreBridge(searchJsonResult = """[{"id": 1, "title": "X", "artist": "Y", "duration": 1, "artwork": "", "permalink": ""}]""")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = PlayerController(bridge, parentScope = scope, ioDispatcher = Dispatchers.Unconfined)

        controller.search("x")
        yield()
        assertEquals(TrackSource.REMOTE, controller.state.value.tracks.first().source)

        controller.search("   ")
        yield()
        val state = controller.state.value
        assertEquals(SearchStatus.IDLE, state.searchStatus)
        assertEquals(TrackSource.DEMO, state.tracks.first().source)
        assertEquals(PlayerUiState.demoTracks().size, state.tracks.size)

        controller.close()
        scope.cancel()
    }

    private class FakeCoreBridge(
        var searchJsonResult: String = "[]",
        var searchError: Throwable? = null,
        var resolve: Map<Long, ResolveResult> = emptyMap(),
        var resolveError: Throwable? = null,
        var cached: Map<Long, String?> = emptyMap(),
        var artwork: Map<Long, String?> = emptyMap(),
    ) : CoreBridge {
        var closed: Boolean = false
        var searchCalls: Int = 0

        override val isNative: Boolean = true

        override fun scanClientId(text: String): String? = null

        override fun searchJson(query: String): String {
            searchCalls++
            searchError?.let { throw it }
            return searchJsonResult
        }

        override fun resolve(trackId: Long): ResolveResult {
            resolveError?.let { throw it }
            return resolve[trackId] ?: throw CoreException(CoreErrorCode.NOT_FOUND, "no fixture for $trackId")
        }

        override fun cachedPath(trackId: Long): String? = cached[trackId]

        override fun artworkPath(trackId: Long): String? = artwork[trackId]

        override fun close() {
            closed = true
        }
    }
}
