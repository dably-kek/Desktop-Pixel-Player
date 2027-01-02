package com.pixelplayer.core

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Safe fallback used when the native Rust core is not available.
 *
 * It never touches JNI/JNA and never throws from [close]. Optional lookups
 * return null; operations that require the real core fail with [CoreErrorCode.UNAVAILABLE].
 */
class FallbackCoreBridge(
    private val reason: String = "Native pixel_core library is not available",
) : CoreBridge {
    private val closed = AtomicBoolean(false)

    override val isNative: Boolean = false

    val unavailableReason: String get() = reason

    override fun scanClientId(text: String): String? {
        ensureOpen()
        return null
    }

    override fun searchJson(query: String): String {
        ensureOpen()
        throw unavailable()
    }

    override fun resolve(trackId: Long): ResolveResult {
        ensureOpen()
        throw unavailable()
    }

    override fun cachedPath(trackId: Long): String? {
        ensureOpen()
        return null
    }

    override fun artworkPath(trackId: Long): String? {
        ensureOpen()
        return null
    }

    override fun close() {
        closed.set(true)
    }

    private fun ensureOpen() {
        if (closed.get()) {
            throw CoreException(CoreErrorCode.UNAVAILABLE, "FallbackCoreBridge is closed: $reason")
        }
    }

    private fun unavailable() = CoreException(CoreErrorCode.UNAVAILABLE, reason)
}
