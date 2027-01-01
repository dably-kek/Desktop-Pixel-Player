#!/usr/bin/env bash
# Сборка Linux-бандла Pixel Player (PyInstaller, один файл) в dist/linux.
set -euo pipefail

cd "$(dirname "$0")/../.."

VENV="${VENV:-.venv-build}"
python3 -m venv "$VENV"
"$VENV/bin/pip" install --upgrade pip
"$VENV/bin/pip" install -r requirements-dev.txt

# Опционально: собираем Rust-ядро (pixel_core) в том же venv, чтобы PyInstaller
# собрал бандл с ускоренным SoundCloud backend. Если Rust/maturin недоступны,
# сборка продолжается с чистым Python fallback.
if [ "${PIXEL_BUILD_RUST_CORE:-1}" != "0" ]; then
    if command -v cargo >/dev/null 2>&1; then
        echo "[build] Building optional Rust core (pixel_core)..."
        "$VENV/bin/pip" install maturin
        (cd rust && VIRTUAL_ENV="$(cd .. && pwd)/$VENV" "$(cd .. && pwd)/$VENV/bin/maturin" develop --release)
    else
        echo "[build] cargo not found; skipping optional Rust core (Python fallback will be used)."
    fi
fi

# PixelPlayer.spec бандлит assets/fonts/ и assets/icons/m3/ (если есть) —
# отдельное копирование ассетов в dist/linux не требуется для onefile.
"$VENV/bin/python" -m PyInstaller PixelPlayer.spec --noconfirm --clean

OUT="dist/linux"
rm -rf "$OUT"
mkdir -p "$OUT"
cp dist/pixelplayer "$OUT/pixelplayer"
cp assets/pixel_player.png "$OUT/pixelplayer.png"
cp packaging/linux/pixelplayer.desktop "$OUT/pixelplayer.desktop"

echo "Готово: $OUT"
echo "Установка: packaging/linux/install.sh"
