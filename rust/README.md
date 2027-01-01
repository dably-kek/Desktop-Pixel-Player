# pixel_core (Rust) — current state and migration boundary

`pixel_core` is an **optional** Rust backend for the SoundCloud-heavy path.
The Python app remains fully functional without it.

## Current contract (must remain working)

- Build/distribution: PyO3 + maturin (`cdylib`, `rlib`).
- Python import name: `pixel_core`.
- Python facade: `../sc_client.py` uses Rust when available and falls back to
  pure Python on import/init/runtime failure.
- Force Python fallback: `PIXEL_SC_BACKEND=python`.
- Release workflow builds the Rust wheel in release mode, but packaging must
  continue if the Rust build fails.

Do not break this contract during Kotlin migration.

## Layout (after core/FFI split)

- `src/core.rs` — pure domain logic (no PyO3, no C ABI types):
  SoundCloud client_id/search/resolve/HLS/range download/artwork/cache helpers.
  This is the layer intended for reuse by future FFI adapters.
- `src/ffi_py.rs` — thin PyO3 adapter over `core`.
  Preserves the existing Python class/function names, signatures and return
  shapes (`Core`, `scan_client_id`).
- `src/ffi_c.rs` — isolated C ABI carcass (feature `ffi_c`) for future
  Kotlin/JNI/JNA integration. No PyO3 dependency.
- `src/lib.rs` — crate wiring and feature exports.

## Build modes

```bash
# Default (Python/PyO3 adapter + core), used by maturin/python app
cd rust
cargo test

# Core + C ABI boundary only (no PyO3)
CARGO_TARGET_DIR=/tmp/opencode/cargo-target cargo test --no-default-features --features ffi_c

# Compile-check C ABI surface
CARGO_TARGET_DIR=/tmp/opencode/cargo-target cargo check --no-default-features --features ffi_c

# Python extension (dev)
maturin develop --release
```

## C ABI contract (ffi_c, draft)

Feature: `ffi_c` (disabled by default).

### Error codes

- `0` (`PIXEL_CORE_OK`) — success.
- `1` (`PIXEL_CORE_ERR_NOT_FOUND`) — requested value not found (e.g. no cache entry / no client_id match).
- `2` (`PIXEL_CORE_ERR_INVALID_ARGUMENT`) — null/invalid argument.
- `3` (`PIXEL_CORE_ERR_INTERNAL`) — domain/runtime/internal error.
- `4` (`PIXEL_CORE_ERR_PANIC`) — panic caught at FFI boundary (must not unwind across C ABI).

### Ownership / memory

- Opaque handle: `PixelCoreHandle` is created by `pixel_core_create` and must be
  destroyed by `pixel_core_destroy`. Do not free it with any other allocator.
- Strings returned by the API are owned C strings allocated by Rust and must be
  freed with `pixel_core_string_free`.
- Input `*const c_char` arguments are borrowed; the API does not retain or free them.
- On error, output string pointers are set to `NULL` and thread-local last error
  is set. Read it with `pixel_core_last_error_message()` (returned string must
  also be freed with `pixel_core_string_free`).

### Current exported surface (minimal carcass)

- `pixel_core_create / pixel_core_destroy`
- `pixel_core_last_error_message / pixel_core_string_free`
- `pixel_core_scan_client_id`
- `pixel_core_search_json`
- `pixel_core_resolve` (url/kind/mime out strings)
- `pixel_core_cached_path / pixel_core_artwork_path`

The C ABI is intentionally small and will expand as Kotlin integration needs it.
All new FFI functions must follow the same ownership/error/panic rules.

## FFI safety rules

- No panics across FFI boundaries (catch at boundary).
- No PyO3 types in the pure core layer.
- Preserve behavior parity with Python fallback (use existing tests as contract).
- Keep the native library optional on the Kotlin side; fallback remains mandatory.

## Local checks

```bash
cd rust
CARGO_TARGET_DIR=/tmp/opencode/cargo-target cargo test
CARGO_TARGET_DIR=/tmp/opencode/cargo-target cargo test --no-default-features --features ffi_c

# Python integration tests (from repo root, when extension is built)
cd ..
python3 -m unittest discover -s tests -v
```
