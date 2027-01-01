"""Tests for bundled UI fonts.

Run: python -m unittest discover -s tests -v
"""

import os
import unittest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

try:
    from PySide6.QtWidgets import QApplication
    from PySide6.QtGui import QFontDatabase
    HAVE_QT = True
except Exception:  # pragma: no cover
    HAVE_QT = False


@unittest.skipUnless(HAVE_QT, "PySide6 is required")
class TestUiFonts(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.app = QApplication.instance() or QApplication([])

    def test_roboto_slab_bundled(self):
        from utils import asset_path
        for name in (
            "RobotoSlab-Regular.ttf",
            "RobotoSlab-Medium.ttf",
            "RobotoSlab-SemiBold.ttf",
            "RobotoSlab-Bold.ttf",
            "LICENSE.RobotoSlab.txt",
        ):
            self.assertTrue(os.path.isfile(asset_path("fonts", name)), name)

    def test_roboto_slab_loads_as_app_font(self):
        from theme import APP_FONT_FAMILY, apply_theme
        apply_theme(self.app)
        self.assertIn(APP_FONT_FAMILY, set(QFontDatabase.families()))
        self.assertIn(APP_FONT_FAMILY, self.app.font().families())


if __name__ == "__main__":
    unittest.main()
