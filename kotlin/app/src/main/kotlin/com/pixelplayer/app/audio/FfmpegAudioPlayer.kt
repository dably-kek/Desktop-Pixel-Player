package com.pixelplayer.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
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
    private val startupTimeoutMs: Long = DEFAULT_STARTUP_TIMEOUT_MS,
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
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
    @Volatile private var pwCatStderrThread: Thread? = null
    @Volatile private var ffplayThread: Thread? = null
    @Volatile private var watchdogThread: Thread? = null
    @Volatile private var currentSource: AudioSource? = null
    @Volatile private var desiredPlaying: Boolean = false
    @Volatile private var currentPositionMs: Long = 0L
    @Volatile private var currentDurationMs: Long = 0L
    @Volatile private var lastErrorLine: String? = null
    private val lastProgressAtMs = AtomicLong(0L)

    override fun loadAndPlay(source: AudioSource) {
        if (closed.get()) return
        val cmdId = commandSeq.incrementAndGet()
        synchronized(lock) {
            if (closed.get()) return
            desiredPlaying = true
            currentSource = source
            currentPositionMs = 0L
            currentDurationMs = 0L
            lastErrorLine = null
            lastProgressAtMs.set(System.currentTimeMillis())
            stopPipelineLocked(killOnly = true)
            publishLocked(PlaybackStatus.LOADING, source, 0L, 0L, "Запуск ${backendName}...")
            try {
                startPipelineLocked(source, seekSeconds = 0.0, commandId = cmdId)
            } catch (t: Throwable) {
                val reason = formatLaunchError(backendName, t, lastErrorLine)
                if (desiredPlaying && canFallbackToFfplay()) {
                    runCatching { stopPipelineLocked(killOnly = true) }
                    lastErrorLine = null
                    publishLocked(PlaybackStatus.LOADING, source, currentPositionMs, currentDurationMs, "Fallback на ffplay: $reason")
                    try {
                        startFfplayModeLocked(source, seekSeconds = 0.0, commandId = cmdId, ffplayOverride = ffplayExecutable)
                    } catch (t2: Throwable) {
                        desiredPlaying = false
                        publishLocked(PlaybackStatus.ERROR, source, currentPositionMs, currentDurationMs, "Fallback на ffplay не удался: ${detailMessage(t2)}${suffixDiag(lastErrorLine)}; причина: $reason")
                    }
                } else {
                    desiredPlaying = false
                    publishLocked(PlaybackStatus.ERROR, source, currentPositionMs, currentDurationMs, reason)
                }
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
            lastProgressAtMs.set(System.currentTimeMillis())
            stopPipelineLocked(killOnly = true)
            val seekSec = (currentPositionMs.coerceAtLeast(0L)).toDouble() / 1000.0
            publishLocked(PlaybackStatus.LOADING, src, currentPositionMs, currentDurationMs, "Запуск ${backendName}...")
            try {
                startPipelineLocked(src, seekSeconds = seekSec, commandId = cmdId)
            } catch (t: Throwable) {
                val reason = formatLaunchError(backendName, t, lastErrorLine)
                if (desiredPlaying && canFallbackToFfplay()) {
                    runCatching { stopPipelineLocked(killOnly = true) }
                    lastErrorLine = null
                    publishLocked(PlaybackStatus.LOADING, src, currentPositionMs, currentDurationMs, "Fallback на ffplay: $reason")
                    try {
                        startFfplayModeLocked(src, seekSeconds = seekSec, commandId = cmdId, ffplayOverride = ffplayExecutable)
                    } catch (t2: Throwable) {
                        desiredPlaying = false
                        publishLocked(PlaybackStatus.ERROR, src, currentPositionMs, currentDurationMs, "Fallback на ffplay не удался: ${detailMessage(t2)}${suffixDiag(lastErrorLine)}; причина: $reason")
                    }
                } else {
                    desiredPlaying = false
                    publishLocked(PlaybackStatus.ERROR, src, currentPositionMs, currentDurationMs, reason)
                }
            }
        }
    }

    override fun pause() {
        if (closed.get()) return
        synchronized(lock) {
            if (closed.get()) return
            desiredPlaying = false
            val src = currentSource ?: _state.value.source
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
            lastProgressAtMs.set(System.currentTimeMillis())
            stopPipelineLocked(killOnly = true)
            if (shouldPlay) {
                publishLocked(PlaybackStatus.LOADING, src, currentPositionMs, maxOf(currentDurationMs, dur), null)
                try {
                    startPipelineLocked(src, seekSeconds = currentPositionMs.toDouble() / 1000.0, commandId = cmdId)
                } catch (t: Throwable) {
                    val reason = formatLaunchError(backendName, t, lastErrorLine)
                    if (desiredPlaying && canFallbackToFfplay()) {
                        runCatching { stopPipelineLocked(killOnly = true) }
                        lastErrorLine = null
                        publishLocked(PlaybackStatus.LOADING, src, currentPositionMs, maxOf(currentDurationMs, dur), "Fallback на ffplay: $reason")
                        try {
                            startFfplayModeLocked(src, seekSeconds = currentPositionMs.toDouble() / 1000.0, commandId = cmdId, ffplayOverride = ffplayExecutable)
                        } catch (t2: Throwable) {
                            desiredPlaying = false
                            publishLocked(PlaybackStatus.ERROR, src, currentPositionMs, maxOf(currentDurationMs, dur), "Fallback на ffplay не удался: ${detailMessage(t2)}${suffixDiag(lastErrorLine)}; причина: $reason")
                        }
                    } else {
                        desiredPlaying = false
                        publishLocked(PlaybackStatus.ERROR, src, currentPositionMs, maxOf(currentDurationMs, dur), reason)
                    }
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

        val ffmpegCmd = buildFfmpegPipeCommand(ffmpeg, input, seekSeconds, source is AudioSource.RemoteUrl)
        val pwCatCmd = buildPwCatCommand(pwcat)

        val ff = try {
            ProcessBuilder(ffmpegCmd).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            throw IOException("Не удалось запустить ffmpeg (${detailMessage(t)})", t)
        }
        val pw = try {
            ProcessBuilder(pwCatCmd).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            runCatching { ff.destroyForcibly() }
            runCatching { ff.waitFor(500, TimeUnit.MILLISECONDS) }
            throw IOException("Не удалось запустить pw-cat (${detailMessage(t)})", t)
        }

        ffmpegProcess = ff
        sinkProcess = pw
        currentPositionMs = (seekSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
        lastProgressAtMs.set(System.currentTimeMillis())

        // Drain pw-cat stderr to avoid blocking (and capture errors).
        val pwErrThread = Thread({
            runCatching {
                pw.errorStream.bufferedReader(Charsets.UTF_8).use { br ->
                    while (!Thread.currentThread().isInterrupted && !closed.get()) {
                        val line = br.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) lastErrorLine = "pw-cat: ${trimmed.take(280)}"
                    }
                }
            }
        }, "pixel-ffmpeg-pwcat-stderr").apply { isDaemon = true; start() }
        pwCatStderrThread = pwErrThread

        // Capture ffmpeg stderr (duration / errors)
        val ffErrThread = Thread({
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
                        if (!trimmed.startsWith("frame=") && !trimmed.startsWith("size=")) {
                            lastErrorLine = "ffmpeg: ${trimmed.take(280)}"
                        }
                    }
                }
            }
        }, "pixel-ffmpeg-stderr").apply { isDaemon = true; start() }
        stderrThread = ffErrThread

        val baseSeekMs = currentPositionMs
        val firstByteSeen = AtomicBoolean(false)
        watchdogThread = Thread({
            try {
                while (!Thread.currentThread().isInterrupted && !closed.get()) {
                    if (commandSeq.get() != commandId) return@Thread
                    val now = System.currentTimeMillis()
                    val last = lastProgressAtMs.get()
                    val timeout = if (firstByteSeen.get()) stallTimeoutMs else startupTimeoutMs
                    if (timeout > 0 && now - last >= timeout) {
                        val msg = if (firstByteSeen.get()) {
                            "Таймаут чтения аудиопотока (${timeout}мс)${suffixDiag(lastErrorLine)}"
                        } else {
                            "Таймаут открытия аудиопотока (${timeout}мс)${suffixDiag(lastErrorLine)}"
                        }
                        lastErrorLine = msg
                        // Unblock pump: kill ffmpeg and pw-cat (and descendants) so read/write doesn't hang.
                        killProcessTree(ff)
                        killProcessTree(pw)
                        runCatching { ff.inputStream.close() }
                        runCatching { ff.errorStream.close() }
                        runCatching { pw.outputStream.close() }
                        runCatching { pw.inputStream.close() }
                        return@Thread
                    }
                    Thread.sleep(200)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }, "pixel-ffmpeg-watchdog").apply { isDaemon = true; start() }

        pumpThread = Thread({
            var bytesPumped = 0L
            val bytesPerSecond = PCM_SAMPLE_RATE.toLong() * PCM_CHANNELS.toLong() * PCM_BYTES_PER_SAMPLE.toLong()
            var ffExit: Int? = null
            var pwDiedEarly = false
            var pumpError: Throwable? = null
            try {
                BufferedInputStream(ff.inputStream).use { inputStream ->
                    BufferedOutputStream(pw.outputStream).use { out ->
                        val buf = ByteArray(DEFAULT_BUFFER_SIZE * 4)
                        while (!Thread.currentThread().isInterrupted && !closed.get()) {
                            if (commandSeq.get() != commandId) return@Thread
                            val n = try {
                                inputStream.read(buf)
                            } catch (t: Throwable) {
                                pumpError = t
                                break
                            }
                            if (n <= 0) break
                            if (!firstByteSeen.get()) firstByteSeen.set(true)
                            lastProgressAtMs.set(System.currentTimeMillis())
                            try {
                                out.write(buf, 0, n)
                                out.flush()
                            } catch (t: Throwable) {
                                pumpError = t
                                break
                            }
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
                ffExit = runCatching { ff.waitFor(2, TimeUnit.SECONDS).let { if (it) ff.exitValue() else null } }.getOrNull()
                if (ffExit == null) {
                    ffExit = runCatching { if (ff.waitFor(3, TimeUnit.SECONDS)) ff.exitValue() else null }.getOrNull()
                }
                if (!pwDiedEarly) {
                    runCatching { pw.waitFor(5, TimeUnit.SECONDS) }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                pumpError = t
            } finally {
                val pwExit = runCatching { if (pw.isAlive) null else pw.exitValue() }.getOrNull()
                cleanupProcess(ff)
                cleanupProcess(pw)
                runCatching { pwErrThread.join(250) }
                runCatching { ffErrThread.join(250) }
                runCatching { watchdogThread?.takeIf { it !== Thread.currentThread() }?.interrupt() }

                if (closed.get() || commandSeq.get() != commandId) return@Thread

                val finalPos = currentPositionMs
                val errLine = lastErrorLine
                val ffCode = ffExit ?: runCatching { ff.exitValue() }.getOrNull()
                val pwCode = pwExit ?: runCatching { pw.exitValue() }.getOrNull()

                val failureMessage = when {
                    errLine?.contains("Таймаут ") == true -> errLine
                    pwDiedEarly && pwCode != 0 -> "pw-cat завершился с ошибкой${pwCode?.let { " (код $it)" } ?: ""}${suffixDiag(errLine)}"
                    pumpError != null && desiredPlaying -> "Ошибка аудиопайпа ffmpeg->pw-cat: ${detailMessage(pumpError)}${suffixDiag(errLine)}"
                    ffCode != null && ffCode != 0 && desiredPlaying -> "ffmpeg завершился с ошибкой (код $ffCode)${suffixDiag(errLine)}"
                    else -> null
                }

                if (failureMessage != null) {
                    if (desiredPlaying && canFallbackToFfplay()) {
                        fallbackToFfplay(commandId, source, baseSeekMs, failureMessage)
                    } else {
                        publishAsyncError(commandId, source, failureMessage)
                    }
                    return@Thread
                }

                if (desiredPlaying && !pwDiedEarly) {
                    desiredPlaying = false
                    val dur = maxOf(currentDurationMs, finalPos)
                    publishAsyncState(commandId, PlaybackStatus.IDLE, source, if (dur > 0L) dur else finalPos, dur, null)
                }
            }
        }, "pixel-ffmpeg-pump").apply { isDaemon = true; start() }

        publishLocked(PlaybackStatus.PLAYING, source, currentPositionMs, currentDurationMs, null)
    }

    private fun canFallbackToFfplay(): Boolean {
        return mode == Mode.FFMPEG_PW_CAT && !ffplayExecutable.isNullOrBlank()
    }

    private fun fallbackToFfplay(commandId: Long, source: AudioSource, baseSeekMs: Long, reason: String) {
        synchronized(lock) {
            if (closed.get() || commandSeq.get() != commandId || !desiredPlaying) return
            val ffplayExe = ffplayExecutable?.takeIf { it.isNotBlank() } ?: run {
                publishLocked(PlaybackStatus.ERROR, source, currentPositionMs, currentDurationMs, reason)
                return
            }
            stopPipelineLocked(killOnly = true)
            lastErrorLine = null
            lastProgressAtMs.set(System.currentTimeMillis())
            publishLocked(
                PlaybackStatus.LOADING,
                source,
                baseSeekMs.coerceAtLeast(0L),
                currentDurationMs,
                "Fallback на ffplay: $reason",
            )
            try {
                startFfplayModeLocked(source, seekSeconds = baseSeekMs.coerceAtLeast(0L) / 1000.0, commandId = commandId, ffplayOverride = ffplayExe)
            } catch (t: Throwable) {
                desiredPlaying = false
                publishLocked(
                    PlaybackStatus.ERROR,
                    source,
                    currentPositionMs,
                    currentDurationMs,
                    "Fallback на ffplay не удался: ${detailMessage(t)}${suffixDiag(lastErrorLine)}; причина: $reason",
                )
            }
        }
    }

    private fun startFfplayModeLocked(source: AudioSource, seekSeconds: Double, commandId: Long, ffplayOverride: String? = null) {
        val ffplay = (ffplayOverride ?: ffplayExecutable) ?: throw IllegalStateException("ffplay не найден")
        val input = source.toFfmpegInput()
        val cmd = buildFfplayCommand(ffplay, input, seekSeconds)

        val proc = try {
            ProcessBuilder(cmd).redirectErrorStream(false).start()
        } catch (t: Throwable) {
            throw IOException("Не удалось запустить ffplay (${detailMessage(t)})", t)
        }
        sinkProcess = proc
        ffmpegProcess = null
        currentPositionMs = (seekSeconds * 1000.0).roundToLong().coerceAtLeast(0L)
        lastProgressAtMs.set(System.currentTimeMillis())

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
                            lastErrorLine = "ffplay: ${trimmed.take(280)}"
                        }
                        lastProgressAtMs.set(System.currentTimeMillis())
                    }
                }
            }
        }, "pixel-ffplay-stderr").apply { isDaemon = true; start() }

        val baseSeekMs = currentPositionMs
        val startedAt = System.currentTimeMillis()
        ffplayThread = Thread({
            try {
                while (!Thread.currentThread().isInterrupted && !closed.get()) {
                    if (commandSeq.get() != commandId) return@Thread
                    if (!proc.isAlive) break
                    val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                    val pos = baseSeekMs + elapsed
                    currentPositionMs = pos
                    lastProgressAtMs.set(System.currentTimeMillis())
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
                    return@Thread
                }
                if (closed.get() || commandSeq.get() != commandId) return@Thread
                val code = proc.exitValue()
                if (code == 0) {
                    desiredPlaying = false
                    val dur = maxOf(currentDurationMs, currentPositionMs)
                    publishAsyncState(commandId, PlaybackStatus.IDLE, source, if (dur > 0L) dur else currentPositionMs, dur, null)
                } else {
                    val err = "ffplay завершился с ошибкой (код $code)${suffixDiag(lastErrorLine)}"
                    publishAsyncError(commandId, source, err)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                if (!closed.get() && commandSeq.get() == commandId) {
                    publishAsyncError(commandId, source, "Ошибка ffplay: ${detailMessage(t)}${suffixDiag(lastErrorLine)}")
                }
            } finally {
                cleanupProcess(proc)
                runCatching { stderrThread?.join(250) }
            }
        }, "pixel-ffplay-watch").apply { isDaemon = true; start() }

        publishLocked(PlaybackStatus.PLAYING, source, currentPositionMs, currentDurationMs, null)
    }

    private fun stopPipelineLocked(killOnly: Boolean) {
        val ff = ffmpegProcess
        val sink = sinkProcess
        val pump = pumpThread
        val err = stderrThread
        val pwErr = pwCatStderrThread
        val ffplayWatch = ffplayThread
        val watchdog = watchdogThread

        ffmpegProcess = null
        sinkProcess = null
        pumpThread = null
        stderrThread = null
        pwCatStderrThread = null
        ffplayThread = null
        watchdogThread = null

        // Interrupt watchers first so they don't race with cleanup decisions.
        val current = Thread.currentThread()
        fun interruptIfOther(t: Thread?) {
            if (t != null && t !== current) runCatching { t.interrupt() }
        }
        interruptIfOther(watchdog)
        interruptIfOther(pump)
        interruptIfOther(ffplayWatch)
        interruptIfOther(err)
        interruptIfOther(pwErr)

        if (sink != null) {
            runCatching { sink.outputStream.close() }
            destroyProcess(sink)
        }
        if (ff != null) {
            runCatching { ff.outputStream.close() }
            runCatching { ff.inputStream.close() }
            destroyProcess(ff)
        }

        // Do NOT join pump/ffplay/watchdog here: callers may hold `lock`.
        // Threads are daemons and exit once processes/streams are closed.

        if (ff != null) cleanupProcess(ff)
        if (sink != null) cleanupProcess(sink)
    }

    private fun killProcessTree(proc: Process) {
        runCatching { proc.toHandle().descendants().forEach { c -> runCatching { c.destroy() } } }
        runCatching { proc.destroy() }
        val exited = runCatching { proc.waitFor(250, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!exited) {
            runCatching { proc.toHandle().descendants().forEach { c -> runCatching { c.destroyForcibly() } } }
            runCatching { proc.destroyForcibly() }
            runCatching { proc.waitFor(800, TimeUnit.MILLISECONDS) }
        }
        runCatching { proc.toHandle().descendants().forEach { c -> runCatching { c.destroyForcibly() } } }
    }

    private fun destroyProcess(proc: Process) {
        killProcessTree(proc)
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
        internal const val DEFAULT_STARTUP_TIMEOUT_MS: Long = 12_000L
        internal const val DEFAULT_STALL_TIMEOUT_MS: Long = 10_000L
        internal const val PCM_SAMPLE_RATE: Int = 44_100
        internal const val PCM_CHANNELS: Int = 2
        internal const val PCM_BYTES_PER_SAMPLE: Int = 2
        internal const val PCM_FORMAT: String = "s16"

        internal fun formatSeconds(seconds: Double): String {
            val s = if (seconds.isFinite() && seconds > 0) seconds else 0.0
            return String.format(Locale.US, "%.3f", s)
        }

        internal fun buildFfmpegPipeCommand(
            ffmpegExecutable: String,
            input: String,
            seekSeconds: Double,
            isRemote: Boolean,
        ): List<String> = buildList {
            add(ffmpegExecutable)
            add("-hide_banner")
            add("-loglevel"); add("error")
            add("-nostdin")
            if (seekSeconds > 0.01) {
                add("-ss"); add(formatSeconds(seekSeconds))
            }
            if (isRemote) {
                add("-reconnect"); add("1")
                add("-reconnect_streamed"); add("1")
                add("-reconnect_delay_max"); add("5")
            }
            add("-i"); add(input)
            add("-vn"); add("-sn"); add("-dn")
            add("-ac"); add(PCM_CHANNELS.toString())
            add("-ar"); add(PCM_SAMPLE_RATE.toString())
            add("-f"); add("${PCM_FORMAT}le")
            add("pipe:1")
        }

        internal fun buildPwCatCommand(pwCatExecutable: String): List<String> = listOf(
            pwCatExecutable,
            "--playback",
            "--raw",
            "--rate", PCM_SAMPLE_RATE.toString(),
            "--channels", PCM_CHANNELS.toString(),
            "--format", PCM_FORMAT,
            "--media-name", "PixelPlayer",
            "-",
        )

        internal fun buildFfplayCommand(ffplayExecutable: String, input: String, seekSeconds: Double): List<String> = buildList {
            add(ffplayExecutable)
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

        internal fun parseDurationLine(line: String): Long? {
            val idx = line.indexOf("Duration:")
            if (idx < 0) return null
            val tail = line.substring(idx + "Duration:".length).trim()
            val timeToken = tail.substringBefore(',').trim()
            if (timeToken.isBlank() || timeToken == "N/A") return null
            return parseHmsToMs(timeToken)
        }

        internal fun parseHmsToMs(token: String): Long? {
            val parts = token.split(":")
            if (parts.size != 3) return null
            val h = parts[0].toLongOrNull() ?: return null
            val m = parts[1].toLongOrNull() ?: return null
            val sec = parts[2].toDoubleOrNull() ?: return null
            if (h < 0 || m < 0 || sec < 0) return null
            return ((h * 3600_000.0) + (m * 60_000.0) + (sec * 1000.0)).roundToLong()
        }

        internal fun isProcessAlive(proc: Process?): Boolean = proc?.isAlive == true

        internal fun detailMessage(t: Throwable): String {
            val msg = (t.message ?: t::class.java.simpleName).trim()
            return when {
                msg.equals("stream closed", ignoreCase = true) -> "поток закрыт (stream closed)"
                msg.isBlank() -> t::class.java.simpleName
                else -> msg
            }
        }

        internal fun suffixDiag(stderrLine: String?): String {
            val s = stderrLine?.trim().orEmpty()
            if (s.isBlank()) return ""
            return " | stderr: ${s.take(300)}"
        }
    }

    private fun formatLaunchError(backendName: String, t: Throwable, stderrLine: String?): String {
        return "Ошибка запуска $backendName: ${detailMessage(t)}${suffixDiag(stderrLine)}"
    }

    private fun detailMessage(t: Throwable): String = Companion.detailMessage(t)

    private fun suffixDiag(stderrLine: String?): String = Companion.suffixDiag(stderrLine)
}

private fun AudioSource.toFfmpegInput(): String = when (this) {
    is AudioSource.LocalFile -> {
        val f = File(path)
        if (!f.exists() || !f.isFile) throw IOException("Файл не найден: ${f.path}")
        f.absolutePath
    }
    is AudioSource.RemoteUrl -> url
}
