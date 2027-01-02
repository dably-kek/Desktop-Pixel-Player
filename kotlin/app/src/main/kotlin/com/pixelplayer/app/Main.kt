package com.pixelplayer.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.pixelplayer.app.audio.AudioPlayerFactory
import com.pixelplayer.core.CoreBridgeFactory

/**
 * Kotlin M3 preview entry point.
 *
 * Wires a CoreBridge-backed PlayerController (native or fallback) into the UI.
 * No network/resolve/search is triggered at startup; demo tracks remain the
 * safe initial state when the native core or network is unavailable.
 */
fun main() = application {
    val assets = remember { loadPixelAssets() }
    val controller = remember {
        PlayerController(
            bridge = CoreBridgeFactory.create(),
            audioPlayer = AudioPlayerFactory.create(),
        )
    }
    DisposableEffect(controller) {
        onDispose { controller.close() }
    }

    Window(
        onCloseRequest = {
            controller.close()
            exitApplication()
        },
        title = "Pixel Player (Kotlin M3 preview)",
        state = rememberWindowState(size = DpSize(1280.dp, 800.dp)),
    ) {
        val uiState by controller.state.collectAsState()
        PixelPlayerTheme(assets = assets) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surface,
            ) {
                PlayerScreen(
                    assets = assets,
                    uiState = uiState,
                    onQueryChange = controller::updateQuery,
                    onSearch = { controller.search() },
                    onSelectTrack = controller::selectTrack,
                    onResolveSelected = controller::resolveSelected,
                    onPlayPause = controller::togglePlayPause,
                    onNext = controller::nextTrack,
                    onPrevious = controller::previousTrack,
                    onSeekStart = controller::beginScrub,
                    onSeekScrub = controller::scrubTo,
                    onSeekCommit = controller::commitScrub,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
