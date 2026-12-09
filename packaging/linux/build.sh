#!/usr/bin/env bash
# Сборка Linux-бандла Pixel Player (PyInstaller, один файл) в dist/linux.
set -euo pipefail

cd "$(dirname "$0")/../.."

VENV="${VENV:-.venv-build}"
python3 -m venv "$VENV"
"$VENV/bin/pip" install --upgrade pip
"$VENV/bin/pip" install -r requirements-dev.txt
"$VENV/bin/python" -m PyInstaller PixelPlayer.spec --noconfirm --clean

OUT="dist/linux"
rm -rf "$OUT"
mkdir -p "$OUT"
cp dist/pixelplayer "$OUT/pixelplayer"
cp assets/pixel_player.png "$OUT/pixelplayer.png"
cp packaging/linux/pixelplayer.desktop "$OUT/pixelplayer.desktop"

echo "Готово: $OUT"
echo "Установка: packaging/linux/install.sh"
