import os
import sys

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from PySide6.QtWidgets import QApplication
from utils import pixel_icon

app = QApplication(sys.argv)
here = os.path.dirname(os.path.abspath(__file__))
assets = os.path.join(here, "assets")
os.makedirs(assets, exist_ok=True)

png = os.path.join(assets, "pixel_player.png")
img = pixel_icon(256).toImage()
if not img.save(png):
    raise SystemExit("failed to save png")

from PIL import Image

im = Image.open(png).convert("RGBA")
ico = os.path.join(assets, "pixel_player.ico")
im.save(ico, sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
print("OK", ico)
