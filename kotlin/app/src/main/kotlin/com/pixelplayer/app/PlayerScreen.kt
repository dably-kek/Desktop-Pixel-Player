package com.pixelplayer.app

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

private val NOOP_SELECT: (Int) -> Unit = {}

private fun formatTime(totalSeconds: Int): String {
    val s = totalSeconds.coerceAtLeast(0)
    val m = s / 60
    val sec = s % 60
    return "%d:%02d".format(m, sec)
}

private fun playbackStatusLabel(uiState: PlayerUiState): String {
    return when (uiState.playbackStatus) {
        PlaybackUiStatus.PLAYING -> "Играет"
        PlaybackUiStatus.PAUSED -> "Пауза"
        PlaybackUiStatus.LOADING -> "Загрузка аудио"
        PlaybackUiStatus.BUFFERING -> "Буферизация"
        PlaybackUiStatus.ERROR -> "Ошибка аудио"
        PlaybackUiStatus.IDLE -> if (uiState.selectedTrack?.source == TrackSource.REMOTE) "Готово к воспроизведению" else "Demo preview"
    }
}

@Composable
fun PlayerScreen(
    assets: PixelAssets,
    modifier: Modifier = Modifier,
    uiState: PlayerUiState = PlayerUiState(),
    onQueryChange: (String) -> Unit = {},
    onSearch: () -> Unit = {},
    onSelectTrack: (Int) -> Unit = NOOP_SELECT,
    onResolveSelected: () -> Unit = {},
    onPlayPause: () -> Unit = {},
    onNext: () -> Unit = {},
    onPrevious: () -> Unit = {},
    onSeekScrub: (Float) -> Unit = {},
    onSeekCommit: (Float) -> Unit = {},
    onSeekStart: () -> Unit = {},
) {
    var isPlaying by remember { mutableStateOf(true) }
    var localIndex by remember { mutableIntStateOf(0) }
    var progress by remember { mutableStateOf(0.37f) }
    val colors = MaterialTheme.colorScheme

    val controlled = onSelectTrack !== NOOP_SELECT
    val tracks = uiState.tracks.ifEmpty { PlayerUiState.demoTracks() }
    val selectedTrack = if (controlled) {
        uiState.selectedIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
    } else {
        localIndex.coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
    }
    val track = tracks[selectedTrack]

    // Demo-only local motion fallback when no external playback callbacks are wired.
    val playbackWired = onPlayPause !== {} || onNext !== {} || onPrevious !== {} || onSeekCommit !== {}
    LaunchedEffect(track.id, playbackWired) {
        if (!playbackWired) progress = 0f
    }
    LaunchedEffect(isPlaying, track.id, playbackWired) {
        if (playbackWired) return@LaunchedEffect
        while (isPlaying) {
            kotlinx.coroutines.delay(80)
            progress += 0.0025f
            if (progress >= 1f) progress = 0f
        }
    }

    fun selectTrack(index: Int) {
        if (controlled) onSelectTrack(index) else localIndex = index
    }

    val displayProgress = if (playbackWired) uiState.progressFraction else progress
    val displayIsPlaying = if (playbackWired) uiState.isPlaying else isPlaying
    val elapsedLabel = if (playbackWired) {
        formatTime((uiState.displayPositionMs / 1000L).toInt())
    } else {
        val totalSeconds = (track.durationMs / 1000L).toInt().coerceAtLeast(0)
        formatTime((progress * totalSeconds).toInt())
    }

    Row(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surfaceContainerLowest)
            .padding(24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Main player pane
        Surface(
            modifier = Modifier.weight(1.15f).fillMaxHeight(),
            color = colors.surfaceContainerLow,
            shape = RoundedCornerShape(32.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Now playing",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AudioBackendPill(name = uiState.audioBackendName)
                        BackendStatusPill(
                            mode = uiState.backendMode,
                            message = uiState.backendReason,
                        )
                    }
                }

                CoverPlaceholder(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    iconFont = assets.iconFont,
                    iconFilledFont = assets.iconFilledFont,
                )

                TrackHeader(
                    title = track.title,
                    artist = track.artist,
                )

                TrackStateRow(
                    track = track,
                    resolve = uiState.resolve,
                    onResolve = onResolveSelected,
                )

                WavyProgress(
                    isPlaying = displayIsPlaying,
                    progress = displayProgress,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    onSeekStart = if (playbackWired) onSeekStart else null,
                    onSeekScrub = if (playbackWired) onSeekScrub else null,
                    onSeekCommit = if (playbackWired) onSeekCommit else null,
                    activeColor = colors.primary,
                    trackColor = colors.surfaceContainerHighest,
                    thumbColor = colors.primary,
                    stopColor = colors.onSurfaceVariant.copy(alpha = 0.45f),
                )

                BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                ) {
                    val showMetaPill = maxWidth > 720.dp
                    val rightLabel = if (playbackWired) formatTime((uiState.effectiveDurationMs / 1000L).toInt()) else track.durationLabel
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = elapsedLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        if (showMetaPill) {
                            Surface(
                                color = colors.surfaceContainerHigh,
                                shape = CircleShape,
                            ) {
                                Text(
                                    text = if (playbackWired) playbackStatusLabel(uiState) else "MP3 · 128 kbps · 44.1 kHz",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        Text(
                            text = rightLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (playbackWired && !uiState.playbackMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.playbackMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (uiState.playbackStatus == PlaybackUiStatus.ERROR) colors.error else colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                TransportControls(
                    isPlaying = displayIsPlaying,
                    onPlayPause = {
                        if (playbackWired) onPlayPause() else isPlaying = !isPlaying
                    },
                    onPrev = {
                        if (playbackWired) {
                            onPrevious()
                        } else {
                            val next = (selectedTrack - 1 + tracks.size) % tracks.size
                            selectTrack(next)
                            progress = 0f
                        }
                    },
                    onNext = {
                        if (playbackWired) {
                            onNext()
                        } else {
                            val next = (selectedTrack + 1) % tracks.size
                            selectTrack(next)
                            progress = 0f
                        }
                    },
                    iconFont = assets.iconFont,
                    iconFilledFont = assets.iconFilledFont,
                )
            }
        }

        // Track list pane
        Surface(
            modifier = Modifier.weight(0.85f).fillMaxHeight(),
            color = colors.surfaceContainerLow,
            shape = RoundedCornerShape(32.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Library",
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when (uiState.searchStatus) {
                        SearchStatus.SUCCESS -> "Результаты поиска · ${tracks.size} треков"
                        SearchStatus.LOADING -> "Поиск..."
                        SearchStatus.ERROR -> "Ошибка поиска · показаны доступные треки"
                        SearchStatus.IDLE -> "Local preview · ${tracks.size} tracks"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                SearchRow(
                    query = uiState.query,
                    onQueryChange = onQueryChange,
                    onSearch = onSearch,
                    enabled = uiState.searchStatus != SearchStatus.LOADING,
                )

                if (!uiState.searchMessage.isNullOrBlank()) {
                    Text(
                        text = uiState.searchMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (uiState.searchStatus == SearchStatus.ERROR) colors.error else colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(tracks, key = { _, item -> "${item.source}:${item.id}" }) { index, item ->
                        TrackRow(
                            track = item,
                            selected = index == selectedTrack,
                            iconFont = assets.iconFont,
                            iconFilledFont = assets.iconFilledFont,
                            onClick = {
                                selectTrack(index)
                                progress = 0f
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverPlaceholder(
    modifier: Modifier = Modifier,
    iconFont: FontFamily?,
    iconFilledFont: FontFamily?,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(1f),
            color = colors.primaryContainer,
            shape = RoundedCornerShape(32.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                // Tonal decorative circles (no borders/shadows) for depth.
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = colors.onPrimaryContainer.copy(alpha = 0.08f),
                        radius = size.minDimension * 0.44f,
                        center = Offset(size.width * 0.78f, size.height * 0.26f),
                    )
                    drawCircle(
                        color = colors.primary.copy(alpha = 0.14f),
                        radius = size.minDimension * 0.30f,
                        center = Offset(size.width * 0.22f, size.height * 0.76f),
                    )
                    drawCircle(
                        color = colors.onPrimaryContainer.copy(alpha = 0.05f),
                        radius = size.minDimension * 0.16f,
                        center = Offset(size.width * 0.24f, size.height * 0.24f),
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconGlyph(
                        name = "music_note",
                        iconFont = iconFont,
                        iconFilledFont = iconFilledFont,
                        fallback = "♪",
                        size = 84.dp,
                        color = colors.onPrimaryContainer,
                        filled = true,
                    )
                    Text(
                        text = "Pixel Player",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onPrimaryContainer.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackHeader(title: String, artist: String) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = artist,
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun WavyProgress(
    isPlaying: Boolean,
    progress: Float,
    modifier: Modifier = Modifier,
    onSeekStart: (() -> Unit)? = null,
    onSeekScrub: ((Float) -> Unit)? = null,
    onSeekCommit: ((Float) -> Unit)? = null,
    activeColor: Color,
    trackColor: Color,
    thumbColor: Color,
    stopColor: Color,
) {
    val amplitude by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessLow,
        ),
        label = "waveAmplitude",
    )
    val transition = rememberInfiniteTransition(label = "wavePhase")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    val seekEnabled = onSeekScrub != null || onSeekCommit != null
    val seekModifier = if (!seekEnabled) {
        modifier
    } else {
        modifier.pointerInput(onSeekStart, onSeekScrub, onSeekCommit) {
            fun fractionForX(x: Float): Float {
                val leftPad = 24.dp.toPx()
                val rightPad = 24.dp.toPx()
                val usableEnd = (size.width - rightPad).coerceAtLeast(leftPad)
                val usableWidth = (usableEnd - leftPad).coerceAtLeast(1f)
                return ((x - leftPad) / usableWidth).coerceIn(0f, 1f)
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                onSeekStart?.invoke()
                var last = fractionForX(down.position.x)
                onSeekScrub?.invoke(last)
                down.consume()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull() ?: break
                    if (!change.pressed) {
                        last = fractionForX(change.position.x)
                        change.consume()
                        break
                    }
                    last = fractionForX(change.position.x)
                    onSeekScrub?.invoke(last)
                    change.consume()
                }
                onSeekCommit?.invoke(last)
            }
        }
    }

    Canvas(modifier = seekModifier) {
        val midY = size.height / 2f
        val trackStroke = 6.dp.toPx()
        val activeStroke = 7.dp.toPx()
        val wavelength = (size.width / 9f).coerceAtLeast(48.dp.toPx())
        val maxAmp = 7.dp.toPx() * amplitude
        val leftPad = 24.dp.toPx()
        val rightPad = 24.dp.toPx()
        val usableEnd = (size.width - rightPad).coerceAtLeast(leftPad)
        val progressX = (leftPad + (usableEnd - leftPad) * progress.coerceIn(0f, 1f))
            .coerceIn(leftPad, usableEnd)

        // Inactive track (straight).
        val inactiveStart = (progressX + 16.dp.toPx()).coerceAtMost(usableEnd)
        if (inactiveStart < usableEnd) {
            drawLine(
                color = trackColor,
                start = Offset(inactiveStart, midY),
                end = Offset(usableEnd, midY),
                strokeWidth = trackStroke,
                cap = StrokeCap.Round,
            )
        }

        // Small stop indicator at track end (M3 progress affordance).
        drawCircle(
            color = stopColor,
            radius = 4.dp.toPx(),
            center = Offset(usableEnd, midY),
        )

        // Active track (wavy when playing, springs to straight when paused).
        if (progressX > leftPad) {
            val path = Path()
            var x = leftPad
            val step = 2.dp.toPx().coerceAtLeast(2f)
            fun yAt(px: Float): Float {
                val wave = sin(((px - leftPad) / wavelength) * 2f * PI.toFloat() + phase)
                return midY + wave * maxAmp
            }
            path.moveTo(leftPad, yAt(leftPad))
            while (x < progressX) {
                x = (x + step).coerceAtMost(progressX)
                path.lineTo(x, yAt(x))
            }
            drawPath(
                path = path,
                color = activeColor,
                style = Stroke(width = activeStroke, cap = StrokeCap.Round),
            )
        }

        // Thumb / position indicator.
        drawCircle(
            color = thumbColor,
            radius = 12.dp.toPx(),
            center = Offset(progressX, midY),
        )
    }
}

@Composable
private fun TransportControls(
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    iconFont: FontFamily?,
    iconFilledFont: FontFamily?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 40.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SecondaryTransportButton(
            glyph = "skip_previous",
            fallback = "⏮",
            iconFont = iconFont,
            iconFilledFont = iconFilledFont,
            onClick = onPrev,
        )

        PlayPauseButton(
            isPlaying = isPlaying,
            onClick = onPlayPause,
            iconFont = iconFont,
            iconFilledFont = iconFilledFont,
        )

        SecondaryTransportButton(
            glyph = "skip_next",
            fallback = "⏭",
            iconFont = iconFont,
            iconFilledFont = iconFilledFont,
            onClick = onNext,
        )
    }
}

@Composable
private fun PlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    iconFont: FontFamily?,
    iconFilledFont: FontFamily?,
) {
    val colors = MaterialTheme.colorScheme
    // Shape morphing: rounder when paused (play affordance), squarer when playing (pause affordance).
    // Fixed container size; only corner radius morphs for a stable M3 transport layout.
    val corner by animateDpAsState(
        targetValue = if (isPlaying) 34.dp else 52.dp,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "playPauseCorner",
    )

    Surface(
        onClick = onClick,
        modifier = Modifier.size(104.dp),
        shape = RoundedCornerShape(corner),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            IconGlyph(
                name = if (isPlaying) "pause" else "play_arrow",
                iconFont = iconFont,
                iconFilledFont = iconFilledFont,
                fallback = if (isPlaying) "⏸" else "▶",
                size = 64.dp,
                color = colors.onPrimaryContainer,
                filled = true,
            )
        }
    }
}

@Composable
private fun SecondaryTransportButton(
    glyph: String,
    fallback: String,
    iconFont: FontFamily?,
    iconFilledFont: FontFamily?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.size(72.dp),
        shape = CircleShape,
        color = colors.surfaceContainerHighest,
        contentColor = colors.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            IconGlyph(
                name = glyph,
                iconFont = iconFont,
                iconFilledFont = iconFilledFont,
                fallback = fallback,
                size = 36.dp,
                color = colors.onSurface,
                filled = true,
            )
        }
    }
}

@Composable
private fun TrackRow(
    track: TrackUiModel,
    selected: Boolean,
    iconFont: FontFamily?,
    iconFilledFont: FontFamily?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val containerColor = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh
    val contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface
    val subColor = if (selected) colors.onSecondaryContainer.copy(alpha = 0.82f) else colors.onSurfaceVariant

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp),
        color = containerColor,
        shape = if (selected) CircleShape else RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Round cover (M3 expressive list selection cue).
            Surface(
                modifier = Modifier.size(56.dp),
                shape = CircleShape,
                color = if (selected) colors.primaryContainer else colors.surfaceContainerHighest,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    IconGlyph(
                        name = "music_note",
                        iconFont = iconFont,
                        iconFilledFont = iconFilledFont,
                        fallback = "♪",
                        size = 24.dp,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        filled = selected,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = track.durationLabel,
                style = MaterialTheme.typography.labelMedium,
                color = subColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BackendStatusPill(mode: BackendMode, message: String?) {
    val colors = MaterialTheme.colorScheme
    val isNative = mode == BackendMode.NATIVE
    val label = if (isNative) "Core: Native" else "Core: Fallback"
    Surface(
        color = if (isNative) colors.secondaryContainer else colors.surfaceContainerHigh,
        shape = CircleShape,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isNative) colors.onSecondaryContainer else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun AudioBackendPill(name: String) {
    val colors = MaterialTheme.colorScheme
    val isReal = name == "mpv"
    Surface(
        color = if (isReal) colors.tertiaryContainer else colors.surfaceContainerHigh,
        shape = CircleShape,
    ) {
        Text(
            text = "Audio: $name",
            style = MaterialTheme.typography.labelSmall,
            color = if (isReal) colors.onTertiaryContainer else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun TrackStateRow(
    track: TrackUiModel,
    resolve: ResolveUiState,
    onResolve: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val cacheLabel = when {
        track.source != TrackSource.REMOTE -> "Demo track"
        track.cachedPath != null -> "Audio cached"
        else -> "Audio not cached"
    }
    val artLabel = when {
        track.source != TrackSource.REMOTE -> null
        track.artworkPath != null -> "art cached"
        else -> "art miss"
    }
    val resolveLabel = when {
        resolve.trackId != track.id -> "Resolve idle"
        resolve.status == ResolveStatus.LOADING -> "Resolving..."
        resolve.status == ResolveStatus.SUCCESS -> (resolve.kind ?: "Resolved")
        resolve.status == ResolveStatus.ERROR -> "Resolve error"
        else -> "Resolve idle"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusChip(text = cacheLabel)
        if (artLabel != null) StatusChip(text = artLabel)
        StatusChip(text = resolveLabel)
        Spacer(Modifier.weight(1f))
        if (track.source == TrackSource.REMOTE) {
            TextButton(onClick = onResolve) {
                Text("Resolve", maxLines = 1)
            }
        } else {
            Text(
                text = "локальный preview",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    val detail = when {
        resolve.trackId == track.id && !resolve.message.isNullOrBlank() -> resolve.message
        track.source == TrackSource.REMOTE && track.cachedPath != null -> track.cachedPath
        else -> null
    }
    if (!detail.isNullOrBlank()) {
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = if (resolve.trackId == track.id && resolve.status == ResolveStatus.ERROR) colors.error else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun StatusChip(text: String) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerHigh, shape = CircleShape) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun SearchRow(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    enabled: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            singleLine = true,
            label = { Text("Search SoundCloud", maxLines = 1) },
            shape = RoundedCornerShape(16.dp),
        )
        TextButton(onClick = onSearch, enabled = enabled) {
            Text(if (enabled) "Search" else "...", maxLines = 1)
        }
    }
}

@Composable
private fun IconGlyph(
    name: String,
    iconFont: FontFamily?,
    iconFilledFont: FontFamily?,
    fallback: String,
    size: Dp,
    color: Color,
    filled: Boolean = false,
) {
    val codepoint = when (name) {
        "play_arrow" -> "\uE037"
        "pause" -> "\uE034"
        "skip_next" -> "\uE044"
        "skip_previous" -> "\uE045"
        "music_note" -> "\uE405"
        else -> null
    }

    val font = if (filled) (iconFilledFont ?: iconFont) else (iconFont ?: iconFilledFont)

    if (font != null && codepoint != null) {
        Text(
            text = codepoint,
            fontFamily = font,
            fontSize = (size.value * 0.72f).sp,
            color = color,
            lineHeight = (size.value * 0.72f).sp,
            maxLines = 1,
        )
    } else {
        Text(
            text = fallback,
            fontSize = (size.value * 0.55f).sp,
            color = color,
            lineHeight = (size.value * 0.55f).sp,
            maxLines = 1,
        )
    }
}
