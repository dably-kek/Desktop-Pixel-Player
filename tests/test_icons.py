"""Tests for Material Symbols Rounded icon rendering.

Run: python -m unittest discover -s tests -v
"""

import os
import unittest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

try:
    from PySide6.QtWidgets import QApplication, QHBoxLayout, QPushButton
    from PySide6.QtGui import QPixmap
    HAVE_QT = True
except Exception:  # pragma: no cover - PySide6 is required for GUI tests
    HAVE_QT = False


LIGATURES = (
    "shuffle", "skip_previous", "play_arrow", "pause", "skip_next",
    "repeat", "volume_up", "volume_off", "add", "menu", "close",
    "delete", "settings", "check", "music_note",
)


@unittest.skipUnless(HAVE_QT, "PySide6 is required")
class TestMaterialIcons(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def test_fonts_are_bundled(self):
        from utils import asset_path, _FONT_FILLED, _FONT_REGULAR
        for name in (_FONT_REGULAR, _FONT_FILLED):
            path = asset_path("fonts", name)
            self.assertTrue(os.path.isfile(path), f"missing bundled font: {path}")

    def test_every_used_ligature_renders(self):
        from utils import material_pixmap
        for name in LIGATURES:
            pm = material_pixmap(name, "#E7E8EC", 28)
            self.assertEqual(pm.size().width(), 28)
            img = pm.toImage()
            pixels = sum(
                1 for y in range(28) for x in range(28)
                if img.pixelColor(x, y).alpha() > 16
            )
            self.assertGreater(pixels, 20, f"ligature did not render: {name}")

    def test_filled_variant_renders(self):
        from utils import material_pixmap
        pm = material_pixmap("play_arrow", "#8AB4F8", 36, filled=True)
        img = pm.toImage()
        pixels = sum(
            1 for y in range(36) for x in range(36)
            if img.pixelColor(x, y).alpha() > 16
        )
        self.assertGreater(pixels, 100)

    def test_icon_cache_and_wrappers(self):
        from utils import (
            material_icon, icon_shuffle, icon_plus, icon_menu, icon_close,
            icon_trash, icon_gear, icon_speaker, icon_speaker_muted,
        )
        self.assertIs(material_icon("play_arrow", "#8AB4F8", 36),
                      material_icon("play_arrow", "#8AB4F8", 36))
        for fn in (icon_shuffle, icon_plus, icon_menu, icon_close,
                   icon_trash, icon_gear, icon_speaker, icon_speaker_muted):
            icon = fn()
            self.assertFalse(icon.isNull())
            self.assertFalse(icon.pixmap(24, 24).isNull())

    def test_placeholder_uses_rounded_note(self):
        from utils import placeholder
        pm = placeholder(72)
        self.assertIsInstance(pm, QPixmap)
        self.assertEqual(pm.width(), 72)
        img = pm.toImage()
        # оттенок ноты отличается от фона заглушки
        colors = {img.pixelColor(x, y).name() for y in range(72) for x in range(72)}
        self.assertIn("#7a7a88", colors)

    def test_checkbox_check_icon(self):
        from theme import check_png
        path = check_png("#062E6F")
        self.assertTrue(os.path.isfile(path))
        pm = QPixmap(path)
        self.assertFalse(pm.isNull())
        self.assertEqual(pm.width(), 20)
        img = pm.toImage()
        self.assertTrue(any(
            img.pixelColor(x, y).alpha() > 16
            for y in range(20) for x in range(20)
        ))

    def test_drawer_close_button_uses_icon(self):
        import main
        from theme import apply_theme
        apply_theme(self.app)
        win = main.MainWindow()
        drawer = main.SettingsDrawer(win)
        # последний виджет в шапке панели — кнопка закрытия
        head = drawer._panel.layout().itemAt(0)
        self.assertIsInstance(head, QHBoxLayout)
        btn = head.itemAt(head.count() - 1).widget()
        self.assertIsInstance(btn, QPushButton)
        self.assertFalse(btn.icon().isNull())
        drawer.close()
        win.close()


if __name__ == "__main__":
    unittest.main()
