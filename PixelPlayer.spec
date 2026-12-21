# -*- mode: python ; coding: utf-8 -*-

import sys

# На Linux PyInstaller не использует .ico; имя бинарника делаем
# в нижнем регистре, чтобы совпадало с .desktop/Exec и WM_CLASS.
IS_WIN = sys.platform == "win32"
APP_NAME = "PixelPlayer" if IS_WIN else "pixelplayer"
APP_ICON = ["assets/pixel_player.ico"] if IS_WIN else None

a = Analysis(
    ['main.py'],
    pathex=[],
    binaries=[],
    datas=[],
    hiddenimports=[],
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=[],
    noarchive=False,
    optimize=0,
)
pyz = PYZ(a.pure)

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
    upx=True,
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
