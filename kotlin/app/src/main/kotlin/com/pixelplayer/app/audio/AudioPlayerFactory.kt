package com.pixelplayer.app.audio

import java.io.File
import javax.sound.sampled.AudioSystem

object AudioPlayerFactory {
    fun create(): AudioPlayer {
        val forced = System.getenv("PIXEL_AUDIO_BACKEND")?.trim()?.lowercase()
        return createForBackend(forced)
    }

    internal fun createForBackend(
        backend: String?,
        mpvAvailable: () -> String? = { resolveExecutable("mpv") },
        ffmpegAvailable: () -> String? = { resolveExecutable("ffmpeg") },
        pwCatAvailable: () -> String? = { resolveExecutable("pw-cat") },
        ffplayAvailable: () -> String? = { resolveExecutable("ffplay") },
        javaSoundFactory: () -> AudioPlayer = { JavaSoundAudioPlayer() },
    ): AudioPlayer {
        val forced = backend?.trim()?.lowercase()
        return when (forced) {
            "noop", "off", "none", "disabled" ->
                NoopAudioPlayer(reason = "Аудио отключено (PIXEL_AUDIO_BACKEND=$forced)", backendName = "noop")

            "javasound", "java" ->
                createJavaSoundOrNoop(javaSoundFactory)

            "ffmpeg", "pipewire" ->
                createFfmpegOrFallback(ffmpegAvailable, pwCatAvailable, ffplayAvailable, javaSoundFactory)

            "mpv" ->
                createMpvOrFfmpegOrJavaSound(mpvAvailable, ffmpegAvailable, pwCatAvailable, ffplayAvailable, javaSoundFactory)

            "auto", null, "" ->
                createMpvOrFfmpegOrJavaSound(mpvAvailable, ffmpegAvailable, pwCatAvailable, ffplayAvailable, javaSoundFactory)

            else ->
                // Unknown value: follow auto path.
                createMpvOrFfmpegOrJavaSound(mpvAvailable, ffmpegAvailable, pwCatAvailable, ffplayAvailable, javaSoundFactory)
        }
    }

    private fun createMpvOrFfmpegOrJavaSound(
        mpvAvailable: () -> String?,
        ffmpegAvailable: () -> String?,
        pwCatAvailable: () -> String?,
        ffplayAvailable: () -> String?,
        javaSoundFactory: () -> AudioPlayer,
    ): AudioPlayer {
        val mpvPath = runCatching { mpvAvailable() }.getOrNull()
        if (!mpvPath.isNullOrBlank()) {
            return MpvAudioPlayer(mpvExecutable = mpvPath)
        }
        val ffmpegPlayer = createFfmpegPlayerOrNull(ffmpegAvailable, pwCatAvailable, ffplayAvailable)
        if (ffmpegPlayer != null) return ffmpegPlayer
        return createJavaSoundOrNoop(javaSoundFactory, mpvMissing = true, ffmpegMissing = true)
    }

    private fun createFfmpegOrFallback(
        ffmpegAvailable: () -> String?,
        pwCatAvailable: () -> String?,
        ffplayAvailable: () -> String?,
        javaSoundFactory: () -> AudioPlayer,
    ): AudioPlayer {
        val ffmpegPlayer = createFfmpegPlayerOrNull(ffmpegAvailable, pwCatAvailable, ffplayAvailable)
        if (ffmpegPlayer != null) return ffmpegPlayer
        return createJavaSoundOrNoop(javaSoundFactory, mpvMissing = false, ffmpegMissing = true)
    }

    internal fun createFfmpegPlayerOrNull(
        ffmpegAvailable: () -> String? = { resolveExecutable("ffmpeg") },
        pwCatAvailable: () -> String? = { resolveExecutable("pw-cat") },
        ffplayAvailable: () -> String? = { resolveExecutable("ffplay") },
    ): AudioPlayer? {
        val ffmpeg = runCatching { ffmpegAvailable() }.getOrNull()?.takeIf { it.isNotBlank() }
        val pwCat = runCatching { pwCatAvailable() }.getOrNull()?.takeIf { it.isNotBlank() }
        val ffplay = runCatching { ffplayAvailable() }.getOrNull()?.takeIf { it.isNotBlank() }

        if (ffmpeg != null && pwCat != null) {
            return FfmpegAudioPlayer(
                ffmpegExecutable = ffmpeg,
                pwCatExecutable = pwCat,
                ffplayExecutable = ffplay,
                mode = FfmpegAudioPlayer.Mode.FFMPEG_PW_CAT,
            )
        }
        if (ffplay != null) {
            return FfmpegAudioPlayer(
                ffmpegExecutable = ffmpeg ?: "ffmpeg",
                pwCatExecutable = pwCat,
                ffplayExecutable = ffplay,
                mode = FfmpegAudioPlayer.Mode.FFPLAY,
            )
        }
        return null
    }

    private fun createJavaSoundOrNoop(
        javaSoundFactory: () -> AudioPlayer,
        mpvMissing: Boolean = false,
        ffmpegMissing: Boolean = false,
    ): AudioPlayer {
        return try {
            // Best-effort probe; JavaSound may still work even when mixers list is odd.
            runCatching { AudioSystem.getMixerInfo().toList() }
            javaSoundFactory()
        } catch (t: Throwable) {
            val prefix = buildString {
                if (mpvMissing) append("mpv не найден; ")
                if (ffmpegMissing) append("ffmpeg/pw-cat/ffplay не найдены; ")
            }
            NoopAudioPlayer("Аудио-бэкенд недоступен: ${prefix}${t.message ?: t::class.java.simpleName}")
        }
    }

    internal fun resolveExecutable(name: String): String? {
        val path = System.getenv("PATH") ?: return null
        val sep = File.pathSeparatorChar
        for (dir in path.split(sep)) {
            if (dir.isBlank()) continue
            val candidate = File(dir, name)
            if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
        }
        return null
    }
}
