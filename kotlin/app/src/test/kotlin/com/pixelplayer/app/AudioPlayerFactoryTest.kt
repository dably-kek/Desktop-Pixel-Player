package com.pixelplayer.app

import com.pixelplayer.app.audio.AudioPlayer
import com.pixelplayer.app.audio.AudioPlayerFactory
import com.pixelplayer.app.audio.AudioSource
import com.pixelplayer.app.audio.FfmpegAudioPlayer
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
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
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
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("noop", player.backendName)
    }

    @Test
    fun `javasound backend is selected explicitly`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "javasound",
            mpvAvailable = { "/usr/bin/mpv" },
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("javasound", player.backendName)
    }

    @Test
    fun `mpv backend is selected when binary is available`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "mpv",
            mpvAvailable = { "/usr/bin/mpv" },
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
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
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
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
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("mpv", player.backendName)
        player.close()
    }

    @Test
    fun `auto falls back to ffmpeg pipe backend when mpv is missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "auto",
            mpvAvailable = { null },
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertIs<FfmpegAudioPlayer>(player)
        assertEquals("ffmpeg+pw-cat", player.backendName)
        player.close()
    }

    @Test
    fun `mpv falls back to ffmpeg pipe backend when mpv is missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "mpv",
            mpvAvailable = { null },
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("ffmpeg+pw-cat", player.backendName)
        player.close()
    }

    @Test
    fun `auto falls back to ffplay when mpv and pw-cat are missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "auto",
            mpvAvailable = { null },
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { null },
            ffplayAvailable = { "/usr/bin/ffplay" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertIs<FfmpegAudioPlayer>(player)
        assertEquals("ffplay", player.backendName)
        player.close()
    }

    @Test
    fun `auto falls back to javasound when mpv and ffmpeg backends are missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "auto",
            mpvAvailable = { null },
            ffmpegAvailable = { null },
            pwCatAvailable = { null },
            ffplayAvailable = { null },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("javasound", player.backendName)
    }

    @Test
    fun `falls back to noop when mpv ffmpeg and javasound are unavailable`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "auto",
            mpvAvailable = { null },
            ffmpegAvailable = { null },
            pwCatAvailable = { null },
            ffplayAvailable = { null },
            javaSoundFactory = { error("JavaSound unavailable") },
        )
        assertEquals("noop", player.backendName)
        assertTrue(player.state.value.message?.contains("mpv не найден") == true)
        assertTrue(player.state.value.message?.contains("ffmpeg/pw-cat/ffplay не найдены") == true)
    }

    @Test
    fun `ffmpeg backend is selected explicitly when ffmpeg and pw-cat are available`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "ffmpeg",
            mpvAvailable = { "/usr/bin/mpv" },
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { "/usr/bin/ffplay" },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertIs<FfmpegAudioPlayer>(player)
        assertEquals("ffmpeg+pw-cat", player.backendName)
        player.close()
    }

    @Test
    fun `pipewire alias selects ffmpeg backend`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "pipewire",
            mpvAvailable = { null },
            ffmpegAvailable = { "/usr/bin/ffmpeg" },
            pwCatAvailable = { "/usr/bin/pw-cat" },
            ffplayAvailable = { null },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("ffmpeg+pw-cat", player.backendName)
        player.close()
    }

    @Test
    fun `explicit ffmpeg backend falls back to javasound when binaries are missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "ffmpeg",
            mpvAvailable = { "/usr/bin/mpv" },
            ffmpegAvailable = { null },
            pwCatAvailable = { null },
            ffplayAvailable = { null },
            javaSoundFactory = { FakeAudioPlayer("javasound") },
        )
        assertEquals("javasound", player.backendName)
    }

    @Test
    fun `explicit ffmpeg backend falls back to noop when binaries and javasound are missing`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "pipewire",
            mpvAvailable = { "/usr/bin/mpv" },
            ffmpegAvailable = { null },
            pwCatAvailable = { null },
            ffplayAvailable = { null },
            javaSoundFactory = { error("JavaSound unavailable") },
        )
        assertEquals("noop", player.backendName)
        assertTrue(player.state.value.message?.contains("ffmpeg/pw-cat/ffplay не найдены") == true)
    }

    @Test
    fun `unknown backend uses auto fallback path`() {
        val player = AudioPlayerFactory.createForBackend(
            backend = "something-weird",
            mpvAvailable = { null },
            ffmpegAvailable = { null },
            pwCatAvailable = { null },
            ffplayAvailable = { null },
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

    @Test
    fun `ffmpeg pipe player reports error when executable is missing`() {
        val player = FfmpegAudioPlayer(
            ffmpegExecutable = "/definitely/missing/ffmpeg-binary",
            pwCatExecutable = "/definitely/missing/pw-cat-binary",
            mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
        )
        player.loadAndPlay(AudioSource.LocalFile("/tmp/nope.mp3"))

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && player.state.value.status != PlaybackStatus.ERROR) {
            Thread.sleep(25)
        }

        val state = player.state.value
        assertEquals(PlaybackStatus.ERROR, state.status)
        assertTrue(state.message?.contains("ffmpeg+pw-cat") == true || state.message?.isNotBlank() == true)
        player.close()
    }

    @Test
    fun `ffplay player reports error when executable is missing`() {
        val player = FfmpegAudioPlayer(
            ffmpegExecutable = "/definitely/missing/ffmpeg-binary",
            pwCatExecutable = null,
            ffplayExecutable = "/definitely/missing/ffplay-binary",
            mode = FfmpegAudioPlayer.Mode.FFPLAY,
        )
        player.loadAndPlay(AudioSource.LocalFile("/tmp/nope.mp3"))

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && player.state.value.status != PlaybackStatus.ERROR) {
            Thread.sleep(25)
        }

        val state = player.state.value
        assertEquals(PlaybackStatus.ERROR, state.status)
        assertTrue(state.message?.contains("ffplay") == true || state.message?.isNotBlank() == true)
        player.close()
    }

    @Test
    fun `ffmpeg backend close is idempotent`() {
        val player = FfmpegAudioPlayer(
            ffmpegExecutable = "/definitely/missing/ffmpeg-binary",
            pwCatExecutable = "/definitely/missing/pw-cat-binary",
            mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
        )
        player.close()
        player.close() // should not throw
        assertEquals(PlaybackStatus.IDLE, player.state.value.status)
    }

    @Test
    fun `parse ffmpeg duration line`() {
        val ms = FfmpegAudioPlayer.parseDurationLine("Duration: 00:01:23.45, start: 0.000000, bitrate: 128 kb/s")
        assertEquals(83_450L, ms)
    }

    @Test
    fun `parse hms to ms handles invalid input`() {
        assertEquals(null, FfmpegAudioPlayer.parseHmsToMs("N/A"))
        assertEquals(null, FfmpegAudioPlayer.parseHmsToMs("bad"))
        assertEquals(1_500L, FfmpegAudioPlayer.parseHmsToMs("00:00:01.5"))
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
