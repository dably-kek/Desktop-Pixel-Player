package com.pixelplayer.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

/**
 * Step 1 Kotlin migration entry point.
 *
 * Shows a real M3 Expressive frame (tonal surfaces, typography hierarchy,
 * wavy progress, shape-morphing play/pause) without playback/SoundCloud logic.
 */
fun main() = application {
    val assets = remember { loadPixelAssets() }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Pixel Player (Kotlin M3 preview)",
        state = rememberWindowState(size = DpSize(1280.dp, 800.dp)),
    ) {
        PixelPlayerTheme(assets = assets) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surface,
            ) {
                PlayerScreen(assets = assets, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
