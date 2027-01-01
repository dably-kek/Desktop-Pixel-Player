"""Контракты производительности списка:

- поиск НЕ пересоздаёт элементы: строки скрываются (setRowHidden),
  все QListWidgetItem остаются на месте (row == индекс библиотеки);
- обложки декодируются лениво для видимых строк, а не все при старте;
- размер обложек применяется с дебаунсом;
- аудио-бэкенд создаётся отложенно (после первого кадра);
- timeline в системные медиа-контролы уходит не чаще ~1 Гц;
- настройка remember реально гейтит сохранение громкости.

Запуск: python -m unittest discover -s tests -v
"""

import json
import os
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PySide6.QtWidgets import QApplication
from PySide6.QtGui import QCloseEvent, QPixmap
from PySide6.QtCore import Qt

import main as m
from settings import SettingsStore

LIBRARY = [
    {"id": "0", "file": "/tmp/none0.mp3", "title": "Alpha One",
     "artist": "Foo", "cover": None, "duration": 1000},
    {"id": "1", "file": "/tmp/none1.mp3", "title": "Beta Two",
     "artist": "Bar", "cover": None, "duration": 2000},
    {"id": "2", "file": "/tmp/none2.mp3", "title": "Газява speed",
     "artist": "Исполнитель", "cover": None, "duration": 3000},
    {"id": "3", "file": "/tmp/none3.mp3", "title": "Gamma Three",
     "artist": "Baz", "cover": None, "duration": 4000},
    {"id": "4", "file": "/tmp/none4.mp3", "title": "Delta Four",
     "artist": "Qux", "cover": None, "duration": 5000},
]


def visible_titles(win):
    lw = win.side_panel.listw
    out = []
    for i in range(lw.count()):
        if not lw.isRowHidden(i):
            out.append(lw.item(i).text().splitlines()[0].strip())
    return out


class _NoopSignal:
    def connect(self, *a, **k):
        pass


class ListPerfTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def setUp(self):
        self._old_home = os.environ.get("HOME")
        self.home = tempfile.mkdtemp(prefix="pp-perf-")
        os.environ["HOME"] = self.home
        base = Path(self.home) / ".music_player"
        (base / "covers").mkdir(parents=True)
        (base / "music").mkdir(parents=True)
        (base / "library.json").write_text(
            json.dumps(LIBRARY, ensure_ascii=False), encoding="utf-8")
        self.win = m.MainWindow()

    def tearDown(self):
        try:
            self.win.close()
            self.win.deleteLater()
            self.app.processEvents()
        finally:
            if self._old_home is None:
                os.environ.pop("HOME", None)
            else:
                os.environ["HOME"] = self._old_home

    # ---------------- фильтр без перестройки ----------------
    def test_filter_hides_rows_but_keeps_all_items(self):
        lw = self.win.side_panel.listw
        self.assertEqual(lw.count(), 5)

        self.win._filter = "газ"
        self.win._apply_library_filter()

        # элементы не уничтожаются — их по-прежнему 5
        self.assertEqual(lw.count(), 5)
        self.assertEqual(visible_titles(self.win), ["Газява speed"])
        hidden = [i for i in range(5) if lw.isRowHidden(i)]
        self.assertEqual(hidden, [0, 1, 3, 4])

    def test_search_box_uses_fast_filter_path(self):
        lw = self.win.side_panel.listw
        self.win.side_panel.search_edit.setText("alpha")
        self.assertEqual(lw.count(), 5)
        self.assertEqual(visible_titles(self.win), ["Alpha One"])

    def test_row_equals_library_index(self):
        self.assertEqual(self.win._row_to_index(3), 3)
        self.assertEqual(self.win._row_to_index(99), -1)
        self.assertEqual(self.win._row_to_index(-1), -1)

    # ---------------- ленивые обложки ----------------
    def _add_real_cover(self, track_index):
        p = Path(self.home) / ".music_player" / "covers" / f"c{track_index}.png"
        pm = QPixmap(48, 48)
        pm.fill(Qt.GlobalColor.red)
        self.assertTrue(pm.save(str(p), "PNG"))
        self.win.library.tracks[track_index]["cover"] = str(p)
        return str(p)

    def test_rebuild_does_not_decode_covers_eagerly(self):
        self._add_real_cover(0)
        with mock.patch.object(m, "load_cover", wraps=m.load_cover) as spy:
            self.win._rebuild_library_items()
            self.assertEqual(spy.call_count, 0)

    def test_cover_row_loads_on_demand(self):
        path = self._add_real_cover(0)
        self.win._rebuild_library_items()
        it0 = self.win.side_panel.listw.item(0)
        self.assertFalse(it0.data(m.COVER_DONE_ROLE))

        self.win._enqueue_cover_rows([0])
        self.win._pump_covers()

        self.assertTrue(it0.data(m.COVER_DONE_ROLE))
        self.assertFalse(it0.icon().isNull())
        from utils import _cover_cache
        self.assertTrue(any(path in key[0] for key in _cover_cache))

    def test_track_without_cover_marked_done(self):
        self.win._rebuild_library_items()
        it = self.win.side_panel.listw.item(1)  # cover == None
        self.assertTrue(it.data(m.COVER_DONE_ROLE))

    def test_rebuild_clears_pending_cover_queue(self):
        # строки с обложками после rebuild ждут ленивой загрузки (done=False)
        for i in range(3):
            self.win.library.tracks[i]["cover"] = f"/tmp/cover{i}.jpg"
        self.win._rebuild_library_items()
        self.win._enqueue_cover_rows([0, 1, 2])
        self.assertTrue(self.win._cover_queue)
        self.win._rebuild_library_items()
        self.assertEqual(self.win._cover_queue, [])
        self.assertFalse(self.win._cover_timer.isActive())

    # ---------------- дебаунс размера обложек ----------------
    def test_cover_size_preview_is_debounced(self):
        win = self.win
        with mock.patch.object(win, "_refresh_list") as refresh:
            win._preview_cover_size(80)
            win._preview_cover_size(88)
            # размер ещё не применён, rebuild не было
            self.assertEqual(win._pending_cover_size, 88)
            self.assertEqual(win.cover_size, 72)
            refresh.assert_not_called()

            win._apply_cover_size()
            self.assertEqual(win.cover_size, 88)
            refresh.assert_called_once()

    # ---------- регрессии видимости/скролла (ревью) ----------
    def _spin(self, seconds):
        end = time.time() + seconds
        while time.time() < end:
            self.app.processEvents()
            time.sleep(0.01)

    def _silence_playback_init(self, win):
        # эти тесты про список, а не аудио-бэкенд: не даём таймеру
        # поднять реальный QMediaPlayer/MPRIS
        win._playback_timer.stop()
        win._playback_started = True
        win._init_playback = lambda: None

    def test_distant_search_result_loads_cover_when_shown(self):
        win = self.win
        self._silence_playback_init(win)
        cover = Path(self.home) / ".music_player" / "covers" / "shared.png"
        pm = QPixmap(32, 32)
        pm.fill(Qt.GlobalColor.blue)
        self.assertTrue(pm.save(str(cover), "PNG"))
        tracks = []
        for i in range(60):
            title = "ZZUNIQUE далёкий трек" if i == 40 else f"Обычный трек {i}"
            tracks.append({
                "id": str(i), "file": f"/tmp/x{i}.mp3", "title": title,
                "artist": "A", "cover": str(cover), "duration": 1000})
        win.library.tracks = tracks
        win._refresh_list()
        win.resize(1200, 820)
        win.show()
        try:
            self._spin(0.4)
            win.side_panel.search_edit.setText("zzunique")
            self._spin(0.8)
            lw = win.side_panel.listw
            self.assertFalse(lw.item(40).isHidden())
            self.assertTrue(
                lw.item(40).data(m.COVER_DONE_ROLE),
                "обложка единственного найденного трека должна догрузиться")
        finally:
            win.close()
            win.deleteLater()
            self.app.processEvents()

    def test_search_resets_scroll_to_top(self):
        win = self.win
        self._silence_playback_init(win)
        win.library.tracks = [{
            "id": str(i), "file": f"/tmp/x{i}.mp3",
            "title": f"Трек {i}", "artist": "A",
            "cover": None, "duration": 1000} for i in range(200)]
        win._refresh_list()
        win.resize(1200, 820)
        win.show()
        try:
            self._spin(0.3)
            bar = win.side_panel.listw.verticalScrollBar()
            bar.setValue(bar.maximum())
            self._spin(0.2)
            self.assertGreater(bar.value(), 0)  # реально проскроллили вниз
            win.side_panel.search_edit.setText("трек")
            self._spin(0.2)
            self.assertEqual(bar.value(), 0)
        finally:
            win.close()
            win.deleteLater()
            self.app.processEvents()

    # ---------------- отложенный аудио-бэкенд ----------------
    def test_playback_init_deferred_and_idempotent(self):
        # таймер окна из setUp не должен случайно поднять реальный бэкенд
        self.win._playback_timer.stop()
        with mock.patch.object(m, "QMediaPlayer") as MP, \
                mock.patch.object(m, "QAudioOutput") as AO, \
                mock.patch.object(m, "GlobalMediaKeys") as GK, \
                mock.patch.object(m, "MPRIS", None), \
                mock.patch.object(m, "SMTC", None):
            win = m.MainWindow()
            win._playback_timer.stop()
            try:
                self.assertIsNone(win.player)
                self.assertIsNone(win.audio)
                win._init_playback()
                self.assertEqual(MP.call_count, 1)
                self.assertEqual(AO.call_count, 1)
                first = win.player
                win._init_playback()
                self.assertIs(win.player, first)
                self.assertEqual(MP.call_count, 1)
                # системной интеграции в тестовом окружении нет —
                # создаётся fallback глобальных клавиш
                self.assertEqual(GK.call_count, 1)
            finally:
                win.close()
                win.deleteLater()
                self.app.processEvents()

    # ---------------- троттлинг timeline ----------------
    def test_timeline_pushed_at_most_about_once_per_second(self):
        win = self.win
        win.player = mock.Mock()
        win.player.duration.return_value = 100_000
        smtc = mock.Mock()
        win._smtc = smtc
        win._sc_active = False
        win._tl_last_pos = None
        win._tl_last_dur = None

        for pos in (0, 250, 500, 750, 1000, 1250):
            win._on_position(pos)

        pushed = [c.args[0] for c in smtc.update_timeline.call_args_list]
        self.assertEqual(pushed, [0, 1000])

        # смена длительности проталкивает обновление сразу
        win.player.duration.return_value = 120_000
        win._on_position(1250)
        self.assertEqual(smtc.update_timeline.call_count, 3)

    # ---------------- remember ----------------
    def _window_with_settings(self, data):
        p = Path(self.home) / "settings.json"
        p.write_text(json.dumps(data), encoding="utf-8")
        store = SettingsStore(path=str(p))
        return m.MainWindow(store), store

    def test_remember_off_ignores_saved_volume_and_does_not_persist(self):
        win, store = self._window_with_settings(
            {"remember": False, "volume": 33})
        try:
            self.assertEqual(win.player_panel.vol_slider.value(), 70)
            win.player_panel.vol_slider.setValue(40)
            win.closeEvent(QCloseEvent())
            self.assertEqual(store.data["volume"], 33)
        finally:
            win.close()
            win.deleteLater()

    def test_remember_on_restores_and_persists_volume(self):
        win, store = self._window_with_settings(
            {"remember": True, "volume": 33})
        try:
            self.assertEqual(win.player_panel.vol_slider.value(), 33)
            win.player_panel.vol_slider.setValue(40)
            win.closeEvent(QCloseEvent())
            self.assertEqual(store.data["volume"], 40)
        finally:
            win.close()
            win.deleteLater()


if __name__ == "__main__":
    unittest.main()
