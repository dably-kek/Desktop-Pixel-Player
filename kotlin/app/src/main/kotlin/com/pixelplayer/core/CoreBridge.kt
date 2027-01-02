package com.pixelplayer.core

/** Error codes mirrored from rust/src/ffi_c.rs (PIXEL_CORE_ERR_*). */
enum class CoreErrorCode(val code: Int) {
    OK(0),
    NOT_FOUND(1),
    INVALID_ARGUMENT(2),
    INTERNAL(3),
    PANIC(4),
    /** Native library is missing/unavailable or bridge is closed. */
    UNAVAILABLE(100),
    UNKNOWN(-1);

    companion object {
        fun fromCode(code: Int): CoreErrorCode = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

class CoreException(
    val errorCode: CoreErrorCode,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException("[${errorCode.name}] $message", cause)

data class ResolveResult(
    val url: String,
    val kind: String,
    val mime: String,
)

/**
 * Minimal Kotlin-facing contract over the Rust C ABI (`pixel_core_*`).
 *
 * Implementations must be safe to close repeatedly. Native resources (handle,
 * C strings) must not leak on success or error.
 */
interface CoreBridge : AutoCloseable {
    /** True when backed by the native Rust library. */
    val isNative: Boolean

    /** Returns a SoundCloud client_id found in [text], or null when not found. */
    fun scanClientId(text: String): String?

    /** Returns raw JSON array string from core search. */
    fun searchJson(query: String): String

    /** Resolves a track id to a direct/progressive/HLS URL. */
    fun resolve(trackId: Long): ResolveResult

    /** Returns local cached audio path for [trackId], or null when absent. */
    fun cachedPath(trackId: Long): String?

    /** Returns local cached artwork path for [trackId], or null when absent. */
    fun artworkPath(trackId: Long): String?

    override fun close()
}
