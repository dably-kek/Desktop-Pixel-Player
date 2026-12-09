"""Интеграционные тесты MPRIS2-сервиса (только Linux, нужен D-Bus).

Запуск: python -m unittest discover -s tests -v
"""

import asyncio
import sys
import unittest

try:
    from dbus_fast import BusType, Variant
    from dbus_fast.aio import MessageBus
    HAVE_DBUS_FAST = True
except Exception:  # pragma: no cover - dbus-fast ставится только на Linux
    HAVE_DBUS_FAST = False

BUS_NAME = "org.mpris.MediaPlayer2.pixelplayertest"
PATH = "/org/mpris/MediaPlayer2"
PLAYER_IFACE = "org.mpris.MediaPlayer2.Player"
ROOT_IFACE = "org.mpris.MediaPlayer2"
PROPS_IFACE = "org.freedesktop.DBus.Properties"


def _session_bus_available():
    """Есть ли доступный сессионный D-Bus (в CI/headless может не быть)."""
    if not HAVE_DBUS_FAST:
        return False

    async def check():
        try:
            bus = await MessageBus(bus_type=BusType.SESSION).connect()
        except Exception:
            return False
        bus.disconnect()
        try:
            await bus.wait_for_disconnect()
        except Exception:
            pass
        return True

    return asyncio.run(check())


class _Client:
    """Короткоживущий D-Bus-клиент для проверки сервиса."""

    def __init__(self, bus):
        self.bus = bus
        self.props = None
        self.player = None
        self.root = None

    @classmethod
    async def open(cls):
        bus = await MessageBus(bus_type=BusType.SESSION).connect()
        self = cls(bus)
        intro = await bus.introspect(BUS_NAME, PATH)
        obj = bus.get_proxy_object(BUS_NAME, PATH, intro)
        self.props = obj.get_interface(PROPS_IFACE)
        self.player = obj.get_interface(PLAYER_IFACE)
        self.root = obj.get_interface(ROOT_IFACE)
        return self

    async def player_props(self):
        return await self.props.call_get_all(PLAYER_IFACE)

    async def root_props(self):
        return await self.props.call_get_all(ROOT_IFACE)

    async def close(self):
        self.bus.disconnect()
        try:
            await self.bus.wait_for_disconnect()
        except Exception:
            pass


@unittest.skipUnless(sys.platform.startswith("linux"), "MPRIS только на Linux")
@unittest.skipUnless(HAVE_DBUS_FAST, "не установлен dbus-fast")
class MprisLinuxTest(unittest.TestCase):
    def setUp(self):
        if not _session_bus_available():
            self.skipTest("нет сессионного D-Bus")
        from mpris_linux import MPRIS

        self.mpris = MPRIS(bus_name=BUS_NAME)
        self.assertTrue(self.mpris.enable(), "MPRIS не смог занять имя на шине")

    def tearDown(self):
        self.mpris.close()

    def _run(self, coro):
        return asyncio.run(coro)

    def test_exposes_identity_and_player_properties(self):
        self.mpris.set_metadata("Song", "Artist", "Album")
        self.mpris.update_timeline(5000, 180000)
        self.mpris.set_status(True)

        async def scenario():
            client = await _Client.open()
            try:
                root = await client.root_props()
                player = await client.player_props()
                return root, player
            finally:
                await client.close()

        root, player = self._run(scenario())
        self.assertEqual(root["Identity"].value, "Pixel Player")
        self.assertEqual(root["DesktopEntry"].value, "pixelplayer")
        self.assertTrue(root["CanRaise"].value)
        self.assertFalse(root["CanQuit"].value)

        self.assertEqual(player["PlaybackStatus"].value, "Playing")
        self.assertTrue(player["CanPlay"].value)
        self.assertTrue(player["CanPause"].value)
        self.assertTrue(player["CanGoNext"].value)
        self.assertTrue(player["CanGoPrevious"].value)
        self.assertFalse(player["CanSeek"].value)
        self.assertEqual(player["Position"].value, 5000000)

        meta = player["Metadata"].value
        self.assertEqual(meta["xesam:title"].value, "Song")
        self.assertEqual(meta["xesam:artist"].value, ["Artist"])
        self.assertEqual(meta["xesam:album"].value, "Album")
        self.assertEqual(meta["mpris:length"].value, 180000000)
        self.assertTrue(meta["mpris:trackid"].value.startswith(PATH + "/Track/"))

    def test_track_id_changes_between_tracks(self):
        self.mpris.set_metadata("One", "Artist")
        first = self.mpris.track_id
        self.mpris.set_metadata("Two", "Artist")
        self.assertNotEqual(first, self.mpris.track_id)

    def test_player_methods_invoke_button_callback(self):
        codes = []
        self.mpris.set_button_callback(codes.append)

        async def scenario():
            client = await _Client.open()
            try:
                await client.player.call_play_pause()
                await client.player.call_next()
                await client.player.call_previous()
                await client.player.call_play()
                await client.player.call_pause()
                await client.player.call_stop()
                await client.root.call_raise()
            finally:
                await client.close()

        self._run(scenario())
        self.assertEqual(codes, [2, 6, 7, 0, 1, 3, 8])

    def test_volume_round_trip_and_callback(self):
        volumes = []
        self.mpris.set_volume_callback(volumes.append)
        self.mpris.set_volume(0.4)

        async def scenario():
            client = await _Client.open()
            try:
                props = await client.player_props()
                current = props["Volume"].value
                await client.props.call_set(
                    PLAYER_IFACE, "Volume", Variant("d", 0.25)
                )
                return current
            finally:
                await client.close()

        current = self._run(scenario())
        self.assertAlmostEqual(current, 0.4)
        self.assertEqual(len(volumes), 1)
        self.assertAlmostEqual(volumes[0], 0.25)

    def test_second_instance_does_not_steal_name(self):
        from mpris_linux import MPRIS

        other = MPRIS(bus_name=BUS_NAME)
        try:
            self.assertFalse(other.enable())
        finally:
            other.close()


if __name__ == "__main__":
    unittest.main()
