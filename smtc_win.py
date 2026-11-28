# -*- coding: utf-8 -*-
"""SMTC (System Media Transport Controls) для десктопного Qt-приложения.

Чистый ctypes+WinRT: фабрика Windows.Media.SystemMediaTransportControls ->
ISystemMediaTransportControlsInterop {DDB0472D-C911-4A1F-86D9-DC3D71A95F5A} ->
GetForWindow(hwnd) -> ISystemMediaTransportControls. Медийные клавиши
(Play/Pause/Next/Previous) приходят через ButtonPressed -> Qt сигнал.

Раскладка vtable берётся из метаданных UniversalApiContract.winmd
(декларационный порядок методов = порядок слотов после IInspectable).
"""
import ctypes
import os
import struct
import sys
import time
from ctypes import (POINTER, Structure, WINFUNCTYPE, byref, c_bool, c_int32,
                    c_int64, c_long, c_size_t, c_uint, c_uint32, c_void_p)

# --- отладочная трассировка (включается env SMTC_TRACE=1) ---
_TRACE_PATH = os.path.join(
    os.environ.get("TEMP", r"C:\Temp"), "opencode", "smtc_trace.log")


def _trace(msg):
    if not os.environ.get("SMTC_TRACE"):
        return
    try:
        with open(_TRACE_PATH, "a", encoding="utf-8") as f:
            f.write(f"{time.time():.3f} pid={os.getpid()} tid={ctypes.windll.kernel32.GetCurrentThreadId()} {msg}\n")
    except Exception:
        pass


# ---------------------------------------------------------------- GUID ----

class _GUID(Structure):
    _fields_ = [("Data1", c_uint32), ("Data2", ctypes.c_uint16),
                ("Data3", ctypes.c_uint16), ("Data4", ctypes.c_ubyte * 8)]


def _guid(canon: str) -> _GUID:
    """{'XXXXXXXX-XXXX-...'} -> структура _GUID."""
    p = canon.strip("{}").split("-")
    d4 = (tuple(int(p[3][i:i + 2], 16) for i in range(0, len(p[3]), 2))
          + tuple(int(p[4][i:i + 2], 16) for i in range(0, len(p[4]), 2)))
    return _GUID(int(p[0], 16), int(p[1], 16), int(p[2], 16), (ctypes.c_ubyte * 8)(*d4))


G_IUNKNOWN = _guid("00000000-0000-0000-C000-000000000046")
G_IACTFACTORY = _guid("00000035-0000-0000-C000-000000000046")
G_INTEROP = _guid("DDB0472D-C911-4A1F-86D9-DC3D71A95F5A")
G_SMTC = _guid("99FA3FF4-1742-42A6-902E-087D41F965EC")
G_SMTC2 = _guid("EA98D2F6-7F3C-4AF2-A586-72889808EFB1")

# ------------------------------------------------------------- WinRT ----

_ole32 = ctypes.WinDLL("ole32")
_combase = ctypes.WinDLL("combase")

_WindowsCreateString = _combase.WindowsCreateString
_WindowsCreateString.argtypes = [ctypes.c_wchar_p, c_uint32, POINTER(c_void_p)]
_WindowsDeleteString = _combase.WindowsDeleteString
_WindowsDeleteString.argtypes = [c_void_p]
_WindowsGetStringRawBuffer = _combase.WindowsGetStringRawBuffer
_WindowsGetStringRawBuffer.argtypes = [c_void_p, POINTER(c_uint32)]
_WindowsGetStringRawBuffer.restype = ctypes.c_wchar_p
_RoGetActivationFactory = _combase.RoGetActivationFactory
_RoGetActivationFactory.argtypes = [c_void_p, POINTER(_GUID), POINTER(c_void_p)]

_roinit_done = []


def _ro_init():
    """RoInitialize (однократно, по умолчанию STA — совместимо с GUI-потоком)."""
    if _roinit_done:
        return
    rc = _combase.RoInitialize(0)  # RO_INIT_SINGLETHREADED
    # S_OK / S_FALSE / RPC_E_CHANGED_MODE — всё ок, продолжаем
    _roinit_done.append(rc)


def _hstring(s: str) -> c_void_p:
    h = c_void_p()
    if _WindowsCreateString(s, len(s), byref(h)) != 0:
        raise OSError("WindowsCreateString failed")
    return h


_FuncType = WINFUNCTYPE(c_long, c_void_p)
_QiType = WINFUNCTYPE(c_long, c_void_p, POINTER(_GUID), POINTER(c_void_p))


def _slots(ptr: int, count: int):
    """Слоты vtable COM-объекта."""
    vt = c_void_p.from_address(ptr).value
    return [c_void_p.from_address(vt + 8 * i).value for i in range(count)]


def _qi(obj: c_void_p, iid: _GUID) -> c_void_p:
    """QueryInterface(obj, iid)."""
    out = c_void_p()
    fn = _QiType(_slots(obj.value, 1)[0])
    rc = fn(obj, byref(iid), byref(out))
    if rc != 0 or not out.value:
        return c_void_p()
    return out


# --------------------------------------------------- слоты интерфейсов ---
# ISystemMediaTransportControls (после 6 слотов IInspectable):
#  6 get_PlaybackStatus, 7 put_PlaybackStatus, 8 get_DisplayUpdater,
#  9 get_SoundLevel, 10 get_IsEnabled, 11 put_IsEnabled,
#  12/13 IsPlay, 14/15 IsStop, 16/17 IsPause, 18/19 IsRecord,
#  20/21 IsFastForward, 22/23 IsRewind, 24/25 IsPrevious, 26/27 IsNext,
#  28/29 IsChannelUp, 30/31 IsChannelDown,
#  32 add_ButtonPressed, 33 remove_ButtonPressed,
#  34 add_PropertyChanged, 35 remove_PropertyChanged
I_GET_PLAYBACK_STATUS = 6
I_PUT_PLAYBACK_STATUS = 7
I_GET_DISPLAY_UPDATER = 8
I_PUT_IS_ENABLED = 11
I_PUT_IS_PLAY = 13
I_PUT_IS_PAUSE = 17
I_PUT_IS_PREVIOUS = 25
I_PUT_IS_NEXT = 27
I_ADD_BUTTON_PRESSED = 32

# ISystemMediaTransportControls2: 6..15 (+ UpdateTimelineProperties = 12)
I2_ADD_PLAYBACK_POS = 13  # add_PlaybackPositionChangeRequested
I2_UPDATE_TIMELINE = 12

# ISystemMediaTransportControlsDisplayUpdater:
#  6 get_Type, 7 put_Type, 8 get_AppMediaId, 9 put_AppMediaId,
#  10 get_Thumbnail, 11 put_Thumbnail, 12 get_MusicProperties,
#  13 get_VideoProperties, 14 get_ImageProperties, 15 CopyFromFileAsync,
#  16 ClearAll, 17 Update
DU_PUT_TYPE = 7
DU_GET_MUSIC = 12
DU_CLEAR_ALL = 16
DU_UPDATE = 17

# MusicDisplayProperties (получаем из get_MusicProperties):
#  6 get_Title, 7 put_Title, 8 get_AlbumArtist, 9 put_AlbumArtist,
#  10 get_Artist, 11 put_Artist, 12 get_AlbumTitle, 13 put_AlbumTitle,
#  14 get_TrackNumber, 15 put_TrackNumber, 16 get_Genres,
#  17 get_AlbumTrackCount, 18 put_AlbumTrackCount
MUS_PUT_TITLE = 7
MUS_PUT_ALBUM_ARTIST = 9
MUS_PUT_ARTIST = 11
MUS_PUT_ALBUM_TITLE = 13

# ISystemMediaTransportControlsButtonPressedEventArgs: 6 get_Button
ARGS_GET_BUTTON = 6

# ISystemMediaTransportControlsTimelineProperties:
#  6/7 StartTime, 8/9 EndTime, 10/11 MinSeekTime, 12/13 MaxSeekTime,
#  14/15 Position
TP_PUT_START = 7
TP_PUT_END = 9
TP_PUT_MIN_SEEK = 11
TP_PUT_MAX_SEEK = 13
TP_PUT_POSITION = 15

# IActivationFactory: slot 6 = ActivateInstance
IAF_ACTIVATE = 6

# --- MediaPlaybackType: Unknown=0, Music=1, Video=2, Image=3
MEDIA_TYPE_MUSIC = 1
# --- MediaPlaybackStatus: Closed=0, Changing=1, Stopped=2, Playing=3,
#     Paused=4
STATUS_STOPPED = 2
STATUS_PLAYING = 3
STATUS_PAUSED = 4
# --- SystemMediaTransportControlsButton: Play=0, Pause=1, Stop=2,
#     Record=3, FastForward=4, Rewind=5, Next=6, Previous=7, ...
BUTTON_PLAY = 0
BUTTON_PAUSE = 1
BUTTON_NEXT = 6
BUTTON_PREVIOUS = 7

_S_OK = 0


class SMTCError(Exception):
    pass


# -------------------------------------------------------- COM-callback ----

def _make_button_handler():
    """COM-объект ITypedEventHandler<SMTC*, SMTCButtonPressedEventArgs*>.

    ВАЖНО: WinRT-делегаты наследуются от IUnknown (НЕ IInspectable), поэтому
    Invoke живёт на слоте 3: [QI, AddRef, Release, Invoke]. Если дать
    IInspectable-раскладку, система вызовет наш слот 3 как Invoke и мы
    затрём первые 4 байта vptr системного объекта-отправителя -> AV.
    QI строгий: только IUnknown / pinterface / IAgileObject.
    """
    holder = {"cb": None}

    ACCEPT = {
        "00000000-0000-0000-C000-000000000046": "IUnknown",
        "0557E996-7B23-5BAE-AA81-EA0D671143A4": "handler",
        "94EA2B94-E9CC-49E0-C0FF-EE64CA8F5B90": "IAgileObject",
    }

    def _canon(g):
        blob = struct.pack("<IHH", g.Data1, g.Data2, g.Data3) + bytes(g.Data4)
        d1, d2, d3 = struct.unpack("<IHH", blob[:8])
        return (f"{d1:08X}-{d2:04X}-{d3:04X}-"
                f"{blob[8:10].hex().upper()}-{blob[10:16].hex().upper()}")

    def qi(this, riid, out):
        key = _canon(riid[0])
        if key in ACCEPT:
            out[0] = this
            _trace(f"QI ok   {key} ({ACCEPT[key]}) this={this:#x}")
            return _S_OK
        _trace(f"QI no   {key} this={this:#x}")
        return 0x80004002  # E_NOINTERFACE

    def addref(this):
        _trace(f"AddRef this={this:#x}")
        return 2

    def release(this):
        _trace(f"Release this={this:#x}")
        return 1

    def invoke(this, sender, args):
        _trace(f"invoke enter this={this:#x} sender={sender:#x} args={args:#x}")
        try:
            btn = c_int32(-1)
            fn = WINFUNCTYPE(c_long, c_void_p, POINTER(c_int32))(_slots(args, ARGS_GET_BUTTON + 1)[ARGS_GET_BUTTON])
            rc = fn(args, byref(btn))
            _trace(f"invoke get_Button rc={rc:#x} btn={btn.value}")
            if rc == _S_OK:
                cb = holder.get("cb")
                if cb:
                    cb(btn.value)
                    _trace(f"invoke cb delivered btn={btn.value}")
        except Exception as e:
            _trace(f"invoke EXC {e!r}")
        _trace("invoke exit")
        return _S_OK

    # IUnknown-раскладка делегата: Invoke на слоте 3
    vtbl = [
        WINFUNCTYPE(c_long, c_void_p, POINTER(_GUID), POINTER(c_void_p))(qi),
        _FuncType(addref),
        _FuncType(release),
        WINFUNCTYPE(c_long, c_void_p, c_void_p, c_void_p)(invoke),
    ]
    arr = (c_void_p * 4)(*[ctypes.cast(fn, c_void_p).value for fn in vtbl])

    class _Handler(Structure):
        _fields_ = [("lpVtbl", c_void_p)]

    iface = _Handler()
    iface.lpVtbl = ctypes.cast(arr, c_void_p)
    holder["keepalive"] = (arr, iface, vtbl)
    return ctypes.addressof(iface), holder


class SMTC:
    """Обёртка SystemMediaTransportControls для десктопного окна."""

    def __init__(self, hwnd: int):
        _ro_init()
        h = _hstring("Windows.Media.SystemMediaTransportControls")
        factory = c_void_p()
        rc = _RoGetActivationFactory(h, byref(G_IACTFACTORY), byref(factory))
        _WindowsDeleteString(h)
        if rc != 0 or not factory.value:
            raise SMTCError(f"RoGetActivationFactory: 0x{rc & 0xFFFFFFFF:08X}")

        interop = _qi(factory, G_INTEROP)
        if not interop.value:
            raise SMTCError("фабрика не реализует ISystemMediaTransportControlsInterop")

        slots = _slots(interop.value, 7)
        gfw = WINFUNCTYPE(c_long, c_void_p, c_size_t, POINTER(_GUID), POINTER(c_void_p))(slots[6])
        self._ptr = c_void_p()
        rc = gfw(interop, hwnd, byref(G_SMTC), byref(self._ptr))
        if rc != 0 or not self._ptr.value:
            raise SMTCError(f"GetForWindow: 0x{rc & 0xFFFFFFFF:08X}")

        self._slots = _slots(self._ptr.value, 36)
        self._enabled = False
        self._du = c_void_p()
        self._mp = c_void_p()
        self._props = c_void_p()
        self._handler = None

    # ---------------------------------------------------------- events ---
    def set_button_callback(self, cb):
        """cb(int button) — вызывается при нажатии медиа-клавиш."""
        if not self._enabled:
            self.enable()
        if self._handler is None:
            com_ptr, holder = _make_button_handler()
            holder["cb"] = lambda btn: cb(btn)
            self._handler = (com_ptr, holder)
            token = c_int64(0)          # EventRegistrationToken { int64 }
            add = WINFUNCTYPE(c_long, c_void_p, c_void_p, POINTER(c_int64))(self._slots[I_ADD_BUTTON_PRESSED])
            rc = add(self._ptr, com_ptr, byref(token))
            _trace(f"add_ButtonPressed rc={rc & 0xFFFFFFFF:#x} token={token.value} handler={com_ptr:#x}")
            if rc != 0:
                raise SMTCError(f"add_ButtonPressed: 0x{rc & 0xFFFFFFFF:08X}")

    # ----------------------------------------------------------- state ---
    def enable(self):
        put = WINFUNCTYPE(c_long, c_void_p, c_bool)(self._slots[I_PUT_IS_ENABLED])
        if put(self._ptr, True) != _S_OK:
            raise SMTCError("put_IsEnabled(True)")
        for slot in (I_PUT_IS_PLAY, I_PUT_IS_PAUSE, I_PUT_IS_NEXT, I_PUT_IS_PREVIOUS):
            fn = WINFUNCTYPE(c_long, c_void_p, c_bool)(self._slots[slot])
            fn(self._ptr, True)
        self._enabled = True

    def set_status(self, playing: bool):
        fn = WINFUNCTYPE(c_long, c_void_p, c_int32)(self._slots[I_PUT_PLAYBACK_STATUS])
        fn(self._ptr, STATUS_PLAYING if playing else STATUS_PAUSED)

    def set_stopped(self):
        fn = WINFUNCTYPE(c_long, c_void_p, c_int32)(self._slots[I_PUT_PLAYBACK_STATUS])
        fn(self._ptr, STATUS_STOPPED)

    # ------------------------------------------------------- metadata ----
    def _updater(self) -> c_void_p:
        if not self._du.value:
            get = WINFUNCTYPE(c_long, c_void_p, POINTER(c_void_p))(self._slots[I_GET_DISPLAY_UPDATER])
            if get(self._ptr, byref(self._du)) != _S_OK:
                raise SMTCError("get_DisplayUpdater")
        return self._du

    def clear_metadata(self):
        du = self._updater()
        fn = _FuncType(_slots(du.value, DU_CLEAR_ALL + 1)[DU_CLEAR_ALL])
        fn(du)

    def set_metadata(self, title: str, artist: str = "", album: str = ""):
        du = self._updater()
        vt = _slots(du.value, DU_UPDATE + 1)
        put_type = WINFUNCTYPE(c_long, c_void_p, c_int32)(vt[DU_PUT_TYPE])
        put_type(du, MEDIA_TYPE_MUSIC)

        if not self._mp.value:
            get_mus = WINFUNCTYPE(c_long, c_void_p, POINTER(c_void_p))(vt[DU_GET_MUSIC])
            if get_mus(du, byref(self._mp)) != _S_OK or not self._mp.value:
                return
        mvt = _slots(self._mp.value, MUS_PUT_ALBUM_TITLE + 1)

        def _put_hstring(slot, value):
            fn = WINFUNCTYPE(c_long, c_void_p, c_void_p)(mvt[slot])
            hs = _hstring(value)
            fn(self._mp, hs)
            _WindowsDeleteString(hs)

        try:
            _put_hstring(MUS_PUT_TITLE, title)
            _put_hstring(MUS_PUT_ARTIST, artist)
            if album:
                # AlbumTitle из позднего контракта — может не быть в vtable
                _put_hstring(MUS_PUT_ALBUM_TITLE, album)
        except OSError:
            pass

        upd = _FuncType(vt[DU_UPDATE])
        upd(du)

    # -------------------------------------------------------- timeline ---
    def _timeline_props(self) -> c_void_p:
        if self._props.value:
            return self._props
        h = _hstring("Windows.Media.SystemMediaTransportControlsTimelineProperties")
        factory = c_void_p()
        rc = _RoGetActivationFactory(h, byref(G_IACTFACTORY), byref(factory))
        _WindowsDeleteString(h)
        if rc != 0 or not factory.value:
            return c_void_p()
        act = WINFUNCTYPE(c_long, c_void_p, POINTER(c_void_p))(_slots(factory.value, 7)[IAF_ACTIVATE])
        props = c_void_p()
        if act(factory, byref(props)) != _S_OK or not props.value:
            return c_void_p()
        self._props = _qi(props, _guid("00000000-0000-0000-C000-000000000046")) or props
        return self._props

    def update_timeline(self, position_ms: int, duration_ms: int):
        """Позиция/длина трека для системной перемотки."""
        if duration_ms <= 0:
            return
        props = self._timeline_props()
        if not props.value:
            return
        pvt = _slots(props.value, TP_PUT_POSITION + 1)

        def _ts(slot, ms):
            fn = WINFUNCTYPE(c_long, c_void_p, c_int64)(pvt[slot])
            fn(props, int(ms * 10_000))  # 100 нс

        _ts(TP_PUT_START, 0)
        _ts(TP_PUT_MIN_SEEK, 0)
        _ts(TP_PUT_END, duration_ms)
        _ts(TP_PUT_MAX_SEEK, duration_ms)
        _ts(TP_PUT_POSITION, max(0, min(position_ms, duration_ms)))

        smtc2 = _qi(self._ptr, G_SMTC2)
        if smtc2.value:
            upd = WINFUNCTYPE(c_long, c_void_p, c_void_p)(
                _slots(smtc2.value, I2_UPDATE_TIMELINE + 1)[I2_UPDATE_TIMELINE])
            upd(smtc2, props)

    def close(self):
        try:
            if self._enabled:
                fn = WINFUNCTYPE(c_long, c_void_p, c_bool)(self._slots[I_PUT_IS_ENABLED])
                fn(self._ptr, False)
            if self._du.value:
                fn = _FuncType(_slots(self._du.value, DU_CLEAR_ALL + 1)[DU_CLEAR_ALL])
                fn(self._du)
            self.set_stopped()
        except Exception:
            pass
        self._enabled = False


def is_available() -> bool:
    return sys.platform == "win32"
