#!/usr/bin/env bash
# Установка собранного бандла в ~/.local (или $PREFIX) для текущего пользователя.
set -euo pipefail

cd "$(dirname "$0")/../.."

SRC="dist/linux"
PREFIX="${PREFIX:-$HOME/.local}"
APP_DIR="$PREFIX/share/applications"
ICON_DIR="$PREFIX/share/icons/hicolor/256x256/apps"

if [ ! -x "$SRC/pixelplayer" ]; then
    echo "Сначала соберите бандл: packaging/linux/build.sh" >&2
    exit 1
fi

install -Dm755 "$SRC/pixelplayer" "$PREFIX/bin/pixelplayer"
install -Dm644 assets/pixel_player.png "$ICON_DIR/pixelplayer.png"
install -Dm644 packaging/linux/pixelplayer.desktop "$APP_DIR/pixelplayer.desktop"
# Прописываем абсолютный путь к бинарнику: в сессиях, где ~/.local/bin не в PATH
# (часто Hyprland/rofi/drun), запись `Exec=pixelplayer` не запускается.
sed -i "s|^Exec=pixelplayer|Exec=$PREFIX/bin/pixelplayer|" "$APP_DIR/pixelplayer.desktop"

if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database "$APP_DIR" >/dev/null 2>&1 || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -f -t "$PREFIX/share/icons/hicolor" >/dev/null 2>&1 || true
fi
# Обновляем кэш drun/wofi/rofi, чтобы новый/обновлённый .desktop появился сразу.
rm -f "$HOME/.cache/wofi-drun" "$HOME/.cache/wofi-dmenu" 2>/dev/null || true
rm -f "$HOME"/.cache/rofi3.druncache "$HOME"/.cache/rofi*.druncache 2>/dev/null || true

echo "Установлено в $PREFIX"
echo "Запуск: pixelplayer (или через меню приложений)"
