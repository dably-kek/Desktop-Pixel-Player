package com.pixelplayer.core

import java.io.File

object CoreBridgeFactory {
    /**
     * Loads a native-backed bridge when available, otherwise returns [FallbackCoreBridge].
     *
     * Selection rules:
     * - `PIXEL_SC_BACKEND=python` forces fallback (same spirit as Python facade).
     * - `PIXEL_CORE_LIB_PATH` / [explicitLibPath] points to a concrete library file.
     * - `PIXEL_CORE_LIB_DIR` + standard locations are probed.
     */
    fun create(
        config: NativeCoreConfig = defaultConfig(),
        explicitLibPath: String? = null,
        env: Map<String, String?> = System.getenv(),
    ): CoreBridge {
        val backend = (env[NativeCoreBridge.ENV_BACKEND] ?: "").trim().lowercase()
        if (backend == "python" || backend == "fallback") {
            return FallbackCoreBridge("Native core disabled by ${NativeCoreBridge.ENV_BACKEND}=$backend")
        }
        return runCatching { NativeCoreBridge.load(config, explicitLibPath) }
            .getOrElse { e ->
                val reason = when (e) {
                    is CoreException -> e.message
                    else -> e.message ?: e::class.java.simpleName
                }
                FallbackCoreBridge(reason)
            }
    }

    /** Config suitable for local dev; real app wiring can override paths explicitly. */
    fun defaultConfig(userHome: String = System.getProperty("user.home", ".")): NativeCoreConfig {
        val base = File(userHome, ".music_player")
        return NativeCoreConfig(
            dataDir = base.absolutePath,
            audioDir = File(base, "music").absolutePath,
            artDir = File(base, "covers").absolutePath,
        )
    }
}
