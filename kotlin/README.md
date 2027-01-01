# Kotlin migration scaffold (experimental)

This directory is an **isolated** Kotlin/Compose Desktop scaffold for the future
Desktop-Pixel-Player Kotlin app. It does **not** replace the current PySide6
application at repository root.

## Status

- Scaffold only (no feature parity yet).
- Target stack: Kotlin/JVM + Compose Multiplatform Desktop (Material 3).
- Baseline for migration decisions: `docs/adr/0001-kotlin-migration-and-rust-core.md`.
- PySide6 archive baseline: tag `pyside6-v1.4.0-archive` / branch `archive/pyside6-v1.4.0` (commit `9787973`).

## What this scaffold intentionally contains

- Minimal Gradle Kotlin DSL configuration (`settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`).
- One Compose Desktop entry point (`Main.kt`) with a placeholder M3 window.
- No packaging/release wiring yet.
- No Rust FFI wiring yet (Rust core remains optional and Python/PyO3 contract stays intact in `../rust`).

## Bootstrap / smoke checks

Gradle wrapper JAR is not vendored in this repository snapshot. Use a local Gradle
installation to generate the wrapper once, then use `./gradlew`.

```bash
# from repo root
cd kotlin

# generate wrapper (requires local gradle)
gradle wrapper

# configuration smoke check
./gradlew help

# compile scaffold (requires JDK + network for dependencies on first run)
./gradlew :app:classes
```

If Gradle is unavailable, the scaffold can still be reviewed as configuration/source
skeleton; CI/tooling for Kotlin will be added in a later migration step.

## Asset reuse (planned)

The Kotlin UI should reuse existing project assets where possible:

- `../assets/fonts/Google_Sans_Flex/`
- `../assets/icons/m3/`
- `../docs/design/refs/` (visual references)
- `../docs/design/M3_EXPRESSIVE_GUIDE.md` (design rules)

## Boundary with legacy app

- Legacy PySide6 app remains runnable from repo root (`python3 main.py`).
- Rust optional backend contract remains unchanged (`PIXEL_SC_BACKEND=python` fallback).
- Do not copy PySide6 packaging assumptions into Kotlin blindly; Linux/Windows packaging
  will be redesigned when Kotlin reaches feature parity.
