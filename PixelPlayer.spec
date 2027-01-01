# -*- mode: python ; coding: utf-8 -*-

import os
import sys

# На Linux PyInstaller не использует .ico; имя бинарника делаем
# в нижнем регистре, чтобы совпадало с .desktop/Exec и WM_CLASS.
IS_WIN = sys.platform == "win32"
APP_NAME = "PixelPlayer" if IS_WIN else "pixelplayer"
APP_ICON = ["assets/pixel_player.ico"] if IS_WIN else None

# Опциональное Rust-расширение для SoundCloud (pixel_core). Если оно
# установлено в окружении сборки, явно добавляем в hiddenimports, чтобы
# PyInstaller гарантированно собрал его (импорт в sc_client.py обёрнут в
# try/except, поэтому авто-детект может пропустить).
try:
    import pixel_core as _pixel_core  # noqa: F401

    HAS_PIXEL_CORE = True
except Exception:
    HAS_PIXEL_CORE = False

# Режим сборки:
#   PP_MODE=onefile (по умолчанию) — один исполняемый файл (как раньше);
#   PP_MODE=onedir                 — папка с бинарником (быстрее холодный
#                                    старт: не нужно распаковывать ~200 МБ
#                                    в %TEMP%/tmp при каждом запуске).
MODE = os.environ.get("PP_MODE", "onefile").strip().lower()

# UPX-сжатие отключено по умолчанию: на CI-раннерах UPX часто отсутствует,
# а выигрыш в размере нестабилен. Для локальной сборки можно включить:
#   PP_UPX=1 python -m PyInstaller PixelPlayer.spec --noconfirm
USE_UPX = os.environ.get("PP_UPX", "0").strip() == "1"

# Неиспользуемые модули стандартной библиотеки. Приложение — GUI-плеер,
# тесты/tkinter/pydoc в рантайме не нужны.
EXCLUDES = ["tkinter", "unittest", "test", "pydoc", "pydoc_data"]

# Фрагменты путей файлов внутри бандла, которые можно безопасно выкинуть.
# Пути нормализуются к '/' и нижнему регистру. Список кроссплатформенный:
# Linux-специфичные фрагменты на Windows просто ничего не матчат.
#
# ВАЖНО: Qt6Quick/Qt6Qml НЕЛЬЗЯ вырезать — в Qt 6.12 они являются жёсткой
# зависимостью плагина мультимедиа (libffmpegmediaplugin.so / .dll),
# без них перестаёт работать звук.
# Имена плагинов — без каталога и префикса "lib", чтобы совпадало
# и Linux 'libqgtk3.so', и Windows 'qgtk3.dll'.
DROP_FRAGMENTS = [
    # --- GTK3 native theme/dialogs: тащит GTK/gdk/glycin/libxml2/ICU78.
    #     После удаления остаются встроенные диалоги Qt (выбор файлов работает).
    "qgtk3",
    "libgtk-3", "libgdk-3", "libgdk_pixbuf", "libglycin",
    "libxml2",
    "icudata.so.78", "libicuuc.so.78", "libicui18n.so.78",
    # --- виртуальная клавиатура (десктопу нужна обычная) ---
    "qtvirtualkeyboardplugin",
    "qt6virtualkeyboard",
    # --- PDF image plugin + Qt6Pdf (обложки — jpg/png/webp) ---
    "qpdf",
    "qt6pdf",
    # --- встраиваемые/kiosk-платформы (десктопу нужны xcb + wayland) ---
    "qeglfs",
    "qlinuxfb",
    "qminimalegl",
    "qvkkhrdisplay",
    "qvnc",
    "egldeviceintegrations",
    # --- embedded-ввод (evdev/тач) ---
    "qevdev",
    "qtuiotouch",
    # --- сетевые менеджеры (сеть приложения — urllib, не Qt) ---
    "qconnman",
    "qnetworkmanager",
    # --- редкие Wayland-шеллы и серверы графики ---
    "fullscreen-shell",
    "ivi-shell",
    "qt-shell",
    "wl-shell",
    "dmabuf-server",
    "drm-egl",
    "vulkan-server",
]


def _is_dropped(dest):
    d = (dest or "").replace("\\", "/").lower()
    return any(frag in d for frag in DROP_FRAGMENTS)


hiddenimports = ["pixel_core"] if HAS_PIXEL_CORE else []
if HAS_PIXEL_CORE:
    print("[spec] pixel_core detected: will be bundled")
else:
    print("[spec] pixel_core not found: building with Python fallback only")

# Шрифты: Material Symbols Rounded (иконки) и Roboto Slab (UI/кириллица).
# Упаковываются в бандл, чтобы работали без системных шрифтов.
FONT_DATAS = [
    ('assets/fonts/MaterialSymbolsRounded-Regular.ttf', 'assets/fonts'),
    ('assets/fonts/MaterialSymbolsRounded_Filled-Regular.ttf', 'assets/fonts'),
    ('assets/fonts/LICENSE.txt', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-Thin.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-ExtraLight.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-Light.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-Regular.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-Medium.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-SemiBold.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-Bold.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-ExtraBold.ttf', 'assets/fonts'),
    ('assets/fonts/RobotoSlab-Black.ttf', 'assets/fonts'),
    ('assets/fonts/LICENSE.RobotoSlab.txt', 'assets/fonts'),
]

a = Analysis(
    ['main.py'],
    pathex=[],
    binaries=[],
    datas=FONT_DATAS,
    hiddenimports=hiddenimports,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=EXCLUDES,
    noarchive=False,
    optimize=2,
)

# Пост-фильтр собранных бинарников и данных: PyInstaller уже нашёл всё
# через зависимости, здесь мы убираем только то, что приложению не нужно.
_before_b, _before_d = len(a.binaries), len(a.datas)
a.binaries = [t for t in a.binaries if not _is_dropped(t[0])]
a.datas = [t for t in a.datas if not _is_dropped(t[0])]
print(f"[spec] binaries {_before_b} -> {len(a.binaries)}, "
      f"datas {_before_d} -> {len(a.datas)}, mode={MODE}")

pyz = PYZ(a.pure)

if MODE == "onedir":
    exe = EXE(
        pyz,
        a.scripts,
        [],
        exclude_binaries=True,
        name=APP_NAME,
        debug=False,
        bootloader_ignore_signals=False,
        strip=False,
        upx=USE_UPX,
        console=False,
        disable_windowed_traceback=False,
        argv_emulation=False,
        target_arch=None,
        codesign_identity=None,
        entitlements_file=None,
        icon=APP_ICON,
    )
    coll = COLLECT(
        exe,
        a.binaries,
        a.datas,
        strip=False,
        upx=USE_UPX,
        upx_exclude=[],
        name=APP_NAME,
    )
else:
    exe = EXE(
        pyz,
        a.scripts,
        a.binaries,
        a.datas,
        [],
        name=APP_NAME,
        debug=False,
        bootloader_ignore_signals=False,
        strip=False,
        upx=USE_UPX,
        upx_exclude=[],
        runtime_tmpdir=None,
        console=False,
        disable_windowed_traceback=False,
        argv_emulation=False,
        target_arch=None,
        codesign_identity=None,
        entitlements_file=None,
        icon=APP_ICON,
    )
