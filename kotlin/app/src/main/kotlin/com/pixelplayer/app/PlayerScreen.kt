package com.pixelplayer.app

import androidx.compose.animation.core.Animatable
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

private data class DemoTrack(
    val title: String,
    val artist: String,
    val duration: String,
)

private val demoTracks = listOf(
    DemoTrack("Neon Drift", "Pixel Player", "3:24"),
    DemoTrack("Midnight Signal", "Synth Archive", "4:01"),
    DemoTrack("Soft Static", "Low Frequency", "2:58"),
    DemoTrack("Afterglow", "Glass Waves", "3:47"),
)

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

    Row(
        modifier = modifier
            .fillMaxSize()
            .background(colors.surface)
            .padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Main player pane
        Surface(
            modifier = Modifier.weight(1.1f).fillMaxHeight(),
            color = colors.surfaceContainerLow,
            shape = RoundedCornerShape(32.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Now playing",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Start),
                )

                CoverPlaceholder(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    iconFont = assets.iconFont,
                )

                TrackHeader(
                    title = demoTracks[selectedTrack].title,
                    artist = demoTracks[selectedTrack].artist,
                )

                WavyProgress(
                    isPlaying = isPlaying,
                    progress = progress,
                    modifier = Modifier.fillMaxWidth().height(28.dp),
                    activeColor = colors.primary,
                    trackColor = colors.surfaceContainerHighest,
                    thumbColor = colors.primary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("1:13", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    Text(demoTracks[selectedTrack].duration, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }

                TransportControls(
                    isPlaying = isPlaying,
                    onPlayPause = { isPlaying = !isPlaying },
                    onPrev = { selectedTrack = (selectedTrack - 1 + demoTracks.size) % demoTracks.size },
                    onNext = { selectedTrack = (selectedTrack + 1) % demoTracks.size },
                    iconFont = assets.iconFont,
                )
            }
        }

        // Track list pane
        Surface(
            modifier = Modifier.weight(0.9f).fillMaxHeight(),
            color = colors.surfaceContainerLow,
            shape = RoundedCornerShape(32.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Library",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface,
                )
                Text(
                    text = "M3 Expressive draft — placeholders only",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(demoTracks) { index, track ->
                        TrackRow(
                            track = track,
                            selected = index == selectedTrack,
                            iconFont = assets.iconFont,
                            onClick = { selectedTrack = index },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverPlaceholder(modifier: Modifier = Modifier, iconFont: FontFamily?) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        color = colors.primaryContainer,
        shape = RoundedCornerShape(28.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            // Tonal decorative circles (no borders/shadows) for depth.
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    color = colors.onPrimaryContainer.copy(alpha = 0.08f),
                    radius = size.minDimension * 0.42f,
                    center = Offset(size.width * 0.78f, size.height * 0.28f),
                )
                drawCircle(
                    color = colors.primary.copy(alpha = 0.12f),
                    radius = size.minDimension * 0.30f,
                    center = Offset(size.width * 0.22f, size.height * 0.76f),
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                IconGlyph(
                    name = "music_note",
                    iconFont = iconFont,
                    fallback = "♪",
                    size = 72.dp,
                    color = colors.onPrimaryContainer,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Pixel Player",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onPrimaryContainer.copy(alpha = 0.9f),
                )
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
        verticalArrangement = Arrangement.spacedBy(4.dp),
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
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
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
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    Canvas(modifier = modifier) {
        val midY = size.height / 2f
        val trackStroke = 5.dp.toPx()
        val activeStroke = 6.dp.toPx()
        val wavelength = 44.dp.toPx()
        val maxAmp = 5.dp.toPx() * amplitude
        val progressX = (size.width * progress).coerceIn(0f, size.width)

        // Inactive track (straight).
        drawLine(
            color = trackColor,
            start = Offset(progressX, midY),
            end = Offset(size.width, midY),
            strokeWidth = trackStroke,
            cap = StrokeCap.Round,
        )

        // Active track (wavy when playing, straight when paused).
        if (progressX > 0f) {
            val path = Path()
            var x = 0f
            val step = 2.dp.toPx().coerceAtLeast(2f)
            fun yAt(px: Float): Float {
                val wave = sin((px / wavelength) * 2f * PI.toFloat() + phase)
                return midY + wave * maxAmp
            }
            path.moveTo(0f, yAt(0f))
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

        // Thumb
        drawCircle(
            color = thumbColor,
            radius = 6.dp.toPx(),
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
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SecondaryTransportButton(
            glyph = "skip_previous",
            fallback = "⏮",
            iconFont = iconFont,
            contentDescription = "Previous",
            onClick = onPrev,
        )

        PlayPauseButton(
            isPlaying = isPlaying,
            onClick = onPlayPause,
            iconFont = iconFont,
        )

        SecondaryTransportButton(
            glyph = "skip_next",
            fallback = "⏭",
            iconFont = iconFont,
            contentDescription = "Next",
            onClick = onNext,
        )
    }
}

@Composable
private fun PlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    iconFont: FontFamily?,
) {
    val colors = MaterialTheme.colorScheme
    // Shape morphing: circle-like when playing, more squared when paused.
    // Spring gives a slight expressive overshoot/bounce.
    val corner by animateDpAsState(
        targetValue = if (isPlaying) 22.dp else 36.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "playPauseCorner",
    )
    val containerSize by animateDpAsState(
        targetValue = if (isPlaying) 84.dp else 92.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "playPauseSize",
    )

    Surface(
        onClick = onClick,
        modifier = Modifier.size(containerSize),
        shape = RoundedCornerShape(corner),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            IconGlyph(
                name = if (isPlaying) "pause" else "play_arrow",
                iconFont = iconFont,
                fallback = if (isPlaying) "⏸" else "▶",
                size = 36.dp,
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
    contentDescription: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.size(56.dp),
        shape = CircleShape,
        color = colors.surfaceContainerHighest,
        contentColor = colors.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            IconGlyph(
                name = glyph,
                iconFont = iconFont,
                fallback = fallback,
                size = 26.dp,
                color = colors.onSurface,
            )
        }
    }
}

@Composable
private fun TrackRow(
    track: DemoTrack,
    selected: Boolean,
    iconFont: FontFamily?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bg = if (selected) colors.secondaryContainer else colors.surfaceContainer
    val shape = RoundedCornerShape(24.dp) // pill/container feel for list item
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        color = bg,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Round cover (M3 expressive list selection cue from ref).
            Surface(
                modifier = Modifier.size(48.dp),
                shape = CircleShape,
                color = if (selected) colors.primaryContainer else colors.surfaceContainerHighest,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    IconGlyph(
                        name = "music_note",
                        iconFont = iconFont,
                        fallback = "♪",
                        size = 22.dp,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        filled = selected,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) colors.onSecondaryContainer.copy(alpha = 0.85f) else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = track.duration,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun IconGlyph(
    name: String,
    iconFont: FontFamily?,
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

    if (iconFont != null && codepoint != null) {
        // Use Material Symbols Rounded font from assets/icons/m3.
        // Note: variable axes (FILL) control is limited in this scaffold;
        // filled/outline distinction is represented by state/context in UI.
        Text(
            text = codepoint,
            fontFamily = iconFont,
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
