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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

private data class DemoTrack(
    val title: String,
    val artist: String,
    val durationSeconds: Int,
) {
    val durationLabel: String
        get() = formatTime(durationSeconds)
}

private val demoTracks = listOf(
    DemoTrack("Neon Drift", "Pixel Player", 3 * 60 + 24),
    DemoTrack("Midnight Signal", "Synth Archive", 4 * 60 + 1),
    DemoTrack("Soft Static", "Low Frequency", 2 * 60 + 58),
    DemoTrack("Afterglow", "Glass Waves", 3 * 60 + 47),
)

private fun formatTime(totalSeconds: Int): String {
    val s = totalSeconds.coerceAtLeast(0)
    val m = s / 60
    val sec = s % 60
    return "%d:%02d".format(m, sec)
}

@Composable
fun PlayerScreen(assets: PixelAssets, modifier: Modifier = Modifier) {
    var isPlaying by remember { mutableStateOf(true) }
    var selectedTrack by remember { mutableIntStateOf(0) }
    var progress by remember { mutableStateOf(0.37f) }
    val colors = MaterialTheme.colorScheme

    // Demo-only local motion so the wavy progress visibly moves in Playing state.
    LaunchedEffect(isPlaying, selectedTrack) {
        while (isPlaying) {
            kotlinx.coroutines.delay(80)
            progress += 0.0025f
            if (progress >= 1f) progress = 0f
        }
    }

    val track = demoTracks[selectedTrack]
    val elapsedLabel = formatTime((progress * track.durationSeconds).toInt())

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
                Text(
                    text = "Now playing",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Start),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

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

                WavyProgress(
                    isPlaying = isPlaying,
                    progress = progress,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    activeColor = colors.primary,
                    trackColor = colors.surfaceContainerHighest,
                    thumbColor = colors.primary,
                    stopColor = colors.onSurfaceVariant.copy(alpha = 0.45f),
                )

                BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                ) {
                    val showMetaPill = maxWidth > 720.dp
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
                                    text = "MP3 · 128 kbps · 44.1 kHz",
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
                            text = track.durationLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            textAlign = TextAlign.End,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                TransportControls(
                    isPlaying = isPlaying,
                    onPlayPause = { isPlaying = !isPlaying },
                    onPrev = {
                        selectedTrack = (selectedTrack - 1 + demoTracks.size) % demoTracks.size
                        progress = 0f
                    },
                    onNext = {
                        selectedTrack = (selectedTrack + 1) % demoTracks.size
                        progress = 0f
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
                    text = "Local preview · ${demoTracks.size} tracks",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(demoTracks) { index, item ->
                        TrackRow(
                            track = item,
                            selected = index == selectedTrack,
                            iconFont = assets.iconFont,
                            iconFilledFont = assets.iconFilledFont,
                            onClick = { selectedTrack = index },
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

    Canvas(modifier = modifier) {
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
    track: DemoTrack,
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
