package com.pixelplayer.app.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToLong

/**
 * Desktop audio backend powered by an external `mpv` process with JSON IPC.
 *
 * Supports local files and remote URLs supported by mpv (including MP3/OGG/AAC/HLS/etc).
 * Errors are reported through [state]; control methods do not throw.
 */
class MpvAudioPlayer(
    private val mpvExecutable: String = "mpv",
) : AudioPlayer {
    override val backendName: String = "mpv"

    private val closed = AtomicBoolean(false)
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val lock = Any()
    private val commandSeq = AtomicLong(0)
    private val pendingCommandId = AtomicReference<Long?>(null)

    @Volatile private var process: Process? = null
    @Volatile private var ipcSocketPath: Path? = null
    @Volatile private var ipcChannel: SocketChannel? = null
    @Volatile private var ipcWriter: BufferedWriter? = null
    @Volatile private var eventThread: Thread? = null
    @Volatile private var stderrThread: Thread? = null
    @Volatile private var currentSource: AudioSource? = null
    @Volatile private var desiredPlaying: Boolean = false
    @Volatile private var lastDurationMs: Long = 0L
    @Volatile private var lastPositionMs: Long = 0L
    @Volatile private var lastStderrLine: String? = null

    override fun loadAndPlay(source: AudioSource) {
        if (closed.get()) return
        val cmdId = commandSeq.incrementAndGet()
        pendingCommandId.set(cmdId)
        desiredPlaying = true
        currentSource = source
        lastPositionMs = 0L
        lastDurationMs = 0L
        publish(status = PlaybackStatus.LOADING, source = source, positionMs = 0L, durationMs = 0L, message = "Запуск mpv...")
        runAsync("mpv-load") {
            try {
                ensureProcessReady()
                if (!isCurrentCommand(cmdId)) return@runAsync
                sendCommand(listOf("set_property", "pause", false))
                sendCommand(listOf("loadfile", source.toMpvTarget(), "replace"))
                // Position/duration will be updated by observed properties/events.
            } catch (t: Throwable) {
                reportError(source, t)
            }
        }
    }

    override fun play() {
        if (closed.get()) return
        val source = currentSource ?: _state.value.source ?: return
        val st = _state.value
        if (st.status == PlaybackStatus.PLAYING || st.status == PlaybackStatus.LOADING) return
        desiredPlaying = true
        val target = source
        runAsync("mpv-play") {
            try {
                ensureProcessReady()
                // If mpv is idle with no loaded file, reload current source.
                if (_state.value.status == PlaybackStatus.ERROR || _state.value.status == PlaybackStatus.IDLE) {
                    sendCommand(listOf("loadfile", target.toMpvTarget(), "replace"))
                }
                sendCommand(listOf("set_property", "pause", false))
            } catch (t: Throwable) {
                reportError(target, t)
            }
        }
    }

    override fun pause() {
        if (closed.get()) return
        desiredPlaying = false
        val source = currentSource ?: _state.value.source
        runAsync("mpv-pause") {
            try {
                if (process == null) {
                    publish(
                        status = if (source == null) PlaybackStatus.IDLE else PlaybackStatus.PAUSED,
                        source = source,
                        positionMs = lastPositionMs,
                        durationMs = lastDurationMs,
                        message = null,
                    )
                    return@runAsync
                }
                sendCommand(listOf("set_property", "pause", true))
                // State will also be updated by pause property event; set eagerly for responsiveness.
                publish(
                    status = if (source == null) PlaybackStatus.IDLE else PlaybackStatus.PAUSED,
                    source = source,
                    positionMs = lastPositionMs,
                    durationMs = lastDurationMs,
                    message = null,
                )
            } catch (t: Throwable) {
                reportError(source, t)
            }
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
        val source = currentSource ?: _state.value.source ?: return
        val f = fraction.coerceIn(0f, 1f)
        val durMs = lastDurationMs.takeIf { it > 0L } ?: _state.value.durationMs
        val targetSec = if (durMs > 0L) (durMs.toDouble() * f.toDouble()) / 1000.0 else 0.0
        val targetMs = (targetSec * 1000.0).roundToLong().coerceAtLeast(0L)
        lastPositionMs = targetMs
        val shouldPlay = desiredPlaying || _state.value.status == PlaybackStatus.PLAYING || _state.value.status == PlaybackStatus.LOADING || _state.value.status == PlaybackStatus.BUFFERING
        publish(
            status = if (shouldPlay) PlaybackStatus.LOADING else PlaybackStatus.PAUSED,
            source = source,
            positionMs = targetMs,
            durationMs = maxOf(durMs, _state.value.durationMs),
            message = null,
        )
        runAsync("mpv-seek") {
            try {
                ensureProcessReady()
                // If no file is loaded yet, load and then seek.
                val hasSourceLoaded = _state.value.status != PlaybackStatus.IDLE || process != null
                if (hasSourceLoaded) {
                    // absolute seek in seconds
                    sendCommand(listOf("seek", formatSeconds(targetSec), "absolute"))
                    sendCommand(listOf("set_property", "pause", !shouldPlay))
                } else {
                    sendCommand(listOf("loadfile", source.toMpvTarget(), "replace"))
                    sendCommand(listOf("seek", formatSeconds(targetSec), "absolute"))
                    sendCommand(listOf("set_property", "pause", !shouldPlay))
                }
            } catch (t: Throwable) {
                reportError(source, t)
            }
        }
    }

    override fun stop() {
        if (closed.get()) return
        desiredPlaying = false
        pendingCommandId.set(null)
        val source = currentSource ?: _state.value.source
        lastPositionMs = 0L
        runAsync("mpv-stop") {
            runCatching {
                if (process != null) {
                    sendCommand(listOf("stop"))
                }
            }
            publish(
                status = PlaybackStatus.IDLE,
                source = source,
                positionMs = 0L,
                durationMs = lastDurationMs,
                message = null,
            )
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        desiredPlaying = false
        pendingCommandId.set(null)
        val proc: Process?
        val sock: Path?
        val ch: SocketChannel?
        synchronized(lock) {
            proc = process
            sock = ipcSocketPath
            ch = ipcChannel
            // Try graceful quit while IPC is still connected.
            runCatching { sendCommandLocked(listOf("quit")) }
            process = null
            ipcSocketPath = null
            ipcChannel = null
            ipcWriter = null
        }

        runCatching { ch?.close() }
        runCatching {
            if (proc != null && proc.isAlive) {
                if (!proc.waitFor(800, TimeUnit.MILLISECONDS)) {
                    proc.destroy()
                    if (!proc.waitFor(800, TimeUnit.MILLISECONDS)) {
                        proc.destroyForcibly()
                        proc.waitFor(2, TimeUnit.SECONDS)
                    }
                }
            } else {
                proc?.waitFor(200, TimeUnit.MILLISECONDS)
            }
        }
        runCatching { proc?.inputStream?.close() }
        runCatching { proc?.errorStream?.close() }
        runCatching { proc?.outputStream?.close() }
        runCatching { eventThread?.interrupt() }
        runCatching { stderrThread?.interrupt() }
        runCatching { sock?.let { Files.deleteIfExists(it) } }
        publish(status = PlaybackStatus.IDLE, source = currentSource, positionMs = 0L, durationMs = 0L, message = null)
    }

    private fun ensureProcessReady() {
        if (closed.get()) error("Audio player is closed")
        synchronized(lock) {
            val p = process
            if (p != null && p.isAlive && ipcWriter != null) return

            cleanupProcessLocked()

            val socketPath = Files.createTempFile("pixel-mpv-", ".sock")
            // mpv expects the socket path to not exist as a bound socket file in some environments.
            runCatching { Files.deleteIfExists(socketPath) }
            ipcSocketPath = socketPath

            val cmd = listOf(
                mpvExecutable,
                "--no-video",
                "--idle=yes",
                "--force-window=no",
                "--keep-open=no",
                "--terminal=no",
                "--no-config",
                "--audio-display=no",
                "--gapless-audio=yes",
                "--input-ipc-server=${socketPath}",
            )
            val pb = ProcessBuilder(cmd)
            pb.redirectErrorStream(false)
            val started = try {
                pb.start()
            } catch (t: Throwable) {
                runCatching { Files.deleteIfExists(socketPath) }
                ipcSocketPath = null
                throw t
            }
            process = started
            lastStderrLine = null

            stderrThread = Thread({
                runCatching {
                    started.errorStream.bufferedReader(StandardCharsets.UTF_8).use { br ->
                        while (!Thread.currentThread().isInterrupted && !closed.get()) {
                            val line = br.readLine() ?: break
                            if (line.isNotBlank()) lastStderrLine = line.trim().take(300)
                        }
                    }
                }
            }, "pixel-mpv-stderr").apply { isDaemon = true; start() }

            try {
                waitForSocket(socketPath, started)
                connectIpc(socketPath)
                startEventLoop()
                observeProperties()
            } catch (t: Throwable) {
                cleanupProcessLocked()
                throw t
            }
        }
    }

    private fun waitForSocket(socketPath: Path, proc: Process) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (closed.get()) error("Audio player is closed")
            if (!proc.isAlive) {
                val exit = runCatching { proc.exitValue() }.getOrNull()
                val err = lastStderrLine?.let { ": $it" } ?: ""
                error("mpv завершился сразу (код=${exit ?: "?"})$err")
            }
            if (Files.exists(socketPath)) {
                // Try connect; mpv may create file slightly before listen in rare cases.
                try {
                    SocketChannel.open(UnixDomainSocketAddress.of(socketPath)).use { return }
                } catch (_: Throwable) {
                    // retry
                }
            }
            Thread.sleep(30)
        }
        error("Не удалось дождаться IPC-сокета mpv")
    }

    private fun connectIpc(socketPath: Path) {
        val channel = SocketChannel.open(UnixDomainSocketAddress.of(socketPath))
        ipcChannel = channel
        ipcWriter = BufferedWriter(Channels.newWriter(channel, StandardCharsets.UTF_8))
    }

    private fun startEventLoop() {
        val channel = ipcChannel ?: return
        val reader = BufferedReader(Channels.newReader(channel, StandardCharsets.UTF_8))
        val t = Thread({
            try {
                while (!Thread.currentThread().isInterrupted && !closed.get()) {
                    val line = reader.readLine() ?: break
                    handleIpcLine(line)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Throwable) {
                // If mpv exits or socket closes, report only when we still expect playback.
                if (!closed.get() && desiredPlaying && process?.isAlive == false) {
                    reportError(currentSource, IllegalStateException(lastStderrLine ?: "mpv IPC connection closed"))
                }
            } finally {
                runCatching { reader.close() }
            }
        }, "pixel-mpv-ipc").apply { isDaemon = true; start() }
        eventThread = t
    }

    private fun observeProperties() {
        // Observe key properties for real position/duration and end-of-playback detection.
        sendCommand(listOf("observe_property", 1, "time-pos"))
        sendCommand(listOf("observe_property", 2, "duration"))
        sendCommand(listOf("observe_property", 3, "pause"))
        sendCommand(listOf("observe_property", 4, "eof-reached"))
        sendCommand(listOf("observe_property", 5, "idle-active"))
        sendCommand(listOf("observe_property", 6, "path"))
    }

    private fun sendCommand(args: List<Any?>) {
        if (closed.get()) return
        synchronized(lock) {
            sendCommandLocked(args)
        }
    }

    private fun sendCommandLocked(args: List<Any?>) {
        val writer = ipcWriter ?: error("mpv IPC не подключён")
        val json = buildString {
            append("{\"command\":[")
            args.forEachIndexed { i, arg ->
                if (i > 0) append(',')
                append(jsonValue(arg))
            }
            append("]}")
        }
        writer.write(json)
        writer.write("\n")
        writer.flush()
    }

    private fun handleIpcLine(line: String) {
        if (line.isBlank() || closed.get()) return
        // Minimal JSON parsing for known mpv event shapes (no external dependency).
        val event = extractString(line, "event")
        if (event == "property-change") {
            val name = extractString(line, "name") ?: return
            when (name) {
                "time-pos" -> {
                    val sec = extractNumber(line, "data")
                    if (sec != null) {
                        lastPositionMs = (sec * 1000.0).roundToLong().coerceAtLeast(0L)
                        maybePublishProgress()
                    }
                }
                "duration" -> {
                    val sec = extractNumber(line, "data")
                    if (sec != null && sec.isFinite() && sec >= 0.0) {
                        lastDurationMs = (sec * 1000.0).roundToLong().coerceAtLeast(0L)
                        maybePublishProgress()
                    }
                }
                "pause" -> {
                    val paused = extractBoolean(line, "data")
                    if (paused != null) {
                        val src = currentSource ?: _state.value.source
                        if (paused) {
                            if (_state.value.status != PlaybackStatus.IDLE) {
                                publish(PlaybackStatus.PAUSED, src, lastPositionMs, lastDurationMs, null)
                            }
                        } else {
                            publish(PlaybackStatus.PLAYING, src, lastPositionMs, lastDurationMs, null)
                        }
                    }
                }
                "eof-reached" -> {
                    val eof = extractBoolean(line, "data") == true
                    if (eof) {
                        val src = currentSource ?: _state.value.source
                        desiredPlaying = false
                        val finalPos = if (lastDurationMs > 0) lastDurationMs else lastPositionMs
                        publish(PlaybackStatus.IDLE, src, finalPos, maxOf(lastDurationMs, finalPos), null)
                    }
                }
                "idle-active" -> {
                    val idle = extractBoolean(line, "data") == true
                    if (idle && !desiredPlaying) {
                        val src = currentSource ?: _state.value.source
                        publish(PlaybackStatus.IDLE, src, lastPositionMs, lastDurationMs, null)
                    }
                }
            }
            return
        }

        if (event == "end-file") {
            val reason = extractString(line, "reason")
            val src = currentSource ?: _state.value.source
            when (reason) {
                "error" -> {
                    val err = lastStderrLine ?: "mpv не смог воспроизвести источник"
                    reportError(src, RuntimeException(err))
                }
                "eof" -> {
                    desiredPlaying = false
                    val finalPos = if (lastDurationMs > 0) lastDurationMs else lastPositionMs
                    publish(PlaybackStatus.IDLE, src, finalPos, maxOf(lastDurationMs, finalPos), null)
                }
                "stop", "quit", "redirect" -> {
                    if (!desiredPlaying) {
                        publish(PlaybackStatus.IDLE, src, lastPositionMs, lastDurationMs, null)
                    }
                }
                else -> {
                    // unknown/end: keep state as-is unless clearly idle.
                }
            }
        }
    }

    private fun maybePublishProgress() {
        if (closed.get()) return
        val src = currentSource ?: _state.value.source ?: return
        val status = when {
            desiredPlaying -> PlaybackStatus.PLAYING
            _state.value.status == PlaybackStatus.PAUSED -> PlaybackStatus.PAUSED
            _state.value.status == PlaybackStatus.IDLE -> PlaybackStatus.IDLE
            else -> _state.value.status
        }
        // Do not downgrade explicit loading/error states before mpv starts playing.
        if (status == PlaybackStatus.PLAYING || status == PlaybackStatus.PAUSED) {
            publish(status, src, lastPositionMs, lastDurationMs, null)
        } else if (_state.value.status == PlaybackStatus.LOADING && desiredPlaying && lastPositionMs > 0L) {
            publish(PlaybackStatus.PLAYING, src, lastPositionMs, lastDurationMs, null)
        }
    }

    private fun reportError(source: AudioSource?, t: Throwable) {
        if (closed.get()) return
        val msg = friendlyError(t)
        desiredPlaying = false
        publish(PlaybackStatus.ERROR, source ?: _state.value.source, lastPositionMs, lastDurationMs, msg)
    }

    private fun friendlyError(t: Throwable): String {
        val raw = (t.message ?: t::class.java.simpleName).trim()
        val lower = raw.lowercase()
        return when {
            lower.contains("no such file") || lower.contains("not found") && lower.contains("mpv") ->
                "mpv не найден в PATH"
            lower.contains("failed to open") || lower.contains("unsupported") ->
                "mpv не смог открыть источник: $raw"
            lower.contains("network") || lower.contains("connection") || lower.contains("timed out") ->
                "Ошибка сети при воспроизведении: $raw"
            raw.isBlank() -> "Ошибка воспроизведения (mpv)"
            else -> "Ошибка воспроизведения: $raw"
        }
    }

    private fun cleanupProcessLocked() {
        val oldProc = process
        val oldCh = ipcChannel
        val oldSocket = ipcSocketPath
        process = null
        ipcChannel = null
        ipcWriter = null
        ipcSocketPath = null
        runCatching { oldCh?.close() }
        if (oldProc != null) {
            runCatching { oldProc.destroy() }
            if (!runCatching { oldProc.waitFor(500, TimeUnit.MILLISECONDS) }.getOrDefault(true)) {
                runCatching { oldProc.destroyForcibly() }
                runCatching { oldProc.waitFor(1, TimeUnit.SECONDS) }
            }
        }
        runCatching { oldSocket?.let { Files.deleteIfExists(it) } }
    }

    private fun publish(
        status: PlaybackStatus,
        source: AudioSource?,
        positionMs: Long,
        durationMs: Long,
        message: String?,
    ) {
        if (closed.get()) return
        val pos = positionMs.coerceAtLeast(0L)
        val dur = durationMs.coerceAtLeast(0L)
        _state.value = PlaybackState(
            status = status,
            source = source,
            positionMs = pos,
            durationMs = if (dur > 0) dur else _state.value.durationMs,
            message = message,
        )
    }

    private fun isCurrentCommand(id: Long): Boolean = pendingCommandId.get() == id && !closed.get()

    private fun runAsync(name: String, block: () -> Unit) {
        Thread({
            try {
                block()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                reportError(currentSource, t)
            }
        }, name).apply { isDaemon = true; start() }
    }

    private companion object {
        fun formatSeconds(seconds: Double): String = String.format(java.util.Locale.US, "%.3f", seconds.coerceAtLeast(0.0))

        fun AudioSource.toMpvTarget(): String = when (this) {
            is AudioSource.LocalFile -> path
            is AudioSource.RemoteUrl -> url
        }

        fun jsonValue(value: Any?): String = when (value) {
            null -> "null"
            is Number, is Boolean -> value.toString()
            else -> '"' + value.toString()
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t") + '"'
        }

        fun extractString(json: String, key: String): String? {
            val marker = "\"$key\":\""
            val start = json.indexOf(marker)
            if (start < 0) return null
            val sb = StringBuilder()
            var i = start + marker.length
            var escaped = false
            while (i < json.length) {
                val c = json[i++]
                if (escaped) {
                    sb.append(
                        when (c) {
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            '\\' -> '\\'
                            '"' -> '"'
                            else -> c
                        }
                    )
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    return sb.toString()
                } else {
                    sb.append(c)
                }
            }
            return null
        }

        fun extractNumber(json: String, key: String): Double? {
            val marker = "\"$key\":"
            val start = json.indexOf(marker)
            if (start < 0) return null
            var i = start + marker.length
            while (i < json.length && json[i].isWhitespace()) i++
            if (i >= json.length) return null
            if (json.startsWith("null", i)) return null
            val end = i
            var j = i
            if (j < json.length && (json[j] == '-' || json[j] == '+')) j++
            while (j < json.length && (json[j].isDigit() || json[j] == '.' || json[j] == 'e' || json[j] == 'E' || json[j] == '-' || json[j] == '+')) {
                // this allows some malformed cases but is fine for mpv's controlled output
                j++
            }
            val token = json.substring(end, j).trim()
            return token.toDoubleOrNull()
        }

        fun extractBoolean(json: String, key: String): Boolean? {
            val marker = "\"$key\":"
            val start = json.indexOf(marker)
            if (start < 0) return null
            var i = start + marker.length
            while (i < json.length && json[i].isWhitespace()) i++
            return when {
                json.startsWith("true", i) -> true
                json.startsWith("false", i) -> false
                else -> null
            }
        }
    }
}
