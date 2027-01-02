# Pixel Player

A desktop music player for Windows and Linux, written in Python with PySide6
and distributed as a single executable (no Python installation needed for end
users).

**Current version:** `1.5.3` (see `VERSION`).

> **Migration status (2027-01-01):** the PySide6 desktop line is archived at
> `pyside6-v1.4.0-archive` / `archive/pyside6-v1.4.0` (commit `9787973`,
> `v1.4.0` baseline). Active `main` keeps the legacy PySide6 app working while
> Kotlin/Compose migration is prepared in `kotlin/` (see
> `docs/adr/0001-kotlin-migration-and-rust-core.md`). Kotlin Step 1 adds a
> Gradle-wrapper-ready scaffold and a first Compose Desktop M3 Expressive
> preview window (no playback/SoundCloud logic yet). Step 2 polishes that
> preview visually (tonal-surface hierarchy, Google Sans Flex typography
> contrast, M3 wavy progress with spring pause flattening, play/pause shape
> morphing, pill track selection with round covers) with no new playback logic.
> Step 3 applies a visual audit pass on the same preview (weighted Google Sans
> Flex static font family 400/500/600/700 with safe fallback, stricter
> tonal ladder, fixed 104dp play/pause morph radius tween, even transport
> spacing, recalibrated wavy progress/thumb geometry, 3-slot timecode/meta row,
> and library row sizing/shape polish) with no playback/SoundCloud logic.
> Step 4 adds a safe Kotlin adapter over the Rust C ABI (`pixel_core` `ffi_c`):
> JNA-based `NativeCoreBridge` with explicit path/env loading and
> `FallbackCoreBridge` when the native library is unavailable (`PIXEL_SC_BACKEND`
> / missing `.so/.dll/.dylib`), without wiring PlayerScreen to network/playback.
> Step 5 connects `CoreBridge` to a separate Kotlin player state/controller
> layer (`PlayerController` + `StateFlow` UI state): search (`searchJson` parsed
> into lightweight UI models), local cache/artwork checks, and explicit resolve,
> with async execution, request cancellation/race protection, CoreException to UI
> mapping, and demo-track fallback so the preview starts without native core or
> network.
> Step 6 wires a real (safe) Kotlin audio playback layer (`AudioPlayer` with
> JavaSound backend + Noop fallback) to `PlayerController`/`PlayerScreen`:
> Play/Pause, next/prev, and WavyProgress seek are bidirectionally synced with
> playback state/position, scrub drag prevents progress jitter until commit,
> cached/resolved sources are used when available, and unavailable sources are
> reported in UI without crashes (resources are released idempotently on close).
> Step 7 adds an external `mpv` audio backend (`MpvAudioPlayer`, IPC/socket,
> auto-detected in PATH) for real formats (MP3/OGG/AAC/HLS/remote URLs), keeps
> JavaSound/Noop fallbacks, and propagates active audio backend name/errors to UI.
> Step 8 adds a managed ffmpeg/ffplay fallback backend (`FfmpegAudioPlayer`:
> `ffmpeg` + `pw-cat` pipe or `ffplay`) for local/remote/HLS playback when mpv is
> unavailable, with backend selection via `PIXEL_AUDIO_BACKEND`
> (`noop|javasound|ffmpeg|pipewire|mpv|auto`), clean child-process shutdown on
> stop/pause/seek/close, and factory/process-error tests.
> Step 9 (v1.5.4) hardens ffmpeg/PipeWire playback on Arch: `pw-cat` receives raw
> PCM with explicit `--raw --rate/--channels/--format` (s16le/44.1kHz/stereo),
> ffmpeg/pw-cat/ffplay stderr is separated from the audio pipe and surfaced in
> UI diagnostics, open/read timeouts trigger a controlled fallback to
> `ffplay -nodisp -autoexit -loglevel error`, and stop/pause/seek/close/track
> switches terminate child process trees to avoid hangs/zombies.

## Features

- **Material 3 Expressive UI (PySide6)** — redesigned player interface using
  M3 surface-container layers (no decorative card borders), large rounded
  containers, grouped track list rows (pill selection + round cover), and
  spring/eased motion for key interactions (play/pause shape morph, drawer).
- **M3 typography & icons** — Google Sans Flex is bundled and used as the UI
  font (with safe fallback). Icons use Material Symbols Rounded; the app can
  use the bundled variable M3 icon font (`FILL/wght/opsz/GRAD`) when supported
  by the current Qt/PySide build, with automatic fallback to the bundled static
  Rounded fonts.
- **Dynamic color (matugen) + fallback** — when the default accent is active,
  the app can derive M3 tokens from the current track cover via `matugen`
  (cached by source hash). If `matugen` is unavailable/fails (including
  Windows/no binary), the built-in M3 fallback scheme is used with no startup
  failure. Manual accent selection in settings overrides dynamic cover colors.
- **Local library** — add audio files, read tags and embedded cover art,
  keep the library between launches.
- **SoundCloud** — search tracks, play them via HLS or download them to a
  local cache, load cover art.
- **Playback** — play/pause, next/previous, shuffle, repeat, seek with an
  animated M3-style wavy progress bar that smoothly straightens on pause.
- **System integration** — media keys and metadata in the system UI.
  Windows: SMTC (volume overlay). Linux: MPRIS2 (GNOME/KDE "now playing"
  widget, `playerctl`, desktop media keys).
- **Settings** — accent color, automatic next track, remembering volume,
  playlist cover size.
- **Optional Rust core** — SoundCloud can use the optional `pixel_core` Rust
  extension when available; pure Python fallback remains fully supported
  (`PIXEL_SC_BACKEND=python`).
- **Single-file build** — PyInstaller spec included.

## Getting started

### Ready-made application

Download the latest release archive from the repository's **Releases** section:

- **Windows (x86_64):** `PixelPlayer-windows-x86_64.zip` — unpack and run `PixelPlayer.exe` (Windows 10/11).
- **Linux (x86_64):** `pixelplayer-linux-x86_64.tar.gz` — unpack, then run `./pixelplayer` (or install the included desktop entry/icon manually).

Releases are built automatically by GitHub Actions when a version tag is pushed.

On Linux, you can also run from source or build/install locally — see below.

### Run from source

Windows:

```powershell
python -m venv venv
venv\Scripts\pip install -r requirements.txt
venv\Scripts\python.exe main.py
```

Linux:

```bash
python3 -m venv venv
venv/bin/pip install -r requirements.txt
venv/bin/python main.py
```

Python 3.12+ is recommended.

Qt Multimedia on Linux decodes audio through GStreamer. If tracks do not
play, install the codec plugins:

```bash
# Arch
sudo pacman -S gst-plugins-good gst-plugins-bad gst-plugins-ugly gst-libav

# Debian / Ubuntu
sudo apt install gstreamer1.0-plugins-good gstreamer1.0-plugins-bad \
    gstreamer1.0-plugins-ugly gstreamer1.0-libav
```

### Build the executable

Windows:

```powershell
venv\Scripts\pip install -r requirements-dev.txt
venv\Scripts\python.exe -m PyInstaller PixelPlayer.spec --noconfirm
```

The exe appears in `dist\PixelPlayer.exe`.

Linux:

```bash
packaging/linux/build.sh      # build into dist/linux (also builds optional Rust core when cargo is available)
packaging/linux/install.sh    # install into ~/.local
```

Or manually: `venv/bin/python -m PyInstaller PixelPlayer.spec --noconfirm`
produces `dist/pixelplayer`. The install script copies the binary, icon and
`.desktop` entry into `~/.local` (override with `PREFIX=/usr/local`). It also
refreshes desktop/icon caches and clears wofi/rofi drun caches when present, so
the launcher entry updates immediately on Linux/Hyprland setups.

### Design assets (Material 3 Expressive)

UI design rules live in `docs/design/M3_EXPRESSIVE_GUIDE.md` (read it before any UI changes).
The guide references `docs/design/refs/` screenshots and the bundled asset paths:

- `assets/fonts/` — Google Sans Flex (variable + static variants) and bundled
  Material Symbols Rounded static fonts (fallback/compatibility).
- `assets/icons/m3/` — Material Symbols Rounded variable font (`FILL/GRAD/opsz/wght`).

Runtime behavior:
- Fonts are registered via `QFontDatabase.addApplicationFont(...)` at startup.
  If Google Sans Flex is unavailable, the UI falls back to system fonts.
- The icon renderer prefers the M3 variable icon font when the current
  Qt/PySide build supports variable axes; otherwise it falls back to the
  bundled static Rounded fonts.
- Dynamic M3 tokens can be generated from the current cover via `matugen`
  (`m3_color.py`) and are cached by source hash. Missing `matugen`, command
  errors, or unsupported platforms do not break startup/UI — the built-in M3
  scheme is used.

`PixelPlayer.spec` bundles these asset directories when present, so PyInstaller
builds include the M3 fonts/icons. Linux packaging (`packaging/linux/build.sh`
+ `install.sh`) uses the built binary, which carries bundled assets.

## Where data is stored

Settings, the library index, and cover/audio caches live in
`~/.music_player` (`%USERPROFILE%\.music_player` on Windows), outside the
repository.

## Linux notes

The player exposes an MPRIS2 service (`org.mpris.MediaPlayer2.pixelplayer`)
over the session D-Bus. Desktop media keys, the GNOME/KDE "now playing"
widget and `playerctl` all work through it — on Wayland as well as X11.
A second instance does not steal the name from the running one.

```bash
playerctl -l                         # список плееров
playerctl --player=pixelplayer status
playerctl --player=pixelplayer metadata
```

Integration tests for the MPRIS service:

```bash
python3 -m unittest discover -s tests -v
```

## SoundCloud note

The player talks to SoundCloud's public `api-v2` endpoints. The client id is
discovered at runtime and cached locally — no API key or account is required.
SoundCloud may change these endpoints at any time, which can break search or
playback until the client is updated.

## Optional Rust core

The SoundCloud client can offload its heavy part to a Rust extension
(`pixel_core`): client id discovery, track search, transcoding resolution,
HLS and Range-based downloads, cover art. It is optional — without the
extension the pure Python implementation is used and behaviour is identical.

As of `1.4.7`, the Rust code is split into a pure domain `core` (no PyO3),
a thin PyO3 adapter (`ffi_py`, preserves the existing Python contract), and an
isolated C ABI surface (`ffi_c`, feature-gated) for Kotlin/JNI/JNA integration.
The C ABI defines explicit ownership (`*_string_free` / handle destroy), error
codes, and panic-catching at the boundary (see `rust/README.md`).

Build it (requires a Rust toolchain, e.g. [rustup](https://rustup.rs)):

```bash
pip install maturin
cd rust
maturin develop --release
```

To force the Python backend (for debugging or comparison):

```bash
PIXEL_SC_BACKEND=python python main.py
```

If you build the executable while `pixel_core` is installed in the same
environment, PyInstaller bundles it automatically. Tests: `cargo test` in
`rust/` (default PyO3 adapter + core), `cargo test --no-default-features --features ffi_c`
(core + C ABI contract checks), and `python -m unittest discover -s tests -v`
at the repository root (Rust integration tests are skipped when the extension
is not built).

### Kotlin C ABI bridge (experimental)

The Kotlin preview (`kotlin/`) has a safe bridge over the same Rust core via
`ffi_c` (JNA, no JNI glue). Step 5 wires it into a separate player
state/controller layer (`PlayerController` / `StateFlow<PlayerUiState>`) for
search, local cache/artwork checks and explicit resolve. Step 6/7 adds a real
audio playback layer (`AudioPlayer`) with backend selection:

- `PIXEL_AUDIO_BACKEND=mpv|auto` (default): use `mpv` (auto-detected in `PATH`,
  IPC socket) for real formats (MP3/OGG/AAC/HLS/remote URLs); if `mpv` is not
  found, fallback to JavaSound, then to Noop.
- `PIXEL_AUDIO_BACKEND=javasound|java`: force JavaSound backend.
- `PIXEL_AUDIO_BACKEND=noop|off|none|disabled`: disable audio (safe Noop backend).

Play/Pause, next/prev and WavyProgress seek are synced through
`PlayerController`; seek drag uses a scrub state so timer updates do not jerk the
thumb. Playback prefers local cached files and can resolve remote URLs on demand;
unsupported/missing sources and backend/process errors are surfaced as UI
status/errors (no crash). The active audio backend name is shown in the UI.
Child `mpv` process is terminated on `stop()`/`close()` (no zombie processes).
No network call happens at startup.

Optional runtime dependency for full format support: `mpv` installed and
available in `PATH`.

Build the native library for Kotlin/JNA (no PyO3):

```bash
cd rust
CARGO_TARGET_DIR=/tmp/opencode/cargo-target cargo build --no-default-features --features ffi_c --release
# produces target/release/libpixel_core.so (Linux), pixel_core.dll (Windows), libpixel_core.dylib (macOS)
```

Runtime loading/fallback behavior (Kotlin side):

- `PIXEL_SC_BACKEND=python` (or `fallback`) forces `FallbackCoreBridge`.
- `PIXEL_CORE_LIB_PATH=/abs/path/to/libpixel_core.so` loads an explicit library file.
- `PIXEL_CORE_LIB_DIR=/abs/path/to/dir` probes platform library names in that directory.
- Otherwise the loader probes standard dev/release locations (`rust/target/{release,debug}`, `kotlin/native/`, common Linux lib dirs) and then falls back to JNA system lookup (`pixel_core`).
- If the library cannot be loaded, `CoreBridgeFactory.create()` returns `FallbackCoreBridge` (safe no-op/unavailable behavior) instead of crashing the UI.
- `PlayerController` maps `CoreException` / fallback status to UI messages, keeps demo tracks as a safe start state, and cancels stale search/resolve requests.

Kotlin smoke/tests:

```bash
cd kotlin
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew --console=plain :app:classes :app:test
```

## Release (maintainers)

GitHub Releases are built and published automatically by
`.github/workflows/release.yml` for `linux-x86_64` and `windows-x86_64`.
The workflow builds the optional `pixel_core` Rust extension (release mode,
via `maturin`) and then packages a PyInstaller build. If the Rust build fails,
packaging continues with the pure Python SoundCloud fallback.

To publish a release:

```bash
# 1) Bump VERSION (and keep README version in sync)
echo "1.x.x" > VERSION

# 2) Commit the release-ready changes
git add VERSION README.md .github/workflows/release.yml
git commit -m "Release 1.x.x"

# 3) Create and push the tag (triggers the release workflow)
git tag v1.x.x
git push origin main
git push origin v1.x.x
```

You can also run the workflow manually via **Actions → Release → Run workflow**
(`workflow_dispatch`); if no tag input is provided it uses `v<VERSION>`.

## Contributing / workflow rules

Repository workflow rules (commit-per-step, version bump per step, README
updates, Linux/Hyprland desktop cache refresh, and Rust-core fallback
requirements) are documented in `AGENTS.md` and `CONTRIBUTING.md`.

## Licensing

The project code is licensed under the MIT License (see `LICENSE`).
PySide6 is distributed under LGPLv3/GPLv3; its license terms apply to the
bundled Qt libraries in the executable.

## Credits

- **Google Sans Flex** is bundled in `assets/fonts/Google_Sans_Flex/` (SIL Open
  Font License 1.1, see `assets/fonts/Google_Sans_Flex/OFL.txt`).
- Interface icons use **Material Symbols Rounded** (Apache License 2.0),
  bundled as static Regular/Filled fonts in `assets/fonts/` and as a variable
  M3 font in `assets/icons/m3/` (see `assets/fonts/LICENSE.txt` and
  `assets/icons/m3/LICENSE.txt`). They are loaded via Qt's `QFontDatabase` and
  included into the PyInstaller bundle by `PixelPlayer.spec`.
- The application logo (`assets/pixel_player.png`, `assets/pixel_player.ico`)
  is generated by `gen_icon.py`.
