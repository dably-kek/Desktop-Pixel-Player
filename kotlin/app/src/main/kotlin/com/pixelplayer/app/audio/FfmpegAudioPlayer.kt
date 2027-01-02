package com.pixelplayer.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong

/**
 * Managed audio backend using system ffmpeg (+ pw-cat) or ffplay.
 *
 * Modes:
 * - FFMPEG_PW_CAT: decodes via ffmpeg to raw PCM and pipes to pw-cat (PipeWire).
 * - FFPLAY: delegates playback to ffplay (single process, restarted on seek/pause).
 *
 * Supports local files and remote/HLS URLs supported by ffmpeg/ffplay.
 * All control methods are safe to call from UI thread and never throw.
 */
class FfmpegAudioPlayer(
    private val ffmpegExecutable: String = "ffmpeg",
    private val pwCatExecutable: String? = "pw-cat",
    private val ffplayExecutable: String? = "ffplay",
    private val mode: Mode = Mode.FFMPEG_PW_CAT,
) : AudioPlayer {

    enum class Mode { FFMPEG_PW_CAT, FFPLAY }

    override val backendName: String = when (mode) {
        Mode.FFMPEG_PW_CAT -> "ffmpeg+pw-cat"
        Mode.FFPLAY -> "ffplay"
    }

    private val closed = AtomicBoolean(false)
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val lock = Any()
    private val commandSeq = AtomicLong(0)

    @Volatile private var ffmpegProcess: Process? = null
    @Volatile private var sinkProcess: Process? = null // pw-cat or ffplay
    @Volatile private var pumpThread: Thread? = null
    @Volatile private var stderrThread: Thread? = null
    @Volatile private var ffplayThread: Thread? = null
    @Volatile private var currentSource: AudioSource? = null
    @Volatile private var desiredPlaying: Boolean = false
    @Volatile private var currentPositionMs: Long = 0L
    @Volatile private var currentDurationMs: Long = 0L
    @Volatile private var lastErrorLine: String? = null

    override fun loadAndPlay(source: AudioSource) {
        if (closed.get()) return
        val cmdId = commandSeq.incrementAndGet()
        synchronized(lock) {
            if (closed.get()) return
            desiredPlaying = true
            currentSource = source
            currentPositionMs = 0L
            // keep duration if known from metadata? reset until probed
            currentDurationMs = 0L
            lastErrorLine = null
            stopPipelineLocked(killOnly = true)
            publishLocked(PlaybackStatus.LOADING, source, 0L, 0L, "Запуск ${backendName}...")
            try {
                startPipelineLocked(source, seekSeconds = 0.0, commandId = cmdId)
            } catch (t: Throwable) {
                desiredPlaying = false
                publishLocked(
                    PlaybackStatus.ERROR,
                    source,
                    currentPositionMs,
                    currentDurationMs,
                    "Ошибка запуска ${backendName}: ${t.message ?: t::class.java.simpleName}",
                )
            }
        }
    }

    override fun play() {
        if (closed.get()) return
        val cmdId = commandSeq.incrementAndGet()
        synchronized(lock) {
            if (closed.get()) return
            val src = currentSource ?: _state.value.source ?: return
            val st = _state.value
            if (st.status == PlaybackStatus.PLAYING || st.status == PlaybackStatus.LOADING) return
            desiredPlaying = true
            currentSource = src
            lastErrorLine = null
            stopPipelineLocked(killOnly = true)
            val seekSec = (currentPositionMs.coerceAtLeast(0L)).toDouble() / 1000.0
            publishLocked(PlaybackStatus.LOADING, src, currentPositionMs, currentDurationMs, "Запуск ${backendName}...")
            try {
                startPipelineLocked(src, seekSeconds = seekSec, commandId = cmdId)
            } catch (t: Throwable) {
                desiredPlaying = false
                publishLocked(
                    PlaybackStatus.ERROR,
                    src,
                    currentPositionMs,
                    currentDurationMs,
                    "Ошибка запуска ${backendName}: ${t.message ?: t::class.java.simpleName}",
                )
            }
        }
    }

    override fun pause() {
        if (closed.get()) return
        synchronized(lock) {
            if (closed.get()) return
            desiredPlaying = false
            val src = currentSource ?: _state.value.source
            // Stop pipeline but keep position.
            stopPipelineLocked(killOnly = true)
            publishLocked(
                status = if (src == null) PlaybackStatus.IDLE else PlaybackStatus.PAUSED,
                source = src,
                positionMs = currentPositionMs,
                durationMs = currentDurationMs,
                message = null,
            )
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
        val cmdId = commandSeq.incrementAndGet()
        synchronized(lock) {
            if (closed.get()) return
            val src = currentSource ?: _state.value.source ?: return
            val f = fraction.coerceIn(0f, 1f)
            val dur = effectiveDurationMsLocked()
            val targetMs = if (dur > 0L) ((dur.toDouble() * f.toDouble()).roundToLong()) else 0L
            currentPositionMs = targetMs.coerceAtLeast(0L)
            val shouldPlay = desiredPlaying || _state.value.status == PlaybackStatus.PLAYING || _state.value.status == PlaybackStatus.LOADING || _state.value.status == PlaybackStatus.BUFFERING
            desiredPlaying = shouldPlay
            lastErrorLine = null
            stopPipelineLocked(killOnly = true)
            if (shouldPlay) {
                publishLocked(PlaybackStatus.LOADING, src, currentPositionMs, maxOf(currentDurationMs, dur), null)
                try {
                    startPipelineLocked(src, seekSeconds = currentPositionMs.toDouble() / 1000.0, commandId = cmdId)
                } catch (t: Throwable) {
                    desiredPlaying = false
                    publishLocked(
                        PlaybackStatus.ERROR,
                        src,
                        currentPositionMs,
                        maxOf(currentDurationMs, dur),
                        "Ошибка запуска ${backendName}: ${t.message ?: t::class.java.simpleName}",
                    )
                }
            } else {
                publishLocked(PlaybackStatus.PAUSED, src, currentPositionMs, maxOf(currentDurationMs, dur), null)
            }
        }
    }

    override fun stop() {
        if (closed.get()) return
        synchronized(lock) {
            desiredPlaying = false
            commandSeq.incrementAndGet() // invalidate in-flight workers
            val src = currentSource ?: _state.value.source
            stopPipelineLocked(killOnly = true)
            currentPositionMs = 0L
            publishLocked(PlaybackStatus.IDLE, src, 0L, currentDurationMs, null)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) {
            desiredPlaying = false
            commandSeq.incrementAndGet()
            stopPipelineLocked(killOnly = true)
            publishLocked(PlaybackStatus.IDLE, currentSource, 0L, currentDurationMs, null)
        }
    }

    private fun startPipelineLocked(source: AudioSource, seekSeconds: Double, commandId: Long) {
        check(!closed.get())
        when (mode) {
            Mode.FFMPEG_PW_CAT -> startPipeModeLocked(source, seekSeconds, commandId)
            Mode.FFPLAY -> startFfplayModeLocked(source, seekSeconds, commandId)
        }
    }

    private fun startPipeModeLocked(source: AudioSource, seekSeconds: Double, commandId: Long) {
        val ffmpeg = ffmpegExecutable
        val pwcat = pwCatExecutable ?: throw IllegalStateException("pw-cat не найден")
        val input = source.toFfmpegInput()

        val ffmpegCmd = buildList {
            add(ffmpeg)
            add("-hide_banner")
            add("-loglevel"); add("error")
            add("-nostdin")
            if (seekSeconds > 0.01) {
                add("-ss"); add(formatSeconds(seekSeconds))
            }
            // For remote/HLS, allow reconnect a bit.
            if (source is AudioSource.RemoteUrl) {
                add("-reconnect"); add("1")
                add("-reconnect_streamed"); add("1")
                add("-reconnect_delay_max"); add("5")
            }
            add("-i"); add(input)
            add("-vn"); add("-sn"); add("-dn")
            add("-ac"); add("2")
            add("-ar"); add("44100")
            add("-f"); add("s16le")
            add("pipe:1")
        }

        val pwCatCmd = listOf(
            pwcat,
            "--playback",
            "--raw",
            "--rate", "44100",
            "--channels", "2",
            "--format", "s16",
            "--media-name", "PixelPlayer",
            "-",
        )

        val ff = try {
            ProcessBuilder(ffmpegCmd).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            throw IOException("Не удалось запустить ffmpeg (${t.message ?: t::class.java.simpleName})", t)
        }
        val pw = try {
            ProcessBuilder(pwCatCmd).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            runCatching { ff.destroyForcibly() }
            runCatching { ff.waitFor(500, TimeUnit.MILLISECONDS) }
            throw IOException("Не удалось запустить pw-cat (${t.message ?: t::class.java.simpleName})", t)
        }

        ffmpegProcess = ff
        sinkProcess = pw
        currentPositionMs = (seekSeconds * 1000.0).roundToLong().coerceAtLeast(0L)

        // Drain pw-cat stderr to avoid blocking (and capture errors).
        val pwErrThread = Thread({
            runCatching {
                pw.errorStream.bufferedReader(Charsets.UTF_8).use { br ->
                    while (!Thread.currentThread().isInterrupted && !closed.get()) {
                        val line = br.readLine() ?: break
                        if (line.isNotBlank()) lastErrorLine = line.trim().take(300)
                    }
                }
            }
        }, "pixel-ffmpeg-pwcat-stderr").apply { isDaemon = true; start() }

        // Capture ffmpeg stderr (duration / errors)
        stderrThread = Thread({
            runCatching {
                ff.errorStream.bufferedReader(Charsets.UTF_8).use { br ->
                    while (!Thread.currentThread().isInterrupted && !closed.get()) {
                        val line = br.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        parseDurationLine(trimmed)?.let { durMs ->
                            currentDurationMs = maxOf(currentDurationMs, durMs)
                            val st = _state.value
                            if (st.source == source && st.status != PlaybackStatus.ERROR) {
                                _state.value = st.copy(durationMs = maxOf(st.durationMs, durMs))
                            }
                        }
                        // keep last meaningful line for error reporting
                        if (!trimmed.startsWith("frame=") && !trimmed.startsWith("size=")) {
                            lastErrorLine = trimmed.take(300)
                        }
                    }
                }
            }
        }, "pixel-ffmpeg-stderr").apply { isDaemon = true; start() }

        val baseSeekMs = currentPositionMs
        pumpThread = Thread({
            var bytesPumped = 0L
            val bytesPerSecond = 44100L * 2L * 2L
            var ffExit: Int? = null
            var pwDiedEarly = false
            try {
                BufferedInputStream(ff.inputStream).use { inputStream ->
                    BufferedOutputStream(pw.outputStream).use { out ->
                        val buf = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                        while (!Thread.currentThread().isInterrupted && !closed.get()) {
                            if (commandSeq.get() != commandId) return@Thread
                            val n = inputStream.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            out.flush()
                            bytesPumped += n.toLong()
                            val pos = baseSeekMs + ((bytesPumped * 1000.0) / bytesPerSecond.toDouble()).roundToLong()
                            currentPositionMs = pos
                            if (commandSeq.get() == commandId && desiredPlaying && !closed.get()) {
                                val st = _state.value
                                if (st.status == PlaybackStatus.LOADING || st.status == PlaybackStatus.PLAYING || st.status == PlaybackStatus.BUFFERING) {
                                    _state.value = st.copy(
                                        status = PlaybackStatus.PLAYING,
                                        source = source,
                                        positionMs = pos,
                                        durationMs = maxOf(st.durationMs, currentDurationMs),
                                        message = null,
                                    )
                                }
                            }
                            if (!pw.isAlive) { pwDiedEarly = true; break }
                        }
                        runCatching { out.flush() }
                    }
                }
                // ffmpeg stdout EOF. Close pw-cat stdin (done by use{}) so it can drain.
                ffExit = runCatching { ff.waitFor(2, TimeUnit.SECONDS).let { if (it) ff.exitValue() else null } }.getOrNull()
                if (ffExit == null) {
                    // still running? wait a bit more
                    ffExit = runCatching { if (ff.waitFor(3, TimeUnit.SECONDS)) ff.exitValue() else null }.getOrNull()
                }
                if (!pwDiedEarly) {
                    // let pw-cat drain
                    runCatching { pw.waitFor(5, TimeUnit.SECONDS) }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                if (!closed.get() && commandSeq.get() == commandId) {
                    lastErrorLine = t.message ?: lastErrorLine
                }
            } finally {
                val pwExit = runCatching { if (pw.isAlive) null else pw.exitValue() }.getOrNull()
                // Ensure processes are not left running (if we broke early)
                cleanupProcess(ff)
                cleanupProcess(pw)
                runCatching { pwErrThread.join(200) }
                runCatching { stderrThread?.join(200) }

                if (closed.get() || commandSeq.get() != commandId) return@Thread

                val finalPos = currentPositionMs
                val errLine = lastErrorLine
                val ffCode = ffExit ?: runCatching { ff.exitValue() }.getOrNull()
                val pwCode = pwExit ?: runCatching { pw.exitValue() }.getOrNull()

                if (pwDiedEarly && pwCode != 0) {
                    publishAsyncError(commandId, source, "pw-cat завершился с ошибкой${pwCode?.let { " (код $it)" } ?: ""}${errLine?.let { ": $it" } ?: ""}")
                    return@Thread
                }

                if (ffCode != null && ffCode != 0 && desiredPlaying) {
                    publishAsyncError(commandId, source, "ffmpeg завершился с ошибкой (код $ffCode)${errLine?.let { ": $it" } ?: ""}")
                    return@Thread
                }

                // Natural EOF or stopped-after-pump: if desiredPlaying still true and ffmpeg ended cleanly, mark idle (finished).
                if (desiredPlaying && !pwDiedEarly) {
                    desiredPlaying = false
                    val dur = maxOf(currentDurationMs, finalPos)
                    publishAsyncState(commandId, PlaybackStatus.IDLE, source, if (dur > 0L) dur else finalPos, dur, null)
                }
            }
        }, "pixel-ffmpeg-pump").apply { isDaemon = true; start() }

        // Mark as playing optimistically; pump thread will keep updating.
        publishLocked(PlaybackStatus.PLAYING, source, currentPositionMs, currentDurationMs, null)
    }

    private fun startFfplayModeLocked(source: AudioSource, seekSeconds: Double, commandId: Long) {
        val ffplay = ffplayExecutable ?: throw IllegalStateException("ffplay не найден")
        val input = source.toFfmpegInput()
        val cmd = buildList {
            add(ffplay)
            add("-nodisp")
            add("-autoexit")
            add("-loglevel"); add("error")
            add("-vn")
            add("-infbuf")
            if (seekSeconds > 0.01) {
                add("-ss"); add(formatSeconds(seekSeconds))
            }
            add("-i"); add(input)
        }

        val proc = try {
            ProcessBuilder(cmd).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            throw IOException("Не удалось запустить ffplay (${t.message ?: t::class.java.simpleName})", t)
        }
        sinkProcess = proc
        ffmpegProcess = null
        currentPositionMs = (seekSeconds * 1000.0).roundToLong().coerceAtLeast(0L)

        stderrThread = Thread({
            runCatching {
                proc.errorStream.bufferedReader(Charsets.UTF_8).use { br ->
                    while (!Thread.currentThread().isInterrupted && !closed.get()) {
                        val line = br.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        parseDurationLine(trimmed)?.let { durMs ->
                            currentDurationMs = maxOf(currentDurationMs, durMs)
                            val st = _state.value
                            if (st.source == source && st.status != PlaybackStatus.ERROR) {
                                _state.value = st.copy(durationMs = maxOf(st.durationMs, durMs))
                            }
                        }
                        if (!trimmed.startsWith("frame=") && !trimmed.startsWith("size=")) {
                            lastErrorLine = trimmed.take(300)
                        }
                    }
                }
            }
        }, "pixel-ffplay-stderr").apply { isDaemon = true; start() }

        val baseSeekMs = currentPositionMs
        val startedAt = System.currentTimeMillis()
        ffplayThread = Thread({
            try {
                // Position updater loop while process is alive.
                while (!Thread.currentThread().isInterrupted && !closed.get()) {
                    if (commandSeq.get() != commandId) return@Thread
                    if (!proc.isAlive) break
                    val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                    val pos = baseSeekMs + elapsed
                    currentPositionMs = pos
                    val st = _state.value
                    if (st.status == PlaybackStatus.LOADING || st.status == PlaybackStatus.PLAYING) {
                        _state.value = st.copy(
                            status = PlaybackStatus.PLAYING,
                            source = source,
                            positionMs = pos,
                            durationMs = maxOf(st.durationMs, currentDurationMs),
                            message = null,
                        )
                    }
                    Thread.sleep(250)
                }

                val exited = proc.waitFor(500, TimeUnit.MILLISECONDS)
                if (!exited) {
                    // Still alive but loop ended due to command change/close; killer will handle.
                    return@Thread
                }
                if (closed.get() || commandSeq.get() != commandId) return@Thread
                val code = proc.exitValue()
                if (code == 0) {
                    desiredPlaying = false
                    val dur = maxOf(currentDurationMs, currentPositionMs)
                    publishAsyncState(commandId, PlaybackStatus.IDLE, source, if (dur > 0L) dur else currentPositionMs, dur, null)
                } else {
                    val err = lastErrorLine ?: "ffplay завершился с ошибкой (код $code)"
                    publishAsyncError(commandId, source, err)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                if (!closed.get() && commandSeq.get() == commandId) {
                    publishAsyncError(commandId, source, t.message ?: "Ошибка ffplay")
                }
            } finally {
                cleanupProcess(proc)
                runCatching { stderrThread?.join(200) }
            }
        }, "pixel-ffplay-watch").apply { isDaemon = true; start() }

        publishLocked(PlaybackStatus.PLAYING, source, currentPositionMs, currentDurationMs, null)
    }

    private fun stopPipelineLocked(killOnly: Boolean) {
        val ff = ffmpegProcess
        val sink = sinkProcess
        val pump = pumpThread
        val err = stderrThread
        val ffplayWatch = ffplayThread

        ffmpegProcess = null
        sinkProcess = null
        pumpThread = null
        stderrThread = null
        ffplayThread = null

        // Close sink stdin first to allow graceful drain for pw-cat when natural EOF was already handled.
        // For forced stop, just destroy.
        if (sink != null) {
            if (!killOnly) {
                runCatching { sink.outputStream.close() }
            } else {
                runCatching { sink.outputStream.close() }
                destroyProcess(sink)
            }
        }
        if (ff != null) {
            runCatching { ff.outputStream.close() }
            runCatching { ff.inputStream.close() }
            destroyProcess(ff)
        }

        if (sink != null && !killOnly) {
            // give it a moment to exit after stdin close
            runCatching {
                if (!sink.waitFor(800, TimeUnit.MILLISECONDS)) destroyProcess(sink)
            }
        }

        runCatching { pump?.interrupt() }
        runCatching { ffplayWatch?.interrupt() }
        runCatching { err?.interrupt() }

        // Do NOT join here: callers may hold `lock` (publishAsync* also needs it).
        // Threads are daemons and will exit once processes/streams are closed.

        // Final safety: ensure processes are gone.
        if (ff != null) cleanupProcess(ff)
        if (sink != null) cleanupProcess(sink)
    }

    private fun destroyProcess(proc: Process) {
        runCatching {
            if (proc.isAlive) {
                proc.destroy()
                if (!proc.waitFor(200, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                    proc.waitFor(500, TimeUnit.MILLISECONDS)
                }
            } else {
                runCatching { proc.waitFor(50, TimeUnit.MILLISECONDS) }
            }
        }
    }

    private fun cleanupProcess(proc: Process) {
        destroyProcess(proc)
        runCatching { proc.inputStream.close() }
        runCatching { proc.errorStream.close() }
        runCatching { proc.outputStream.close() }
    }

    private fun publishLocked(
        status: PlaybackStatus,
        source: AudioSource?,
        positionMs: Long,
        durationMs: Long,
        message: String?,
    ) {
        if (closed.get()) return
        currentPositionMs = positionMs.coerceAtLeast(0L)
        currentDurationMs = maxOf(currentDurationMs, durationMs.coerceAtLeast(0L))
        _state.value = PlaybackState(
            status = status,
            source = source,
            positionMs = currentPositionMs,
            durationMs = maxOf(durationMs.coerceAtLeast(0L), currentDurationMs),
            message = message,
        )
    }

    private fun publishAsyncState(commandId: Long, status: PlaybackStatus, source: AudioSource?, positionMs: Long, durationMs: Long, message: String?) {
        synchronized(lock) {
            if (closed.get() || commandSeq.get() != commandId) return
            publishLocked(status, source, positionMs, durationMs, message)
        }
    }

    private fun publishAsyncError(commandId: Long, source: AudioSource?, message: String) {
        synchronized(lock) {
            if (closed.get() || commandSeq.get() != commandId) return
            desiredPlaying = false
            publishLocked(PlaybackStatus.ERROR, source, currentPositionMs, currentDurationMs, message)
        }
    }

    private fun effectiveDurationMsLocked(): Long {
        val fromState = _state.value.durationMs
        return maxOf(currentDurationMs, fromState)
    }

    internal fun debugProcessCountForTests(): Int {
        val a = ffmpegProcess?.let { if (it.isAlive) 1 else 0 } ?: 0
        val b = sinkProcess?.let { if (it.isAlive) 1 else 0 } ?: 0
        return a + b
    }

    companion object {
        internal fun formatSeconds(seconds: Double): String {
            val s = if (seconds.isFinite() && seconds > 0) seconds else 0.0
            return String.format(Locale.US, "%.3f", s)
        }

        internal fun parseDurationLine(line: String): Long? {
            // ffmpeg prints: "Duration: 00:01:23.45, start: ..."
            val idx = line.indexOf("Duration:")
            if (idx < 0) return null
            val tail = line.substring(idx + "Duration:".length).trim()
            val timeToken = tail.substringBefore(',').trim()
            if (timeToken.isBlank() || timeToken == "N/A") return null
            return parseHmsToMs(timeToken)
        }

        internal fun parseHmsToMs(token: String): Long? {
            // HH:MM:SS.mmm (seconds can have decimals)
            val parts = token.split(":")
            if (parts.size != 3) return null
            val h = parts[0].toLongOrNull() ?: return null
            val m = parts[1].toLongOrNull() ?: return null
            val sec = parts[2].toDoubleOrNull() ?: return null
            if (h < 0 || m < 0 || sec < 0) return null
            return ((h * 3600_000.0) + (m * 60_000.0) + (sec * 1000.0)).roundToLong()
        }

        internal fun isProcessAlive(proc: Process?): Boolean = proc?.isAlive == true
    }
}

private fun AudioSource.toFfmpegInput(): String = when (this) {
    is AudioSource.LocalFile -> {
        val f = File(path)
        if (!f.exists() || !f.isFile) throw IOException("Файл не найден: ${f.path}")
        f.absolutePath
    }
    is AudioSource.RemoteUrl -> url
}
