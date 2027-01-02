package com.pixelplayer.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.roundToLong

/**
 * JVM/desktop audio backend based on javax.sound.sampled.
 *
 * Supports formats the local Java Sound stack can decode (typically WAV/AIFF/AU;
 * MP3 may work only when an SPI is installed). Unsupported sources are reported
 * as ERROR state (no crash). Designed as a safe optional backend.
 */
class JavaSoundAudioPlayer : AudioPlayer {
    override val backendName: String = "javasound"

    private val closed = AtomicBoolean(false)
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val workerLock = Any()
    @Volatile private var worker: Thread? = null
    private val currentCommand = AtomicReference<Command?>(null)
    private val activeLine = AtomicReference<SourceDataLine?>(null)
    private val commandSeq = java.util.concurrent.atomic.AtomicLong(0)

    internal data class Command(
        val id: Long,
        val source: AudioSource,
        val seekFraction: Float = 0f,
        val autoplay: Boolean = true,
    )

    override fun loadAndPlay(source: AudioSource) {
        if (closed.get()) return
        startWorker(newCommand(source = source, seekFraction = 0f, autoplay = true))
    }

    override fun play() {
        if (closed.get()) return
        val st = _state.value
        val src = st.source ?: return
        if (st.status == PlaybackStatus.PLAYING || st.status == PlaybackStatus.LOADING) return
        val fraction = fractionFromState(st)
        startWorker(newCommand(source = src, seekFraction = fraction, autoplay = true))
    }

    private fun newCommand(source: AudioSource, seekFraction: Float, autoplay: Boolean): Command {
        return Command(
            id = commandSeq.incrementAndGet(),
            source = source,
            seekFraction = seekFraction,
            autoplay = autoplay,
        )
    }

    override fun pause() {
        if (closed.get()) return
        val st = _state.value
        if (st.status == PlaybackStatus.PLAYING || st.status == PlaybackStatus.LOADING || st.status == PlaybackStatus.BUFFERING) {
            // Signal worker to pause by replacing command with null and interrupting.
            currentCommand.set(null)
            activeLine.getAndSet(null)?.let { line ->
                runCatching { line.stop() }
                runCatching { line.close() }
            }
            worker?.interrupt()
            _state.value = st.copy(status = PlaybackStatus.PAUSED, message = null)
        }
    }

    override fun togglePlayPause() {
        when (_state.value.status) {
            PlaybackStatus.PLAYING, PlaybackStatus.LOADING, PlaybackStatus.BUFFERING -> pause()
            else -> play()
        }
    }

    override fun seekToFraction(fraction: Float) {
        if (closed.get()) return
        val st = _state.value
        val src = st.source ?: return
        val f = fraction.coerceIn(0f, 1f)
        val dur = st.durationMs.coerceAtLeast(0L)
        val targetPos = (dur * f).toLong()
        val shouldPlay = st.status == PlaybackStatus.PLAYING || st.status == PlaybackStatus.LOADING || st.status == PlaybackStatus.BUFFERING
        _state.value = st.copy(positionMs = targetPos, message = null, status = if (shouldPlay) PlaybackStatus.LOADING else st.status)
        if (shouldPlay) {
            startWorker(newCommand(source = src, seekFraction = f, autoplay = true))
        } else {
            // Paused/idle seek: remember position; next play() will seek using positionMs.
            _state.value = _state.value.copy(
                positionMs = targetPos,
                status = if (st.status == PlaybackStatus.ERROR) PlaybackStatus.IDLE else st.status,
            )
        }
    }

    override fun stop() {
        if (closed.get()) return
        currentCommand.set(null)
        activeLine.getAndSet(null)?.let { line ->
            runCatching { line.stop() }
            runCatching { line.close() }
        }
        worker?.interrupt()
        _state.value = PlaybackState(status = PlaybackStatus.IDLE, source = _state.value.source)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        currentCommand.set(null)
        activeLine.getAndSet(null)?.let { line ->
            runCatching { line.stop() }
            runCatching { line.close() }
        }
        val w = worker
        worker = null
        w?.interrupt()
        _state.value = PlaybackState(status = PlaybackStatus.IDLE)
    }

    private fun startWorker(command: Command) {
        if (closed.get()) return
        currentCommand.set(command)
        activeLine.getAndSet(null)?.let { old ->
            runCatching { old.stop() }
            runCatching { old.close() }
        }
        _state.value = PlaybackState(
            status = PlaybackStatus.LOADING,
            source = command.source,
            positionMs = (command.seekFraction.coerceIn(0f, 1f) * _state.value.durationMs.coerceAtLeast(0L)).toLong(),
            durationMs = _state.value.durationMs,
            message = "Загрузка аудио...",
        )
        synchronized(workerLock) {
            val existing = worker
            if (existing != null && existing.isAlive) {
                existing.interrupt()
            }
            val t = Thread({ runWorker(command.id) }, "pixel-audio-player").apply {
                isDaemon = true
            }
            worker = t
            t.start()
        }
    }

    private fun runWorker(commandId: Long) {
        val cmd = currentCommand.get() ?: return
        if (cmd.id != commandId) return
        var line: SourceDataLine? = null
        var raw: AudioInputStream? = null
        var pcm: AudioInputStream? = null
        try {
            val opened = openPcmStream(cmd.source)
            raw = opened.raw
            pcm = opened.pcm
            val format = pcm.format
            val durationMs = opened.durationMs
            val totalFrames = opened.totalFrames
            val frameSize = format.frameSize.coerceAtLeast(1)
            val frameRate = format.frameRate.takeIf { it > 0f } ?: 44100f

            val targetFrame = if (totalFrames > 0) {
                (totalFrames.toDouble() * cmd.seekFraction.coerceIn(0f, 1f)).toLong().coerceIn(0L, totalFrames)
            } else 0L
            if (targetFrame > 0) {
                skipFrames(pcm, targetFrame, frameSize)
            }

            val info = DataLine.Info(SourceDataLine::class.java, format)
            line = (AudioSystem.getLine(info) as SourceDataLine)
            line.open(format)
            line.start()
            activeLine.set(line)

            var framesPlayed = targetFrame
            val buffer = ByteArray(8192)
            updatePlayingState(cmd, framesPlayed, frameRate, durationMs, PlaybackStatus.PLAYING, null)

            while (!Thread.currentThread().isInterrupted && !closed.get()) {
                val active = currentCommand.get() ?: break
                if (active.id != commandId) break // replaced by newer command
                val read = pcm.read(buffer)
                if (read <= 0) {
                    val finalPos = if (durationMs > 0) durationMs else ((framesPlayed * 1000.0) / frameRate).roundToLong()
                    if (currentCommand.get()?.id == commandId && !closed.get()) {
                        _state.value = PlaybackState(
                            status = PlaybackStatus.IDLE,
                            source = cmd.source,
                            positionMs = finalPos,
                            durationMs = durationMs.coerceAtLeast(finalPos),
                            message = null,
                        )
                    }
                    return
                }
                line.write(buffer, 0, read)
                framesPlayed += (read / frameSize).toLong()
                updatePlayingState(cmd, framesPlayed, frameRate, durationMs, PlaybackStatus.PLAYING, null)
            }

            // Interrupted/replaced: pause/stop paths manage state.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            // pause/replace/close path - state is managed by caller.
        } catch (t: Throwable) {
            if (closed.get()) return
            val active = currentCommand.get()
            // Ignore errors from stale workers.
            if (active != null && active.id != commandId) return
            _state.value = PlaybackState(
                status = PlaybackStatus.ERROR,
                source = cmd.source,
                positionMs = _state.value.positionMs,
                durationMs = _state.value.durationMs,
                message = friendlyError(t),
            )
        } finally {
            if (activeLine.get() === line) {
                activeLine.compareAndSet(line, null)
            }
            try { line?.drain() } catch (_: Throwable) {}
            try { line?.stop() } catch (_: Throwable) {}
            try { line?.close() } catch (_: Throwable) {}
            try { pcm?.close() } catch (_: Throwable) {}
            try { raw?.close() } catch (_: Throwable) {}
        }
    }

    private fun updatePlayingState(
        cmd: Command,
        framesPlayed: Long,
        frameRate: Float,
        durationMs: Long,
        status: PlaybackStatus,
        message: String?,
    ) {
        if (closed.get()) return
        val active = currentCommand.get() ?: return
        if (active.id != cmd.id) return
        val pos = ((framesPlayed * 1000.0) / frameRate).roundToLong().coerceAtLeast(0L)
        val dur = if (durationMs > 0) durationMs else pos
        _state.value = PlaybackState(
            status = status,
            source = cmd.source,
            positionMs = pos,
            durationMs = dur,
            message = message,
        )
    }

    private data class OpenedStream(
        val raw: AudioInputStream,
        val pcm: AudioInputStream,
        val durationMs: Long,
        val totalFrames: Long,
    )

    private fun openPcmStream(source: AudioSource): OpenedStream {
        val input = when (source) {
            is AudioSource.LocalFile -> {
                val file = File(source.path)
                if (!file.exists() || !file.isFile) error("Файл не найден: ${file.path}")
                AudioSystem.getAudioInputStream(BufferedInputStream(file.inputStream()))
            }
            is AudioSource.RemoteUrl -> {
                val uri = URI(source.url)
                AudioSystem.getAudioInputStream(BufferedInputStream(uri.toURL().openStream()))
            }
        }
        val baseFormat = input.format
        val decodedFormat = AudioFormat(
            AudioFormat.Encoding.PCM_SIGNED,
            if (baseFormat.sampleRate > 0) baseFormat.sampleRate else 44100f,
            16,
            baseFormat.channels.coerceAtLeast(1),
            baseFormat.channels.coerceAtLeast(1) * 2,
            if (baseFormat.sampleRate > 0) baseFormat.sampleRate else 44100f,
            false,
        )
        val pcm = if (isPcmSigned16(baseFormat)) input else AudioSystem.getAudioInputStream(decodedFormat, input)
        val frameLength = pcm.frameLength
        val durationMs = if (frameLength > 0 && pcm.format.frameRate > 0f) {
            ((frameLength * 1000.0) / pcm.format.frameRate).roundToLong()
        } else 0L
        return OpenedStream(raw = input, pcm = pcm, durationMs = durationMs, totalFrames = frameLength)
    }

    private fun isPcmSigned16(format: AudioFormat): Boolean {
        return format.encoding == AudioFormat.Encoding.PCM_SIGNED && format.sampleSizeInBits == 16
    }

    private fun skipFrames(stream: AudioInputStream, framesToSkip: Long, frameSize: Int) {
        var remainingBytes = framesToSkip * frameSize
        val buf = ByteArray(8192)
        while (remainingBytes > 0) {
            val toRead = minOf(remainingBytes.toInt().coerceAtLeast(1), buf.size)
            val read = stream.read(buf, 0, toRead)
            if (read <= 0) break
            remainingBytes -= read.toLong()
        }
    }

    private fun fractionFromState(st: PlaybackState): Float {
        val dur = st.durationMs
        if (dur <= 0L) return 0f
        return (st.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    }

    private fun friendlyError(t: Throwable): String {
        val msg = t.message?.takeIf { it.isNotBlank() }
        return when (t) {
            is javax.sound.sampled.UnsupportedAudioFileException -> "Формат аудио не поддерживается бэкендом"
            is java.io.FileNotFoundException -> "Аудиофайл не найден"
            is java.net.UnknownHostException -> "Нет сети для аудио URL"
            is SecurityException -> "Нет доступа к аудиоустройству/файлу"
            else -> "Ошибка воспроизведения${if (msg != null) ": $msg" else ""}"
        }
    }
}
