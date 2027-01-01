# Kotlin migration scaffold (experimental)

This directory is an **isolated** Kotlin/Compose Desktop scaffold for the future
Desktop-Pixel-Player Kotlin app. It does **not** replace the current PySide6
application at repository root.

## Status

- **Step 1 (2027-01-01):** first working Compose Desktop M3 Expressive preview window
  is implemented (no playback/SoundCloud logic yet).
- Target stack: Kotlin/JVM + Compose Multiplatform Desktop (Material 3).
- Baseline for migration decisions: `docs/adr/0001-kotlin-migration-and-rust-core.md`.
- PySide6 archive baseline: tag `pyside6-v1.4.0-archive` / branch `archive/pyside6-v1.4.0` (commit `9787973`).

## What Step 1 contains

- Gradle Kotlin DSL configuration (`settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`).
- Gradle wrapper properties (`gradle/wrapper/gradle-wrapper.properties`, Gradle 8.14.3).
  Wrapper scripts/JAR are ignored by local `.gitignore` in this snapshot and can be
  regenerated with a local Gradle installation (`gradle wrapper`).
- Compose Desktop entry point (`Main.kt`) + M3 theme/assets loader (`Theme.kt`) +
  preview screen (`PlayerScreen.kt`).
- M3 Expressive UI draft:
  - tonal dark surface roles (`surface` / `surfaceContainer*` / `primaryContainer`),
    no decorative 1px borders and no dirty drop-shadows;
  - large rounded cover placeholder (28dp) and rounded main panes (32dp);
  - title/artist hierarchy with stronger weight contrast;
  - wavy progress bar drawn on `Canvas` (phase moves while Playing, amplitude
    smoothly springs to a straight line on Pause);
  - Play/Pause button with shape morphing (corner/size spring animation with
    bouncy damping) plus Prev/Next controls;
  - track list placeholders with active-item pill container + round cover.
- Font/icon assets are loaded from `../assets/fonts/Google_Sans_Flex/` and
  `../assets/icons/m3/` with safe fallback (window must not crash if missing).
- No packaging/release wiring yet.
- No Rust FFI wiring yet (Rust core remains optional and Python/PyO3 contract stays intact in `../rust`).

## Bootstrap / smoke checks

```bash
# from repo root
cd kotlin

# generate wrapper scripts/jar locally if missing (requires local gradle)
gradle wrapper

# configuration smoke check
./gradlew help

# compile Step 1 preview (requires JDK + network for dependencies on first run)
./gradlew :app:classes

# run the preview window (desktop environment required)
./gradlew :app:run
```

**Toolchain note (local check):** on the current machine Gradle runs with JDK 21
(`JAVA_HOME=/usr/lib/jvm/java-21-openjdk`) because the system default JDK 27 breaks
Gradle/Kotlin script compilation for this Gradle version. Use JDK 17/21 for builds.

## Asset reuse

The Kotlin UI reuses existing project assets where possible:

- `../assets/fonts/Google_Sans_Flex/`
- `../assets/icons/m3/`
- `../docs/design/refs/` (visual references)
- `../docs/design/M3_EXPRESSIVE_GUIDE.md` (design rules)

## Boundary with legacy app

- Legacy PySide6 app remains runnable from repo root (`python3 main.py`).
- Rust optional backend contract remains unchanged (`PIXEL_SC_BACKEND=python` fallback).
- Do not copy PySide6 packaging assumptions into Kotlin blindly; Linux/Windows packaging
  will be redesigned when Kotlin reaches feature parity.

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
