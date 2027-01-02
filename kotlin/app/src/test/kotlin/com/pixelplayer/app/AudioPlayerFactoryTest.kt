package com.pixelplayer.app

import com.pixelplayer.app.audio.AudioPlayer
import com.pixelplayer.app.audio.AudioPlayerFactory
import com.pixelplayer.app.audio.AudioSource
import com.pixelplayer.app.audio.MpvAudioPlayer
import com.pixelplayer.app.audio.PlaybackStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AudioPlayerFactoryTest {

    @Test
    fun `noop backend is selected explicitly`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "noop",
            mpvAvailable = { "/usr/bin/mpv" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("noop", player.backendName)
        assertEquals(PlaybackStatus.IDLE, player.state.value.status)
        assertTrue(player.state.value.message?.contains("отключено") == true)
    }

    @Test
    fun `disabled alias selects noop`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "disabled",
            mpvAvailable = { "/usr/bin/mpv" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("noop", player.backendName)
    }

    @Test
    fun `javasound backend is selected explicitly`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "javasound",
            mpvAvailable = { "/usr/bin/mpv" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("javasound", player.backendName)
    }

    @Test
    fun `mpv backend is selected when binary is available`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "mpv",
            mpvAvailable = { "/usr/bin/mpv" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertIs<MpvAudioPlayer>(player)
        assertEquals("mpv", player.backendName)
        player.close()
    }

    @Test
    fun `auto selects mpv when binary is available`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "auto",
            mpvAvailable = { "/usr/bin/mpv" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertIs<MpvAudioPlayer>(player)
        player.close()
    }

    @Test
    fun `default selects mpv when binary is available`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = null,
            mpvAvailable = { "/usr/bin/mpv" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("mpv", player.backendName)
        player.close()
    }

    @Test
    fun `auto falls back to javasound when mpv is missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "auto",
            mpvAvailable = { null },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("javasound", player.backendName)
    }

    @Test
    fun `mpv falls back to javasound when mpv is missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "mpv",
            mpvAvailable = { null },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("javasound", player.backendName)
    }

    @Test
    fun `falls back to noop when mpv missing and javasound factory fails`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "auto",
            mpvAvailable = { null },
            javaSoundFactory = { error("JavaSound unavailable") },
        )
        assertEquals("noop", player.backendName)
        assertTrue(player.state.value.message?.contains("недоступен") == true)
    }

    @Test
    fun `unknown backend uses auto fallback path`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "something-weird",
            mpvAvailable = { null },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("javasound", player.backendName)
    }

    @Test
    fun `mpv player reports error when executable is missing`() {
        val player = MpvAudioPlayer(mpvExecutable = "/definitely/missing/mpv-binary")
        player.loadAndPlay(AudioSource.LocalFile("/tmp/nope.mp3"))

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && player.state.value.status != PlaybackStatus.ERROR) {
            Thread.sleep(25)
        }

        val state = player.state.value
        assertEquals(PlaybackStatus.ERROR, state.status)
        assertTrue(state.message?.isNotBlank() == true)
        player.close()
    }

    private class FakeAudioPlayer(
        override val backendName: String,
    ) : AudioPlayer {
        private val _state = MutableStateFlow(com.pixelplayer.app.audio.PlaybackState())
        override val state: StateFlow<com.pixelplayer.app.audio.PlaybackState> = _state
        override fun loadAndPlay(source: AudioSource) = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun togglePlayPause() = Unit
        override fun seekToFraction(fraction: Float) = Unit
        override fun stop() = Unit
        override fun close() = Unit
    }
}
