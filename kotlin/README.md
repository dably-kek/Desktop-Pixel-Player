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
- **Step 4 (2027-01-02, v1.4.9):** safe Rust C ABI bridge adapter in Kotlin
  (`NativeCoreBridge` via JNA + `FallbackCoreBridge`) with explicit path/env
  loading and fallback mode; no PlayerScreen/network/playback wiring.
- **Step 5 (2027-01-02, v1.4.10):** точечный визуальный фикс `WavyProgress` в
  `PlayerScreen.kt` — радиус thumb уменьшен с `24.dp` до `12.dp`, зазор до
  неактивного трека скорректирован пропорционально (`28.dp` -> `16.dp`), без
  изменения логики/рефакторинга.
- **Step 6 (2027-01-02, v1.5.0):** `CoreBridge` подключён к отдельному state/controller
  слою (`PlayerController` + `StateFlow<PlayerUiState>`, модели/парсер в `app/`):
  поиск (`searchJson` -> лёгкие UI-модели с безопасным парсингом), проверка
  кэша/обложки (`cachedPath`/`artworkPath`) и явный `resolve` для выбранного трека.
  Вызовы идут асинхронно (off UI thread), быстрые поиски отменяют предыдущий запрос,
  ошибки `CoreException`/fallback маппятся в состояние UI. Демо-треки остаются
  стартовым/безопасным fallback, сеть/нативное ядро не требуются при запуске.
- **Step 7 (2027-01-02, v1.5.1):** реальное (безопасное) воспроизведение аудио и
  двусторонняя синхронизация `PlayerController` <-> `PlayerScreen`:
  `AudioPlayer` (JavaSound backend + `NoopAudioPlayer` fallback), Play/Pause,
  next/prev, seek по `WavyProgress` (scrub не дёргается во время drag), использование
  `cachedPath`/результата `resolve` при наличии, честный статус/ошибка при
  недоступном источнике/бэкенде, идемпотентное освобождение ресурсов в `close()`.
- **Step 8 (2027-01-02, v1.5.2):** внешний аудио-бэкенд `mpv` (`MpvAudioPlayer`,
  IPC через Unix socket, автоопределение в `PATH`) для реальных форматов
  (MP3/OGG/AAC/HLS/remote URL). Реальная позиция/длительность публикуются из mpv,
  ошибки процесса/бинарника честно попадают в UI, дочерний процесс завершается
  при `stop()`/`close()`.
- **Step 9 (2027-01-02, v1.5.3):** fallback-аудио бэкенд `FfmpegAudioPlayer`
  (управляемые процессы `ffmpeg + pw-cat` pipe или `ffplay`) для локальных файлов
  и remote/HLS URL, когда `mpv` недоступен. Фабрика: `noop/off/none/disabled` ->
  Noop; `javasound|java` -> JavaSound; `ffmpeg|pipewire` -> ffmpeg/ffplay (fallback
  JavaSound -> Noop); `mpv|auto` (по умолчанию) -> mpv, иначе ffmpeg/ffplay, иначе
  JavaSound -> Noop. Позиция/статус/ошибки процессов пробрасываются в UI, дочерние
  процессы завершаются при `stop()/pause()/seek()/close()` без зомби.
- **Step 10 (2027-01-02, v1.5.4):** hardening `FfmpegAudioPlayer` для Arch/PipeWire:
  `pw-cat` получает raw PCM с явными `--raw --rate/--channels/--format` (s16le,
  44.1kHz, stereo), stderr ffmpeg/pw-cat/ffplay отделён от аудио-пайпа и попадает в
  диагностику `PlaybackState.message`. Добавлены таймауты открытия/чтения потока;
  при зависании/ошибке пайпа ffmpeg -> pw-cat выполняется автоматический fallback
  на `ffplay` (`-nodisp -autoexit -loglevel error`). `stop()/pause()/seek()/close()`
  и переключение треков завершают дочерние процессы (включая потомков) без зомби.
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
- Player state/controller layer (`PlayerModels.kt`, `SearchJsonParser.kt`,
  `PlayerController.kt`): `CoreBridge` is injected (native or fallback), state is
  exposed as `StateFlow<PlayerUiState>`, bridge calls run off the UI thread, stale
  search/resolve requests are cancelled, and `CoreException`/parse errors degrade to
  UI messages while keeping demo tracks available.
- Audio playback layer (`app/audio/`): `AudioPlayer` interface + `PlaybackState`,
  `MpvAudioPlayer` (external `mpv` process over IPC Unix socket), `FfmpegAudioPlayer`
  (managed `ffmpeg`+`pw-cat --raw` pipe with explicit s16le/44.1kHz/stereo PCM,
  startup/read timeouts, separated stderr diagnostics, and automatic `ffplay`
  fallback on pipe stall/error; or direct `ffplay` mode) for local/remote/HLS,
  `JavaSoundAudioPlayer` (desktop/JVM javax.sound fallback) and `NoopAudioPlayer`
  (safe fallback). `AudioPlayerFactory` selects backend via `PIXEL_AUDIO_BACKEND`:
  `noop|off|none|disabled` -> Noop; `javasound|java` -> JavaSound; `ffmpeg|pipewire`
  -> ffmpeg/ffplay (fallback JavaSound -> Noop); `mpv|auto` (default) -> mpv, else
  ffmpeg/ffplay, else JavaSound -> Noop. Controller uses cached file or resolved URL
  when available and surfaces backend name / playback/process errors to UI without crashes.
- M3 Expressive UI draft (demo preview + light state wiring):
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
- Minimal state indicators in UI: backend mode (Native/Fallback), search status/errors,
  selected-track cache/resolve status and explicit Resolve action (no autoplay/network on startup).
- Playback controls are wired to controller state: Play/Pause, next/prev, and
  WavyProgress seek (click/drag) update `PlayerController`; scrub drag holds a local
  scrub fraction to avoid progress jitter until commit.
- No packaging/release wiring yet.
- Rust C ABI bridge is available as an optional Kotlin-side adapter (`ffi_c`) and is
  wired through the state/controller layer (not directly from composables). Python/PyO3
  contract remains intact in `../rust`.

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

## Rust C ABI bridge (Step 4) + state wiring (Step 6)

The Kotlin app can use the Rust core through the C ABI exported by
`../rust/src/ffi_c.rs` (`--features ffi_c`, no PyO3). The bridge is optional and
safe to load:

- `com.pixelplayer.core.CoreBridge` — Kotlin contract (scan/search/resolve/cache-path APIs).
- `com.pixelplayer.core.NativeCoreBridge` — JNA-backed implementation; loads
  `pixel_core`, owns the opaque native handle, maps C error codes to
  `CoreException`, and frees native strings/handle (`Closeable`, idempotent close).
- `com.pixelplayer.core.FallbackCoreBridge` — no native calls; optional lookups
  return `null`, core-required operations fail with `CoreErrorCode.UNAVAILABLE`.
- `com.pixelplayer.core.CoreBridgeFactory` — selects native or fallback.

### Build native library (ffi_c)

```bash
# from repo root
cd rust
CARGO_TARGET_DIR=/tmp/opencode/cargo-target cargo build --no-default-features --features ffi_c --release
```

Expected artifact names:
- Linux: `libpixel_core.so`
- Windows: `pixel_core.dll`
- macOS: `libpixel_core.dylib`

### Library loading / env vars

`CoreBridgeFactory.create()` / `NativeCoreBridge.load()` resolve the library in this order:

1. Explicit path argument (`explicitLibPath`).
2. `PIXEL_CORE_LIB_PATH` — full path to the library file.
3. `PIXEL_CORE_LIB_DIR` — directory containing the platform library name.
4. Standard probe locations (if present): `rust/target/{release,debug}/`, `target/{release,debug}/`, `kotlin/native/` relative to the working dir; common Linux dirs (`/usr/local/lib`, `/usr/lib`).
5. JNA system lookup by name (`pixel_core`, uses `java.library.path` / OS loader paths).

Fallback behavior:
- `PIXEL_SC_BACKEND=python` (or `fallback`) forces `FallbackCoreBridge`.
- Any load/create failure returns `FallbackCoreBridge` with a diagnostic reason (UI must not crash).
- After `close()`, bridge methods fail with `UNAVAILABLE` (no use-after-free / no double-destroy).

### Kotlin checks

```bash
cd kotlin
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew --console=plain :app:classes :app:test
```

The native smoke test is optional: it runs only when a built `pixel_core` library
is found; otherwise it is skipped.

## Audio backend (Kotlin preview)

Audio is optional and selected by `AudioPlayerFactory`:

- `PIXEL_AUDIO_BACKEND=mpv|auto` (default): use `mpv` if found in `PATH`
  (`MpvAudioPlayer`, IPC socket). Supports local files and remote URLs/formats
  that mpv supports (MP3/OGG/AAC/HLS/etc.). If mpv is missing, falls back to
  `FfmpegAudioPlayer` (`ffmpeg` + `pw-cat` pipe, or `ffplay`), then
  `JavaSoundAudioPlayer`, then `NoopAudioPlayer`.
- `PIXEL_AUDIO_BACKEND=ffmpeg|pipewire`: force ffmpeg/ffplay backend (fallback to
  JavaSound -> Noop). Useful on systems without mpv but with ffmpeg/PipeWire.
- `PIXEL_AUDIO_BACKEND=javasound|java`: force JavaSound backend (limited formats,
  depends on JVM/SPIs).
- `PIXEL_AUDIO_BACKEND=noop|off|none|disabled`: disable audio.

Runtime notes:
- Active backend name is exposed in UI (`Audio: ...`).
- Playback/process errors are reported through `PlaybackState.message` and shown in UI.
- `MpvAudioPlayer` publishes real position/duration from mpv properties and
  terminates the child process on `stop()`/`close()` (no zombie processes).
- `FfmpegAudioPlayer` runs managed child processes (`ffmpeg` + `pw-cat` or
  `ffplay`) and terminates them on `stop()/pause()/seek()/close()` to avoid
  zombie processes; remote/HLS URLs are passed to ffmpeg/ffplay as inputs.
- Optional system dependencies for full real-format playback: `mpv` (preferred)
  or `ffmpeg` + `pw-cat` (PipeWire) / `ffplay`.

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
