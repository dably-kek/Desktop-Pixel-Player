# Kotlin migration scaffold (experimental)

This directory is an **isolated** Kotlin/Compose Desktop scaffold for the future
Desktop-Pixel-Player Kotlin app. It does **not** replace the current PySide6
application at repository root.

## Status

- **Step 1 (2027-01-01):** first working Compose Desktop M3 Expressive preview window
  is implemented (no playback/SoundCloud logic yet).
- **Step 2 (2027-01-01):** visual polish pass (tonal hierarchy, typography contrast,
  wavy progress spring flattening, play/pause shape morph, pill track selection).
- **Step 3 (2027-01-02, v1.4.8):** visual audit pass on `Theme.kt` and `PlayerScreen.kt`
  (no playback/SoundCloud logic added).
- Target stack: Kotlin/JVM + Compose Multiplatform Desktop (Material 3).
- Baseline for migration decisions: `docs/adr/0001-kotlin-migration-and-rust-core.md`.
- PySide6 archive baseline: tag `pyside6-v1.4.0-archive` / branch `archive/pyside6-v1.4.0` (commit `9787973`).

## What the Kotlin preview contains

- Gradle Kotlin DSL configuration (`settings.gradle.kts`, `build.gradle.kts`, `app/build.gradle.kts`).
- Gradle wrapper properties (`gradle/wrapper/gradle-wrapper.properties`, Gradle 8.14.3).
  Wrapper scripts/JAR are ignored by local `.gitignore` in this snapshot and can be
  regenerated with a local Gradle installation (`gradle wrapper`).
- Compose Desktop entry point (`Main.kt`) + M3 theme/assets loader (`Theme.kt`) +
  preview screen (`PlayerScreen.kt`).
- M3 Expressive UI draft (visual-only, demo state):
  - tonal dark M3 surface roles (`surface` / `surfaceContainer*` / `primaryContainer`),
    no decorative 1px borders and no dirty drop-shadows;
  - strict tonal ladder: window `surfaceContainerLowest`, panes `surfaceContainerLow`,
    unselected rows `surfaceContainerHigh`, active row `secondaryContainer`;
  - weighted Google Sans Flex static family (400/500/600/700, 24pt statics) with
    safe fallback to variable font / SansSerif when statics are missing;
  - large rounded cover placeholder (32dp) and rounded main panes (32dp);
  - title/artist hierarchy with stronger weight contrast;
  - wavy progress bar drawn on `Canvas` (height 56dp, active/track stroke 7/6dp,
    max amplitude 7dp, wavelength ~ width/9 with 48dp min, 24dp edge padding,
    inactive line starts at progressX+28dp, end dot 4dp, 24dp thumb, phase moves
    while Playing, amplitude springs to a straight line on Pause);
  - 3-slot timecode row: elapsed, center metadata pill (`MP3 · 128 kbps · 44.1 kHz`,
    shown when width > 720dp, maxLines=1/ellipsis), duration;
  - transport controls: even spacing (`SpaceEvenly`, horizontal padding 40dp),
    secondary buttons 72dp with 36dp filled glyphs, fixed 104dp play/pause with
    corner-radius morph 34dp <-> 52dp (`tween(220ms, FastOutSlowInEasing)`) and
    64dp glyph;
  - library list: `headlineSmall` section title, selected row CircleShape /
    unselected RoundedCornerShape(20dp), min row height 76dp, 14dp padding,
    56dp avatar, 12dp internal spacing.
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
