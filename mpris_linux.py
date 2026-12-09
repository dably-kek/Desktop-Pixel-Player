"""MPRIS2 — системные медиа-контролы Linux (D-Bus).

Аналог SMTC из smtc_win.py: плеер видится десктопному окружению (GNOME/KDE,
виджет «сейчас играет»), принимает медиа-клавиши и команды от playerctl.
Работает и в Wayland, и в X11 — этим занимается само окружение.

Публичный API повторяет SMTC, чтобы main.py не пришлось разветвлять:

    mpris = MPRIS()
    mpris.enable()
    mpris.set_button_callback(cb)   # cb(int): 0 play, 1 pause, 2 toggle,
                                    #          3 stop, 6 next, 7 prev, 8 raise
    mpris.set_metadata(title, artist, album)
    mpris.update_timeline(position_ms, duration_ms)
    mpris.set_status(playing)
    mpris.set_volume(0.0..1.0)
    mpris.close()

Сервис живёт в отдельном потоке со своим asyncio-циклом (dbus-fast);
события наружу отдаются через колбэки, которые main.py заворачивает в
queued-сигналы Qt.
"""

import asyncio
import threading

from dbus_fast import BusType, NameFlag, PropertyAccess, RequestNameReply, Variant
from dbus_fast.aio import MessageBus
from dbus_fast.service import ServiceInterface, dbus_property, method

MPRIS_PATH = "/org/mpris/MediaPlayer2"
PLAYER_IFACE = "org.mpris.MediaPlayer2.Player"
ROOT_IFACE = "org.mpris.MediaPlayer2"
DEFAULT_BUS_NAME = "org.mpris.MediaPlayer2.pixelplayer"

# Коды кнопок — те же, что у SMTC (см. main._on_smtc_button).
BTN_PLAY = 0
BTN_PAUSE = 1
BTN_TOGGLE = 2
BTN_STOP = 3
BTN_NEXT = 6
BTN_PREV = 7
BTN_RAISE = 8


class _RootInterface(ServiceInterface):
    """org.mpris.MediaPlayer2 — сведения о приложении."""

    def __init__(self, owner: "MPRIS"):
        super().__init__(ROOT_IFACE)
        self._owner = owner

    @dbus_property(access=PropertyAccess.READ)
    def Identity(self) -> "s":
        return "Pixel Player"

    @dbus_property(access=PropertyAccess.READ)
    def DesktopEntry(self) -> "s":
        return "pixelplayer"

    @dbus_property(access=PropertyAccess.READ)
    def CanQuit(self) -> "b":
        return False

    @dbus_property(access=PropertyAccess.READ)
    def CanRaise(self) -> "b":
        return True

    @dbus_property(access=PropertyAccess.READ)
    def HasTrackList(self) -> "b":
        return False

    @dbus_property(access=PropertyAccess.READ)
    def SupportedUriSchemes(self) -> "as":
        return []

    @dbus_property(access=PropertyAccess.READ)
    def SupportedMimeTypes(self) -> "as":
        return []

    @method()
    def Raise(self):
        self._owner._fire(BTN_RAISE)

    @method()
    def Quit(self):
        pass


class _PlayerInterface(ServiceInterface):
    """org.mpris.MediaPlayer2.Player — состояние и управление."""

    def __init__(self, owner: "MPRIS"):
        super().__init__(PLAYER_IFACE)
        self._owner = owner

    # ------------------------------------------------------ properties --
    @dbus_property(access=PropertyAccess.READ)
    def PlaybackStatus(self) -> "s":
        return self._owner._status

    @dbus_property(access=PropertyAccess.READ)
    def Metadata(self) -> "a{sv}":
        return self._owner._metadata()

    @dbus_property(access=PropertyAccess.READ)
    def Position(self) -> "x":
        return self._owner._position_us

    @dbus_property(access=PropertyAccess.READ)
    def Rate(self) -> "d":
        return 1.0

    @dbus_property(access=PropertyAccess.READ)
    def MinimumRate(self) -> "d":
        return 1.0

    @dbus_property(access=PropertyAccess.READ)
    def MaximumRate(self) -> "d":
        return 1.0

    @dbus_property(access=PropertyAccess.READWRITE)
    def Volume(self) -> "d":
        return self._owner._volume

    @Volume.setter
    def Volume(self, value: "d"):
        self._owner._from_desktop_volume(float(value))

    @dbus_property(access=PropertyAccess.READ)
    def CanGoNext(self) -> "b":
        return True

    @dbus_property(access=PropertyAccess.READ)
    def CanGoPrevious(self) -> "b":
        return True

    @dbus_property(access=PropertyAccess.READ)
    def CanPlay(self) -> "b":
        return True

    @dbus_property(access=PropertyAccess.READ)
    def CanPause(self) -> "b":
        return True

    @dbus_property(access=PropertyAccess.READ)
    def CanSeek(self) -> "b":
        return False

    @dbus_property(access=PropertyAccess.READ)
    def CanControl(self) -> "b":
        return True

    # --------------------------------------------------------- methods --
    @method()
    def Play(self):
        self._owner._fire(BTN_PLAY)

    @method()
    def Pause(self):
        self._owner._fire(BTN_PAUSE)

    @method()
    def PlayPause(self):
        self._owner._fire(BTN_TOGGLE)

    @method()
    def Stop(self):
        self._owner._fire(BTN_STOP)

    @method()
    def Next(self):
        self._owner._fire(BTN_NEXT)

    @method()
    def Previous(self):
        self._owner._fire(BTN_PREV)

    @method()
    def Seek(self, offset: "x"):
        pass

    @method()
    def SetPosition(self, track_id: "o", position: "x"):
        pass

    @method()
    def OpenUri(self, uri: "s"):
        pass


class MPRIS:
    """MPRIS2-сервис плеера. Всё состояние — обычные поля: getter'ы
    выполняются в D-Bus-потоке, обновления приходят из GUI-потока."""

    def __init__(self, bus_name: str = DEFAULT_BUS_NAME):
        self.bus_name = bus_name
        self._status = "Paused"
        self._title = ""
        self._artist = ""
        self._album = ""
        self._position_us = 0
        self._duration_us = 0
        self._volume = 0.7
        self._track_seq = 0
        self._button_cb = None
        self._volume_cb = None
        self._loop = None
        self._bus = None
        self._root = None
        self._player = None
        self._thread = None
        self._ok = False
        self._ready = threading.Event()

    # ------------------------------------------------------------- API --
    @property
    def enabled(self) -> bool:
        return self._ok

    @property
    def track_id(self) -> str:
        return f"{MPRIS_PATH}/Track/{self._track_seq}"

    def enable(self) -> bool:
        """Поднять сервис на шине. False — если D-Bus недоступен или имя
        уже занято другим экземпляром плеера (второй экземпляр не крадёт
        управление у первого)."""
        if self._thread is not None and self._thread.is_alive():
            return self._ok
        self._ready.clear()
        self._ok = False
        self._thread = threading.Thread(
            target=self._thread_main, name="mpris", daemon=True
        )
        self._thread.start()
        self._ready.wait(5.0)
        return self._ok

    def set_button_callback(self, cb):
        self._button_cb = cb

    def set_volume_callback(self, cb):
        """cb(float 0..1) — громкость поменяли снаружи (виджет/playerctl)."""
        self._volume_cb = cb

    def set_status(self, playing: bool):
        status = "Playing" if playing else "Paused"
        if status != self._status:
            self._status = status
            self._emit({"PlaybackStatus": status})

    def set_metadata(self, title: str, artist: str = "", album: str = ""):
        self._track_seq += 1
        self._title = title or ""
        self._artist = artist or ""
        self._album = album or ""
        self._emit({"Metadata": self._metadata()})

    def update_timeline(self, position_ms: int, duration_ms: int):
        self._position_us = max(0, int(position_ms or 0)) * 1000
        duration_us = max(0, int(duration_ms or 0)) * 1000
        if duration_us != self._duration_us:
            self._duration_us = duration_us
            self._emit({"Metadata": self._metadata()})

    def set_volume(self, value: float):
        value = min(1.0, max(0.0, float(value)))
        if abs(value - self._volume) > 1e-6:
            self._volume = value
            self._emit({"Volume": value})

    def close(self):
        loop = self._loop
        if loop is not None and loop.is_running():
            try:
                asyncio.run_coroutine_threadsafe(self._shutdown(), loop)
            except RuntimeError:
                try:
                    loop.call_soon_threadsafe(loop.stop)
                except RuntimeError:
                    pass
        thread = self._thread
        if thread is not None and thread.is_alive():
            thread.join(timeout=2.0)
        self._thread = None

    async def _shutdown(self):
        """Сначала снимаем объекты с шины, потом закрываем соединение —
        иначе внешние клиенты могут получить ошибку при ответе на запрос."""
        bus = self._bus
        if bus is not None:
            try:
                bus.unexport(MPRIS_PATH, None)
            except Exception:
                pass
            try:
                bus.disconnect()
                await bus.wait_for_disconnect()
            except Exception:
                pass
            self._bus = None
        asyncio.get_running_loop().stop()

    # --------------------------------------------------------- helpers --
    def _fire(self, code: int):
        cb = self._button_cb
        if cb is not None:
            cb(code)

    def _from_desktop_volume(self, value: float):
        cb = self._volume_cb
        if cb is not None:
            cb(min(1.0, max(0.0, value)))

    def _metadata(self) -> dict:
        meta = {
            "mpris:trackid": Variant("o", self.track_id),
            "xesam:title": Variant("s", self._title or "Pixel Player"),
        }
        if self._artist:
            meta["xesam:artist"] = Variant("as", [self._artist])
        if self._album:
            meta["xesam:album"] = Variant("s", self._album)
        if self._duration_us > 0:
            meta["mpris:length"] = Variant("x", int(self._duration_us))
        return meta

    def _emit(self, changed: dict):
        loop, player = self._loop, self._player
        if loop is None or player is None:
            return
        try:
            loop.call_soon_threadsafe(player.emit_properties_changed, changed)
        except RuntimeError:
            pass

    # ------------------------------------------------------- dbus loop --
    def _thread_main(self):
        loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        self._loop = loop
        try:
            loop.run_until_complete(self._serve())
            if self._bus is not None:
                loop.run_forever()
        except Exception:
            self._ok = False
        finally:
            bus = self._bus
            self._bus = None
            if bus is not None:
                try:
                    bus.disconnect()
                    loop.run_until_complete(bus.wait_for_disconnect())
                except Exception:
                    pass
            self._loop = None
            self._player = None
            self._root = None
            loop.close()

    async def _serve(self):
        try:
            bus = await MessageBus(bus_type=BusType.SESSION).connect()
        except Exception:
            self._ok = False
            self._ready.set()
            return
        root = _RootInterface(self)
        player = _PlayerInterface(self)
        bus.export(MPRIS_PATH, root)
        bus.export(MPRIS_PATH, player)
        try:
            reply = await bus.request_name(self.bus_name, NameFlag.DO_NOT_QUEUE)
        except Exception:
            reply = None
        if reply not in (RequestNameReply.PRIMARY_OWNER, RequestNameReply.ALREADY_OWNER):
            try:
                bus.disconnect()
                await bus.wait_for_disconnect()
            except Exception:
                pass
            self._ok = False
            self._ready.set()
            return
        self._root = root
        self._player = player
        self._bus = bus
        self._ok = True
        self._ready.set()
