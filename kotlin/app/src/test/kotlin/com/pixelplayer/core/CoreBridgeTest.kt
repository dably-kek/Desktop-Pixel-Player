package com.pixelplayer.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreBridgeTest {

    @Test
    fun `error code mapping matches C ABI contract`() {
        assertEquals(CoreErrorCode.OK, CoreErrorCode.fromCode(0))
        assertEquals(CoreErrorCode.NOT_FOUND, CoreErrorCode.fromCode(1))
        assertEquals(CoreErrorCode.INVALID_ARGUMENT, CoreErrorCode.fromCode(2))
        assertEquals(CoreErrorCode.INTERNAL, CoreErrorCode.fromCode(3))
        assertEquals(CoreErrorCode.PANIC, CoreErrorCode.fromCode(4))
        assertEquals(CoreErrorCode.UNKNOWN, CoreErrorCode.fromCode(999))
        assertEquals(CoreErrorCode.UNKNOWN, CoreErrorCode.fromCode(-42))
    }

    @Test
    fun `fallback bridge is safe and reports unavailable`() {
        val bridge = FallbackCoreBridge("native missing")
        assertFalse(bridge.isNative)
        assertNull(bridge.scanClientId("client_id=\"abc123456789012345\""))
        assertNull(bridge.cachedPath(1))
        assertNull(bridge.artworkPath(2))

        val searchErr = assertFailsWith<CoreException> { bridge.searchJson("test") }
        assertEquals(CoreErrorCode.UNAVAILABLE, searchErr.errorCode)
        assertTrue(searchErr.message.contains("native missing"))

        val resolveErr = assertFailsWith<CoreException> { bridge.resolve(123) }
        assertEquals(CoreErrorCode.UNAVAILABLE, resolveErr.errorCode)
    }

    @Test
    fun `fallback bridge close is idempotent`() {
        val bridge = FallbackCoreBridge("native missing")
        bridge.close()
        bridge.close() // must not throw
        val err = assertFailsWith<CoreException> { bridge.scanClientId("x") }
        assertEquals(CoreErrorCode.UNAVAILABLE, err.errorCode)
    }

    @Test
    fun `factory forces fallback when backend is python`() {
        val bridge = CoreBridgeFactory.create(
            explicitLibPath = "/definitely/missing/libpixel_core.so",
            env = mapOf(NativeCoreBridge.ENV_BACKEND to "python"),
        )
        assertIs<FallbackCoreBridge>(bridge)
        assertFalse(bridge.isNative)
        val err = assertFailsWith<CoreException> { bridge.searchJson("q") }
        assertEquals(CoreErrorCode.UNAVAILABLE, err.errorCode)
        bridge.close()
    }

    @Test
    fun `factory returns fallback when native library is missing`() {
        val bridge = CoreBridgeFactory.create(
            explicitLibPath = "/definitely/missing/libpixel_core.so",
            env = emptyMap(),
        )
        assertIs<FallbackCoreBridge>(bridge)
        assertTrue((bridge as FallbackCoreBridge).unavailableReason.contains("Unable to load"))
        bridge.close()
    }

    @Test
    fun `library candidate resolution honors explicit path env and standard dirs`() {
        val candidates = NativeCoreBridge.resolveLibraryCandidates(
            explicitPath = "/opt/pixel/libpixel_core.so",
            env = mapOf(
                NativeCoreBridge.ENV_LIB_PATH to "/env/libpixel_core.so",
                NativeCoreBridge.ENV_LIB_DIR to "/env/libdir",
            ),
            osName = "Linux",
            userDir = "/repo/kotlin",
        )
        val values = candidates.map { it.value }
        // Explicit/env paths are always included (actionable diagnostics), even when missing.
        assertEquals("/opt/pixel/libpixel_core.so", values.first())
        assertTrue(values.contains("/env/libpixel_core.so"))
        assertTrue(values.contains("/env/libdir/libpixel_core.so"))
        // Existing standard Linux locations are probed (this machine has /usr/lib).
        assertTrue(values.any { it == "/usr/lib/libpixel_core.so" || it == "/usr/local/lib/libpixel_core.so" || it == "pixel_core" })
        assertEquals("pixel_core", values.last()) // JNA name fallback
    }

    @Test
    fun `platform library names cover supported desktops`() {
        assertEquals(listOf("libpixel_core.so", "pixel_core.so"), NativeCoreBridge.platformLibraryNames("Linux"))
        assertEquals(listOf("pixel_core.dll"), NativeCoreBridge.platformLibraryNames("Windows 11"))
        assertEquals(listOf("libpixel_core.dylib"), NativeCoreBridge.platformLibraryNames("Mac OS X"))
    }

    @Test
    fun `native bridge lifecycle smoke when library is built`() {
        val lib = findBuiltLibrary() ?: run {
            println("SKIP: native pixel_core library not built; fallback/native smoke only")
            return
        }
        val temp = File(System.getProperty("java.io.tmpdir"), "pixel-core-kotlin-test")
        temp.mkdirs()
        val bridge = CoreBridgeFactory.create(
            config = NativeCoreConfig(
                dataDir = temp.absolutePath,
                audioDir = temp.absolutePath,
                artDir = temp.absolutePath,
            ),
            explicitLibPath = lib.absolutePath,
            env = emptyMap(),
        )
        assertIs<NativeCoreBridge>(bridge)
        assertTrue(bridge.isNative)

        // scan_client_id: stateless C ABI function, no network.
        val id = bridge.scanClientId("https://a-v2.sndcdn.com/assets/49-abc.js?client_id=\"abc123456789012345\"")
        assertEquals("abc123456789012345", id)
        assertNull(bridge.scanClientId("no client id here"))

        // not found path lookup (no cache) should map cleanly.
        assertNull(bridge.cachedPath(999999999L))

        bridge.close()
        bridge.close() // idempotent
        val err = assertFailsWith<CoreException> { bridge.scanClientId("x") }
        assertEquals(CoreErrorCode.UNAVAILABLE, err.errorCode)
    }

    private fun findBuiltLibrary(): File? {
        val names = NativeCoreBridge.platformLibraryNames(System.getProperty("os.name", ""))
        val roots = listOf(
            File(System.getProperty("user.dir", ".")),
            File(System.getProperty("user.dir", "."), ".."),
            File(System.getProperty("user.dir", "."), "../.."),
        )
        val candidates = mutableListOf<File>()
        for (root in roots) {
            for (name in names) {
                candidates += File(root, "rust/target/release/$name")
                candidates += File(root, "rust/target/debug/$name")
                candidates += File(root, "../rust/target/release/$name")
                candidates += File(root, "../../rust/target/release/$name")
            }
        }
        candidates += File("/tmp/opencode/cargo-target/release/${names.first()}")
        candidates += File("/tmp/opencode/cargo-target/debug/${names.first()}")
        return candidates.firstOrNull { it.isFile }
    }
}
