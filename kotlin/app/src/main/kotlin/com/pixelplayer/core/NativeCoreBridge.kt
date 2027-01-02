package com.pixelplayer.core

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JNA mapping for the C ABI exported by `rust/src/ffi_c.rs` (feature `ffi_c`).
 *
 * Ownership contract (mirrors rust/README.md / ffi_c.rs):
 * - Any string pointer returned by the native API must be freed with [pixel_core_string_free].
 * - [pixel_core_create] returns an opaque handle that must be destroyed with [pixel_core_destroy].
 * - Input strings are borrowed by native code for the duration of the call.
 */
internal interface PixelCoreNative : Library {
    fun pixel_core_create(
        dataDir: String,
        audioDir: String,
        artDir: String,
        cacheMaxBytes: Long,
        apiBase: String,
        artProxy: String,
    ): Pointer?

    fun pixel_core_destroy(handle: Pointer?)
    fun pixel_core_last_error_message(): Pointer?
    fun pixel_core_string_free(ptr: Pointer?)

    fun pixel_core_scan_client_id(text: String, outId: PointerByReference): Int
    fun pixel_core_search_json(handle: Pointer?, query: String, outJson: PointerByReference): Int
    fun pixel_core_resolve(
        handle: Pointer?,
        trackId: Long,
        outUrl: PointerByReference,
        outKind: PointerByReference,
        outMime: PointerByReference,
    ): Int
    fun pixel_core_cached_path(handle: Pointer?, trackId: Long, outPath: PointerByReference): Int
    fun pixel_core_artwork_path(handle: Pointer?, trackId: Long, outPath: PointerByReference): Int
}

data class NativeCoreConfig(
    val dataDir: String,
    val audioDir: String,
    val artDir: String,
    val cacheMaxBytes: Long = 512L * 1024L * 1024L,
    val apiBase: String = "https://api-v2.soundcloud.com",
    val artProxy: String = "",
)

/**
 * Native-backed [CoreBridge]. Loads `pixel_core` C ABI and owns one opaque handle.
 *
 * The instance is safe to close repeatedly; after close all operations fail with
 * [CoreErrorCode.UNAVAILABLE].
 */
class NativeCoreBridge private constructor(
    private val native: PixelCoreNative,
    private val handle: Pointer,
) : CoreBridge {

    private val closed = AtomicBoolean(false)
    override val isNative: Boolean = true

    override fun scanClientId(text: String): String? {
        ensureOpen()
        val out = PointerByReference()
        val code = native.pixel_core_scan_client_id(text, out)
        return when (CoreErrorCode.fromCode(code)) {
            CoreErrorCode.OK -> consumeRequiredString(out, "pixel_core_scan_client_id")
            CoreErrorCode.NOT_FOUND -> {
                freeIfPresent(out)
                null
            }
            else -> {
                freeIfPresent(out)
                throw nativeError("pixel_core_scan_client_id", code)
            }
        }
    }

    override fun searchJson(query: String): String {
        ensureOpen()
        val out = PointerByReference()
        val code = native.pixel_core_search_json(handle, query, out)
        if (code != CoreErrorCode.OK.code) {
            freeIfPresent(out)
            throw nativeError("pixel_core_search_json", code)
        }
        return consumeRequiredString(out, "pixel_core_search_json")
    }

    override fun resolve(trackId: Long): ResolveResult {
        ensureOpen()
        val outUrl = PointerByReference()
        val outKind = PointerByReference()
        val outMime = PointerByReference()
        val code = native.pixel_core_resolve(handle, trackId, outUrl, outKind, outMime)
        if (code != CoreErrorCode.OK.code) {
            freeIfPresent(outUrl)
            freeIfPresent(outKind)
            freeIfPresent(outMime)
            throw nativeError("pixel_core_resolve", code)
        }
        try {
            return ResolveResult(
                url = consumeRequiredString(outUrl, "pixel_core_resolve/out_url"),
                kind = consumeRequiredString(outKind, "pixel_core_resolve/out_kind"),
                mime = consumeRequiredString(outMime, "pixel_core_resolve/out_mime"),
            )
        } catch (t: Throwable) {
            // consumeRequiredString frees each pointer it reads; this is defensive.
            freeIfPresent(outUrl)
            freeIfPresent(outKind)
            freeIfPresent(outMime)
            throw t
        }
    }

    override fun cachedPath(trackId: Long): String? = optionalPath("pixel_core_cached_path") { out ->
        native.pixel_core_cached_path(handle, trackId, out)
    }

    override fun artworkPath(trackId: Long): String? = optionalPath("pixel_core_artwork_path") { out ->
        native.pixel_core_artwork_path(handle, trackId, out)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { native.pixel_core_destroy(handle) }
    }

    private fun ensureOpen() {
        if (closed.get()) {
            throw CoreException(CoreErrorCode.UNAVAILABLE, "NativeCoreBridge is closed")
        }
    }

    private fun optionalPath(op: String, call: (PointerByReference) -> Int): String? {
        ensureOpen()
        val out = PointerByReference()
        val code = call(out)
        return when (CoreErrorCode.fromCode(code)) {
            CoreErrorCode.OK -> consumeRequiredString(out, op)
            CoreErrorCode.NOT_FOUND -> {
                freeIfPresent(out)
                null
            }
            else -> {
                freeIfPresent(out)
                throw nativeError(op, code)
            }
        }
    }

    private fun nativeError(op: String, code: Int): CoreException {
        val errCode = CoreErrorCode.fromCode(code)
        val msg = readLastError() ?: "native error code=$code"
        return CoreException(errCode, "$op failed: $msg")
    }

    private fun readLastError(): String? {
        val p = runCatching { native.pixel_core_last_error_message() }.getOrNull() ?: return null
        return try {
            p.getString(0, Charsets.UTF_8.name())
        } finally {
            runCatching { native.pixel_core_string_free(p) }
        }
    }

    private fun consumeRequiredString(ref: PointerByReference, op: String): String {
        val p = ref.value ?: throw CoreException(
            CoreErrorCode.INTERNAL,
            "$op returned OK but output string was null",
        )
        return try {
            p.getString(0, Charsets.UTF_8.name())
        } finally {
            ref.value = null
            runCatching { native.pixel_core_string_free(p) }
        }
    }

    private fun freeIfPresent(ref: PointerByReference) {
        val p = ref.value ?: return
        ref.value = null
        runCatching { native.pixel_core_string_free(p) }
    }

    companion object {
        /** Explicit env var for full path to the native library file. */
        const val ENV_LIB_PATH = "PIXEL_CORE_LIB_PATH"
        /** Explicit env var for directory containing the native library. */
        const val ENV_LIB_DIR = "PIXEL_CORE_LIB_DIR"
        /** Env var mirroring the Python-side backend selector (python disables native). */
        const val ENV_BACKEND = "PIXEL_SC_BACKEND"

        fun load(config: NativeCoreConfig, explicitPath: String? = null): NativeCoreBridge {
            val lib = loadLibrary(explicitPath)
            val handle = lib.pixel_core_create(
                config.dataDir,
                config.audioDir,
                config.artDir,
                config.cacheMaxBytes,
                config.apiBase,
                config.artProxy,
            ) ?: run {
                val msg = runCatching {
                    val p = lib.pixel_core_last_error_message()
                    try { p?.getString(0, Charsets.UTF_8.name()) } finally {
                        if (p != null) runCatching { lib.pixel_core_string_free(p) }
                    }
                }.getOrNull()
                throw CoreException(
                    CoreErrorCode.INTERNAL,
                    "pixel_core_create returned null${msg?.let { ": $it" } ?: ""}",
                )
            }
            return NativeCoreBridge(lib, handle)
        }

        internal fun loadLibrary(explicitPath: String? = null): PixelCoreNative {
            val candidates = resolveLibraryCandidates(explicitPath)
            val errors = mutableListOf<String>()
            for (candidate in candidates) {
                val result = runCatching {
                    if (candidate.isFilePath) Native.load(candidate.value, PixelCoreNative::class.java)
                    else Native.load(candidate.value, PixelCoreNative::class.java)
                }
                if (result.isSuccess) return result.getOrThrow()
                errors += "${candidate.value}: ${result.exceptionOrNull()?.message ?: "load failed"}"
            }
            throw CoreException(
                CoreErrorCode.UNAVAILABLE,
                "Unable to load pixel_core native library. Tried: ${errors.joinToString(" | ")}",
            )
        }

        internal data class LibCandidate(val value: String, val isFilePath: Boolean)

        internal fun resolveLibraryCandidates(
            explicitPath: String? = null,
            env: Map<String, String?> = System.getenv(),
            osName: String = System.getProperty("os.name", ""),
            userDir: String = System.getProperty("user.dir", "."),
        ): List<LibCandidate> {
            val names = platformLibraryNames(osName)
            val out = linkedSetOf<LibCandidate>()

            fun addFile(path: String?, onlyIfExists: Boolean = true) {
                if (path.isNullOrBlank()) return
                val f = File(path)
                if (!onlyIfExists || f.isFile) out += LibCandidate(f.absolutePath, isFilePath = true)
            }

            fun addDir(dir: String?, onlyIfExists: Boolean = true) {
                if (dir.isNullOrBlank()) return
                for (name in names) addFile(File(dir, name).path, onlyIfExists = onlyIfExists)
            }

            // Explicit / env-configured paths are always tried so errors are actionable.
            addFile(explicitPath, onlyIfExists = false)
            addFile(env[ENV_LIB_PATH], onlyIfExists = false)
            addDir(env[ENV_LIB_DIR], onlyIfExists = false)

            // Standard dev locations relative to current dir and repo layout.
            val roots = listOf(File(userDir), File(userDir, ".."), File(userDir, "../.."))
            for (root in roots) {
                for (name in names) {
                    addFile(File(root, "rust/target/release/$name").path)
                    addFile(File(root, "rust/target/debug/$name").path)
                    addFile(File(root, "target/release/$name").path)
                    addFile(File(root, "target/debug/$name").path)
                    addFile(File(root, "kotlin/native/$name").path)
                }
            }

            // Standard Linux locations (also useful for Hyprland/Arch packaging).
            if (osName.contains("linux", ignoreCase = true)) {
                for (name in names) {
                    addFile("/usr/local/lib/$name")
                    addFile("/usr/lib/$name")
                }
            }

            // Fallback to JNA/system loader name resolution (java.library.path, ld paths).
            out += LibCandidate("pixel_core", isFilePath = false)
            return out.toList()
        }

        internal fun platformLibraryNames(osName: String): List<String> {
            val lower = osName.lowercase()
            return when {
                lower.contains("win") -> listOf("pixel_core.dll")
                lower.contains("mac") || lower.contains("darwin") -> listOf("libpixel_core.dylib")
                else -> listOf("libpixel_core.so", "pixel_core.so")
            }
        }
    }
}
