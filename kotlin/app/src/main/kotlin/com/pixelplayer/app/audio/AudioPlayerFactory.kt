package com.pixelplayer.app.audio

import javax.sound.sampled.AudioSystem

object AudioPlayerFactory {
    fun create(): AudioPlayer {
        val forced = System.getenv("PIXEL_AUDIO_BACKEND")?.trim()?.lowercase()
        if (forced == "noop" || forced == "off" || forced == "none" || forced == "disabled") {
            return NoopAudioPlayer("Аудио отключено (PIXEL_AUDIO_BACKEND=$forced)")
        }

        return try {
            // Probe: on headless/minimal JVMs mixers may be absent. We still keep this best-effort.
            val mixers = runCatching { AudioSystem.getMixerInfo().toList() }.getOrDefault(emptyList())
            // Even if mixers list is empty, JavaSound may still work; only hard-fail on explicit no-audio env.
            // Keep JavaSound as default safe backend; runtime errors are surfaced via PlaybackState.
            if (forced == "java" || forced == "javasound" || forced == null || forced.isEmpty() || mixers.isNotEmpty() || mixers.isEmpty()) {
                JavaSoundAudioPlayer()
            } else {
                NoopAudioPlayer("Аудио-бэкенд недоступен")
            }
        } catch (t: Throwable) {
            NoopAudioPlayer("Аудио-бэкенд недоступен: ${t.message ?: t::class.java.simpleName}")
        }
    }
}
