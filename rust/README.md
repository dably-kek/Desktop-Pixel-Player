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

## Current layout

- `src/lib.rs` currently mixes:
  - domain/core logic (search/resolve/download/cache/artwork/client_id helpers)
  - PyO3 module exports and Python object conversions

This is acceptable for the current PySide6/Python app, but not ideal for Kotlin FFI.

## Target boundary (for Kotlin migration)

Split into layers without changing behavior:

1. `core` (pure Rust, no PyO3)
   - HTTP/parse/cache/download/search logic
   - typed errors, testable functions
2. `ffi_py` (PyO3 adapter)
   - keeps existing Python function names/signatures/return shapes
3. `ffi_c` (future, C ABI)
   - stable `extern "C"` surface for Kotlin/JNI/JNA/KMP cinterop
   - explicit memory ownership (`*_free_*`) and error codes/messages

## FFI safety rules (future)

- No panics across FFI boundaries.
- No PyO3 types in the pure core layer.
- Preserve behavior parity with Python fallback (use existing tests as contract).
- Keep the native library optional on the Kotlin side; fallback remains mandatory.

## Local checks

```bash
cd rust
cargo test

# Python integration tests (from repo root, when extension is built)
cd ..
python3 -m unittest discover -s tests -v
```
