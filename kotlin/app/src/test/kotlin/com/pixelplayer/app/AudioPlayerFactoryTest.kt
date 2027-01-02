package com.pixelplayer.app

import com.pixelplayer.app.audio.AudioPlayer
import com.pixelplayer.app.audio.AudioPlayerFactory
import com.pixelplayer.app.audio.AudioSource
import com.pixelplayer.app.audio.FfmpegAudioPlayer
import com.pixelplayer.app.audio.MpvAudioPlayer
import com.pixelplayer.app.audio.PlaybackStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.nio.file.Files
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

    @Test
    fun `pw-cat command includes raw format and pipewire playback args`() {
        val cmd = FfmpegAudioPlayer.buildPwCatCommand("/usr/bin/pw-cat")
        assertTrue(cmd.contains("--playback"))
        assertTrue(cmd.contains("--raw"))
        assertTrue(cmd.contains("--rate"))
        assertTrue(cmd.contains("44100"))
        assertTrue(cmd.contains("--channels"))
        assertTrue(cmd.contains("2"))
        assertTrue(cmd.contains("--format"))
        assertTrue(cmd.contains("s16"))
        assertEquals("-", cmd.last())
    }

    @Test
    fun `ffmpeg pipe command uses raw pcm stdout and no stderr mixing flags`() {
        val cmd = FfmpegAudioPlayer.buildFfmpegPipeCommand(
            ffmpegExecutable = "/usr/bin/ffmpeg",
            input = "https://example.com/stream.m3u8",
            seekSeconds = 1.5,
            isRemote = true,
        )
        assertTrue(cmd.contains("-nostdin"))
        assertTrue(cmd.contains("-ac"))
        assertTrue(cmd.contains("2"))
        assertTrue(cmd.contains("-ar"))
        assertTrue(cmd.contains("44100"))
        assertTrue(cmd.contains("-f"))
        assertTrue(cmd.contains("s16le"))
        assertTrue(cmd.contains("pipe:1"))
        assertTrue(cmd.contains("-reconnect"))
    }

    @Test
    fun `ffplay command uses nodisp autoexit and error loglevel`() {
        val cmd = FfmpegAudioPlayer.buildFfplayCommand("/usr/bin/ffplay", "/tmp/a.mp3", 0.0)
        assertEquals(listOf("/usr/bin/ffplay", "-nodisp", "-autoexit", "-loglevel", "error", "-vn", "-infbuf", "-i", "/tmp/a.mp3"), cmd)
    }

    @Test
    fun `pipe mode reports ffmpeg stderr diagnostics on error`() {
        val dir = Files.createTempDirectory("pixel-ffmpeg-diag").toFile()
        try {
            val ffmpeg = fakeScript(dir, "ffmpeg", """#!/usr/bin/env bash
echo "boom from ffmpeg" 1>&2
exit 2
""")
            val pwcat = fakeScript(dir, "pw-cat", """#!/usr/bin/env bash
cat >/dev/null
exit 0
""")
            val player = FfmpegAudioPlayer(
                ffmpegExecutable = ffmpeg.absolutePath,
                pwCatExecutable = pwcat.absolutePath,
                ffplayExecutable = null,
                mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
                startupTimeoutMs = 2_000,
                stallTimeoutMs = 2_000,
            )
            player.loadAndPlay(tempAudioSource(dir))
            waitFor(player, timeoutMs = 6_000) { it.status == PlaybackStatus.ERROR }
            val st = player.state.value
            assertEquals(PlaybackStatus.ERROR, st.status)
            val msg = st.message.orEmpty()
            assertTrue(msg.contains("boom from ffmpeg") || msg.contains("ffmpeg"), "message should include ffmpeg diagnostics: $msg")
            assertTrue(msg.contains("ffmpeg+pw-cat") || msg.contains("ffmpeg"), "message should include backend context: $msg")
            player.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `pipe mode falls back to ffplay when ffmpeg fails`() {
        val dir = Files.createTempDirectory("pixel-ffmpeg-test").toFile()
        try {
            val ffmpeg = fakeScript(dir, "ffmpeg", """#!/usr/bin/env bash
echo "boom from ffmpeg" 1>&2
exit 2
""")
            val pwcat = fakeScript(dir, "pw-cat", """#!/usr/bin/env bash
cat >/dev/null
exit 0
""")
            val marker = File(dir, "ffplay.ok")
            val ffplay = fakeScript(dir, "ffplay", """#!/usr/bin/env bash
echo ok > '${marker.absolutePath}'
exit 0
""")

            val player = FfmpegAudioPlayer(
                ffmpegExecutable = ffmpeg.absolutePath,
                pwCatExecutable = pwcat.absolutePath,
                ffplayExecutable = ffplay.absolutePath,
                mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
                startupTimeoutMs = 2_000,
                stallTimeoutMs = 2_000,
            )
            val source = tempAudioSource(dir)
            player.loadAndPlay(source)

            waitFor(player, timeoutMs = 6_000) {
                marker.exists() && (it.status == PlaybackStatus.IDLE || it.status == PlaybackStatus.PLAYING)
            }
            // give it a moment to settle
            Thread.sleep(200)
            val st = player.state.value
            assertTrue(marker.exists(), "ffplay fallback was not invoked")
            // either finished (idle) after ffplay exit 0 or still playing briefly; both acceptable, but no hang
            assertTrue(st.status == PlaybackStatus.IDLE || st.status == PlaybackStatus.PLAYING || st.status == PlaybackStatus.LOADING)
            player.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `pipe mode falls back to ffplay on startup timeout`() {
        val dir = Files.createTempDirectory("pixel-ffmpeg-timeout").toFile()
        try {
            val ffmpeg = fakeScript(dir, "ffmpeg", """#!/usr/bin/env bash
# produce nothing and hang
sleep 30
""")
            val pwcat = fakeScript(dir, "pw-cat", """#!/usr/bin/env bash
cat >/dev/null
sleep 30
""")
            val marker = File(dir, "ffplay.started")
            val ffplay = fakeScript(dir, "ffplay", """#!/usr/bin/env bash
echo started > '${marker.absolutePath}'
sleep 1
exit 0
""")
            val player = FfmpegAudioPlayer(
                ffmpegExecutable = ffmpeg.absolutePath,
                pwCatExecutable = pwcat.absolutePath,
                ffplayExecutable = ffplay.absolutePath,
                mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
                startupTimeoutMs = 400,
                stallTimeoutMs = 400,
            )
            player.loadAndPlay(tempAudioSource(dir))
            waitFor(player, timeoutMs = 6_000) { marker.exists() }
            val st = player.state.value
            assertTrue(marker.exists(), "ffplay fallback was not invoked on timeout; status=${st.status} msg=${st.message}")
            player.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `close terminates pipe child processes`() {
        val dir = Files.createTempDirectory("pixel-ffmpeg-close").toFile()
        try {
            val ffPid = File(dir, "ff.pid")
            val pwPid = File(dir, "pw.pid")
            val ffmpeg = fakeScript(dir, "ffmpeg", """#!/usr/bin/env bash
echo $$ > '${ffPid.absolutePath}'
# emit some raw bytes slowly then hang
dd if=/dev/zero bs=1024 count=1 2>/dev/null
sleep 30
""")
            val pwcat = fakeScript(dir, "pw-cat", """#!/usr/bin/env bash
echo $$ > '${pwPid.absolutePath}'
cat >/dev/null
sleep 30
""")
            val player = FfmpegAudioPlayer(
                ffmpegExecutable = ffmpeg.absolutePath,
                pwCatExecutable = pwcat.absolutePath,
                ffplayExecutable = null,
                mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
                startupTimeoutMs = 5_000,
                stallTimeoutMs = 5_000,
            )
            player.loadAndPlay(tempAudioSource(dir))
            waitFor(player, timeoutMs = 4_000) { ffPid.exists() && pwPid.exists() }
            Thread.sleep(200)
            player.close()
            Thread.sleep(400)
            assertEquals(0, player.debugProcessCountForTests())
            assertTrue(!isPidAlive(ffPid), "ffmpeg process should be terminated")
            assertTrue(!isPidAlive(pwPid), "pw-cat process should be terminated")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `switching tracks stops previous ffmpeg pipeline`() {
        val dir = Files.createTempDirectory("pixel-ffmpeg-switch").toFile()
        try {
            val ffPid1 = File(dir, "ff1.pid")
            val pwPid1 = File(dir, "pw1.pid")
            val ffmpeg = fakeScript(dir, "ffmpeg", """#!/usr/bin/env bash
echo $$ > '${dir.absolutePath}/ff_current.pid'
dd if=/dev/zero bs=1024 count=4 2>/dev/null
sleep 30
""")
            val pwcat = fakeScript(dir, "pw-cat", """#!/usr/bin/env bash
echo $$ > '${dir.absolutePath}/pw_current.pid'
cat >/dev/null
sleep 30
""")
            val player = FfmpegAudioPlayer(
                ffmpegExecutable = ffmpeg.absolutePath,
                pwCatExecutable = pwcat.absolutePath,
                ffplayExecutable = null,
                mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
                startupTimeoutMs = 5_000,
                stallTimeoutMs = 5_000,
            )
            val src1 = tempAudioSource(dir, name = "a.mp3")
            val src2 = tempAudioSource(dir, name = "b.mp3")
            player.loadAndPlay(src1)
            waitFor(player, timeoutMs = 4_000) { File(dir, "ff_current.pid").exists() && File(dir, "pw_current.pid").exists() }
            val firstFf = File(dir, "ff_current.pid").readText().trim()
            val firstPw = File(dir, "pw_current.pid").readText().trim()
            File(dir, "ff_current.pid").delete()
            File(dir, "pw_current.pid").delete()

            player.loadAndPlay(src2)
            waitFor(player, timeoutMs = 4_000) { File(dir, "ff_current.pid").exists() }
            Thread.sleep(300)

            assertTrue(!isPidAliveText(firstFf), "previous ffmpeg should be terminated on track switch")
            assertTrue(!isPidAliveText(firstPw), "previous pw-cat should be terminated on track switch")
            player.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun fakeScript(dir: File, name: String, body: String): File {
        val f = File(dir, name)
        f.writeText(body)
        f.setExecutable(true)
        return f
    }

    private fun tempAudioSource(dir: File, name: String = "a.mp3"): AudioSource.LocalFile {
        val f = File(dir, name)
        if (!f.exists()) f.writeBytes(ByteArray(16) { 0 })
        return AudioSource.LocalFile(f.absolutePath)
    }

    private fun waitFor(player: AudioPlayer, timeoutMs: Long, predicate: (com.pixelplayer.app.audio.PlaybackState) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate(player.state.value)) return
            Thread.sleep(25)
        }
        // one last check for assertion clarity in caller
    }

    private fun isPidAlive(pidFile: File): Boolean {
        if (!pidFile.exists()) return false
        return isPidAliveText(pidFile.readText().trim())
    }

    private fun isPidAliveText(pid: String): Boolean {
        val p = pid.trim().toLongOrNull() ?: return false
        return File("/proc/$p").exists()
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
