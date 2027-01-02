package com.pixelplayer.app.audio

import java.io.File
import javax.sound.sampled.AudioSystem

object AudioPlayerFactory {
    fun create(): AudioPlayer {
        val forced = System.getenv("PIXEL_AUDIO_BACKEND")?.trim()?.lowercase()
        return when (forced) {
            "noop", "off", "none", "disabled" ->
                NoopAudioPlayer(reason = "Аудио отключено (PIXEL_AUDIO_BACKEND=$forced)", backendName = "noop")

            "javasound", "java" ->
                createJavaSoundOrNoop()

            "mpv" ->
                createMpvOrFallback(preferJavaSoundFallback = true)

            "auto", null, "" ->
                createMpvOrFallback(preferJavaSoundFallback = true)

            else ->
                // Unknown value: be safe and follow auto path (mpv -> javasound -> noop).
                createMpvOrFallback(preferJavaSoundFallback = true)
        }
    }

    internal fun createForBackend(
        backend: String?,
        mpvAvailable: () -> String? = { resolveExecutable("mpv") },
        javaSoundFactory: () -> AudioPlayer = { JavaSoundAudioPlayer() },
    ): AudioPlayer {
        val forced = backend?.trim()?.lowercase()
        return when (forced) {
            "noop", "off", "none", "disabled" ->
                NoopAudioPlayer(reason = "Аудио отключено (PIXEL_AUDIO_BACKEND=$forced)", backendName = "noop")

            "javasound", "java" ->
                runCatching { javaSoundFactory() }.getOrElse { t ->
                    NoopAudioPlayer("Аудио-бэкенд JavaSound недоступен: ${t.message ?: t::class.java.simpleName}")
                }

            "mpv", "auto", null, "" -> {
                val mpvPath = runCatching { mpvAvailable() }.getOrNull()
                if (!mpvPath.isNullOrBlank()) {
                    MpvAudioPlayer(mpvExecutable = mpvPath)
                } else {
                    runCatching { javaSoundFactory() }.getOrElse { t ->
                        NoopAudioPlayer("Аудио-бэкенд недоступен (mpv не найден, JavaSound ошибка: ${t.message ?: t::class.java.simpleName})")
                    }
                }
            }

            else -> {
                val mpvPath = runCatching { mpvAvailable() }.getOrNull()
                if (!mpvPath.isNullOrBlank()) {
                    MpvAudioPlayer(mpvExecutable = mpvPath)
                } else {
                    runCatching { javaSoundFactory() }.getOrElse { t ->
                        NoopAudioPlayer("Аудио-бэкенд недоступен (mpv не найден, JavaSound ошибка: ${t.message ?: t::class.java.simpleName})")
                    }
                }
            }
        }
    }

    private fun createMpvOrFallback(preferJavaSoundFallback: Boolean): AudioPlayer {
        val mpvPath = resolveExecutable("mpv")
        if (!mpvPath.isNullOrBlank()) {
            return MpvAudioPlayer(mpvExecutable = mpvPath)
        }
        if (!preferJavaSoundFallback) {
            return NoopAudioPlayer("mpv не найден в PATH")
        }
        return createJavaSoundOrNoop(mpvMissing = true)
    }

    private fun createJavaSoundOrNoop(mpvMissing: Boolean = false): AudioPlayer {
        return try {
            // Best-effort probe; JavaSound may still work even when mixers list is odd.
            runCatching { AudioSystem.getMixerInfo().toList() }
            JavaSoundAudioPlayer()
        } catch (t: Throwable) {
            val prefix = if (mpvMissing) "mpv не найден; " else ""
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
