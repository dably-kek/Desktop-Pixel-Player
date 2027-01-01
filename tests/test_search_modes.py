"""Tests for search state in the side panel.

Bug: a SoundCloud query stayed in the search field after switching back to
the library and filtered local tracks by the found title.

Run: python -m unittest discover -s tests -v
"""

import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

try:
    from PySide6.QtWidgets import QApplication
    HAVE_QT = True
except Exception:  # pragma: no cover - PySide6 is required for GUI tests
    HAVE_QT = False

LIBRARY = [
    {"id": "1", "file": "/tmp/none1.mp3", "title": "Село",
     "artist": "Artist A", "cover": None, "duration": 1000},
    {"id": "2", "file": "/tmp/none2.mp3", "title": "Газява speed",
     "artist": "Artist B", "cover": None, "duration": 2000},
    {"id": "3", "file": "/tmp/none3.mp3", "title": "как феназепам",
     "artist": "Artist C", "cover": None, "duration": 3000},
]


class _NoopSignal:
    def connect(self, *args, **kwargs):
        pass


class _NoopHotkeys:
    """Stub for global media keys: tests must not touch the system."""

    def __init__(self, *args, **kwargs):
        self.play_pause = _NoopSignal()
        self.next_track = _NoopSignal()
        self.prev_track = _NoopSignal()

    def stop(self):
        pass


@unittest.skipUnless(HAVE_QT, "PySide6 is not installed")
class SearchModesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def setUp(self):
        self._old_home = os.environ.get("HOME")
        self.home = tempfile.mkdtemp(prefix="pp-search-test-")
        os.environ["HOME"] = self.home
        base = Path(self.home) / ".music_player"
        base.mkdir(parents=True)
        (base / "library.json").write_text(
            json.dumps(LIBRARY, ensure_ascii=False), encoding="utf-8"
        )

        import main as m
        self.m = m
        self.searches = []

        def fake_search(_self, query):
            self.searches.append(query)
            return len(self.searches)

        self._patches = [
            mock.patch.object(m, "SMTC", None),
            mock.patch.object(m, "GlobalMediaKeys", _NoopHotkeys),
            mock.patch.object(m.SoundCloud, "search", fake_search),
        ]
        if hasattr(m, "MPRIS"):
            self._patches.append(mock.patch.object(m, "MPRIS", None))
        for p in self._patches:
            p.start()
        self.win = m.MainWindow()

    def tearDown(self):
        self.win.close()
        self.win.deleteLater()
        self.app.processEvents()
        for p in reversed(self._patches):
            p.stop()
        if self._old_home is None:
            os.environ.pop("HOME", None)
        else:
            os.environ["HOME"] = self._old_home

    def _list_titles(self):
        lw = self.win.side_panel.listw
        # Поиск скрывает несовпадающие строки, а не удаляет элементы:
        # пользователь видит только не скрытые.
        return [lw.item(i).text().splitlines()[0].strip()
                for i in range(lw.count()) if not lw.isRowHidden(i)]

    def test_sc_query_does_not_leak_into_library(self):
        """A SoundCloud query must not stay in the library search field."""
        self.win._set_sc_mode(True)
        self.win.side_panel.search_edit.setText("Intelligency August")
        self.assertEqual(self.win.side_panel.search_edit.text(),
                         "Intelligency August")

        self.win._set_sc_mode(False)

        self.assertEqual(self.win.side_panel.search_edit.text(), "")
        self.assertEqual(self.win._filter, "")
        self.assertEqual(len(self._list_titles()), len(LIBRARY))

    def test_library_query_is_restored_after_sc(self):
        """The library filter survives a round-trip to SoundCloud."""
        self.win.side_panel.search_edit.setText("газ")
        self.assertEqual(self._list_titles(), ["Газява speed"])

        self.win._set_sc_mode(True)
        self.win.side_panel.search_edit.setText("August")
        self.win._set_sc_mode(False)

        self.assertEqual(self.win.side_panel.search_edit.text(), "газ")
        self.assertEqual(self._list_titles(), ["Газява speed"])

        # Back to SoundCloud: its own query is restored and searched again.
        self.win._set_sc_mode(True)
        self.assertEqual(self.win.side_panel.search_edit.text(), "August")
        self.assertEqual(self.searches[-1], "august")

    def test_clearing_query_updates_only_current_mode(self):
        """Clearing one mode's field does not reset the other mode's query."""
        self.win.side_panel.search_edit.setText("село")
        self.win._set_sc_mode(True)
        self.win.side_panel.search_edit.setText("August")
        self.win.side_panel.search_edit.clear()

        self.win._set_sc_mode(False)

        self.assertEqual(self.win.side_panel.search_edit.text(), "село")
        self.assertEqual(self._list_titles(), ["Село"])


if __name__ == "__main__":
    unittest.main()
