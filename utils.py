from collections import OrderedDict
import math
import os
import sys
from PySide6.QtCore import Qt, QRectF, QPointF
from PySide6.QtGui import (
    QPixmap, QPainter, QPainterPath, QColor, QFont, QFontDatabase, QIcon, QPen,
)


# --- Material Symbols Rounded: единый источник всех иконок интерфейса ---
# Шрифты лежат в assets/fonts и упаковываются в сборку PyInstaller через
# PixelPlayer.spec. Обычный (outlined-rounded) стиль используется для кнопок,
# filled — для крупных акцентных иконок (play/pause).
_FONT_REGULAR = "MaterialSymbolsRounded-Regular.ttf"
_FONT_FILLED = "MaterialSymbolsRounded_Filled-Regular.ttf"
# M3 variable icon font (FILL axis) — предпочтительный источник.
_M3_VAR_ICON = os.path.join("icons", "m3",
                            "MaterialSymbolsRounded-VariableFont_FILL,GRAD,opsz,wght.ttf")

_font_families = {}
_icon_cache = OrderedDict()
_ICON_CACHE_MAX = 256

_ui_font_family = None
_icon_mode = None  # "variable" | "static"


def asset_path(*parts):
    """Путь к файлу из assets/ — работает и из исходников, и из PyInstaller."""
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        packed = os.path.join(meipass, "assets", *parts)
        if os.path.exists(packed):
            return packed
    return os.path.join(os.path.dirname(os.path.abspath(__file__)), "assets", *parts)


def _load_font_file(path):
    if not path or not os.path.exists(path):
        return None
    font_id = QFontDatabase.addApplicationFont(path)
    if font_id < 0:
        return None
    families = QFontDatabase.applicationFontFamilies(font_id)
    return families[0] if families else None


def register_ui_fonts():
    """Регистрирует UI-шрифты из assets/fonts.

    - Google Sans Flex (variable) как основной шрифт интерфейса.
    - Material Symbols Rounded: variable (M3, ось FILL) если доступно,
      иначе fallback на статические Regular/Filled.

    Возвращает dict с диагностикой (для тестов/отладки). Без падений.
    """
    global _ui_font_family, _icon_mode

    info = {
        "ui_family": None,
        "ui_source": None,
        "icon_mode": None,
        "icon_family": None,
    }

    # --- Основной UI-шрифт: Google Sans Flex ---
    ui_candidates = [
        ("variable", asset_path("fonts", "Google_Sans_Flex",
                                "GoogleSansFlex-VariableFont_ROND,opsz,slnt,wdth,wght.ttf")),
        ("static", asset_path("fonts", "Google_Sans_Flex", "static",
                              "GoogleSansFlex_24pt-Regular.ttf")),
        ("static", asset_path("fonts", "Google_Sans_Flex", "static",
                              "GoogleSansFlex_36pt-Regular.ttf")),
    ]
    for kind, path in ui_candidates:
        fam = _load_font_file(path)
        if fam:
            _ui_font_family = fam
            info["ui_family"] = fam
            info["ui_source"] = kind
            break

    # --- Иконки: variable M3 (FILL) -> fallback static pair ---
    var_icon_path = asset_path("icons", "m3",
                               "MaterialSymbolsRounded-VariableFont_FILL,GRAD,opsz,wght.ttf")
    var_family = _load_font_file(var_icon_path)
    if var_family:
        _font_families["variable"] = var_family
        # Проверяем, умеет ли Qt применять ось FILL на этой сборке.
        if _supports_fill_axis(var_family):
            _icon_mode = "variable"
        else:
            # Шрифт есть, но ось FILL не управляется — используем static fallback.
            _icon_mode = "static"
    else:
        _icon_mode = "static"

    # Всегда регистрируем статические шрифты как fallback/совместимость.
    reg = _load_font_file(asset_path("fonts", _FONT_REGULAR))
    filled = _load_font_file(asset_path("fonts", _FONT_FILLED))
    if reg:
        _font_families[False] = reg
    if filled:
        _font_families[True] = filled

    # Если variable недоступен, но static есть — это нормально.
    # Если нет вообще ничего — _icon_family() бросит понятную ошибку при первом
    # использовании, но register_ui_fonts() сам не падает.
    if _icon_mode == "variable":
        info["icon_family"] = _font_families.get("variable")
    else:
        info["icon_family"] = _font_families.get(False) or _font_families.get(True)
    info["icon_mode"] = _icon_mode
    return info


def ui_font_family():
    """Имя зарегистрированного UI-шрифта или None (тогда использовать системный)."""
    if _ui_font_family is None:
        # Ленивый fallback, если register_ui_fonts() ещё не вызывали.
        try:
            register_ui_fonts()
        except Exception:
            return None
    return _ui_font_family


def _supports_fill_axis(family):
    """Проверяет, что текущий Qt/PySide умеет менять ось FILL у variable font."""
    try:
        font = QFont(family)
        # В PySide6/Qt6 метод есть не во всех сборках.
        setter = getattr(font, "setVariableAxis", None)
        if setter is None:
            return False
        setter("FILL", 0.0)
        # Некоторые сборки молча принимают вызов, но не меняют глиф.
        # Мы не можем надёжно проверить пиксели без GUI-сцены, поэтому
        # считаем наличие API достаточным сигналом и оставляем static fallback
        # как аварийный путь (см. _font_family).
        return True
    except Exception:
        return False


def _font_family(filled=False):
    """Вернуть семейство шрифта иконок (с учётом variable/static режима)."""
    # Ленивая регистрация на случай старых вызовов.
    if not _font_families:
        try:
            register_ui_fonts()
        except Exception:
            pass

    if _icon_mode == "variable" and "variable" in _font_families:
        return _font_families["variable"]

    key = bool(filled)
    if key in _font_families:
        return _font_families[key]
    # Совместимость: старое поведение — загрузить статические по требованию.
    filename = _FONT_FILLED if key else _FONT_REGULAR
    path = asset_path("fonts", filename)
    family = _load_font_file(path)
    if not family:
        raise RuntimeError(f"Не удалось загрузить шрифт иконок: {path}")
    _font_families[key] = family
    return family


def material_pixmap(name, color="#E3E3E8", size=24, filled=False):
    """Нарисовать глиф Material Symbols Rounded по имени-лигатуре."""
    size = max(1, int(size))
    font = QFont(_font_family(filled))
    font.setPixelSize(size)

    # Variable font: управляем FILL осью, если API доступно.
    if _icon_mode == "variable":
        setter = getattr(font, "setVariableAxis", None)
        if setter is not None:
            try:
                setter("FILL", 1.0 if filled else 0.0)
                # Нормальные значения для Rounded.
                for axis, val in (("wght", 400), ("opsz", max(20, min(48, size))), ("GRAD", 0)):
                    try:
                        setter(axis, float(val))
                    except Exception:
                        pass
            except Exception:
                # Если axis-вызов сломался в рантайме — fallback на static.
                font = QFont(_font_family_static(filled))
                font.setPixelSize(size)
        else:
            font = QFont(_font_family_static(filled))
            font.setPixelSize(size)

    pm = QPixmap(size, size)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.RenderHint.TextAntialiasing)
    p.setFont(font)
    p.setPen(QColor(color))
    p.drawText(pm.rect(), Qt.AlignmentFlag.AlignCenter, name)
    p.end()
    return pm


def _font_family_static(filled=False):
    key = bool(filled)
    if key in _font_families:
        return _font_families[key]
    # Попробуем лениво загрузить.
    filename = _FONT_FILLED if key else _FONT_REGULAR
    family = _load_font_file(asset_path("fonts", filename))
    if family:
        _font_families[key] = family
        return family
    # Последний шанс — любой зарегистрированный.
    for k in (False, True, "variable"):
        if k in _font_families:
            return _font_families[k]
    raise RuntimeError("Нет доступного шрифта иконок Material Symbols")


def material_icon(name, color="#E3E3E8", size=24, filled=False):
    """QIcon с глифом Material Symbols Rounded (кэш по параметрам)."""
    key = (name, str(color), int(size), bool(filled), _icon_mode)
    cached = _icon_cache.get(key)
    if cached is not None:
        _icon_cache.move_to_end(key)
        return cached
    icon = QIcon(material_pixmap(name, color, size, filled))
    _icon_cache[key] = icon
    _icon_cache.move_to_end(key)
    while len(_icon_cache) > _ICON_CACHE_MAX:
        _icon_cache.popitem(last=False)
    return icon


def round_pixmap(pix, radius):
    if pix is None or pix.isNull():
        return pix
    r = float(radius)
    r = max(0.0, min(r, pix.width() / 2.0, pix.height() / 2.0))
    out = QPixmap(pix.size())
    out.fill(Qt.GlobalColor.transparent)
    p = QPainter(out)
    p.setRenderHint(QPainter.Antialiasing)
    path = QPainterPath()
    path.addRoundedRect(QRectF(0, 0, pix.width(), pix.height()), r, r)
    p.setClipPath(path)
    p.drawPixmap(0, 0, pix)
    p.end()
    return out


# Заглушки одинаковы для всех строк одного размера — рисуем один раз
# и переиспользуем (при перестройке списка без обложек это экономит
# сотни QPainter-сессий).
_placeholder_cache = {}


def placeholder(size, radius=0):
    key = (int(size), int(radius))
    cached = _placeholder_cache.get(key)
    if cached is not None:
        return cached
    pm = QPixmap(size, size)
    pm.fill(QColor("#2A2A33"))
    note = material_pixmap("music_note", "#7A7A88", int(size * 0.32))
    p = QPainter(pm)
    p.setRenderHint(QPainter.Antialiasing)
    p.drawPixmap((size - note.width()) // 2, (size - note.height()) // 2, note)
    p.end()
    if radius:
        pm = round_pixmap(pm, radius)
    _placeholder_cache[key] = pm
    return pm


# Кэш миниатюр: список перестраивается часто (поиск, смена вкладок,
# приход обложек) — без кэша каждый раз чтение с диска + сглаженный
# масштаб, что даёт подвисания интерфейса.
_cover_cache = OrderedDict()
_COVER_CACHE_MAX = 600


def load_cover(path, size, radius=0):
    if not path or not os.path.exists(path):
        return placeholder(size, radius)
    try:
        mtime = os.path.getmtime(path)
    except OSError:
        mtime = 0
    key = (path, size, radius, mtime)
    pm = _cover_cache.get(key)
    if pm is not None:
        _cover_cache.move_to_end(key)
        return pm
    pm = QPixmap(path)
    if pm.isNull():
        return placeholder(size, radius)
    pm = pm.scaled(
        size, size,
        Qt.AspectRatioMode.KeepAspectRatioByExpanding,
        Qt.TransformationMode.SmoothTransformation,
    )
    if pm.width() > size or pm.height() > size:
        x = (pm.width() - size) // 2
        y = (pm.height() - size) // 2
        pm = pm.copy(x, y, size, size)
    if radius:
        pm = round_pixmap(pm, radius)
    _cover_cache[key] = pm
    _cover_cache.move_to_end(key)
    while len(_cover_cache) > _COVER_CACHE_MAX:
        _cover_cache.popitem(last=False)
    return pm


def _canvas(size):
    pm = QPixmap(size, size)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.Antialiasing)
    p.setRenderHint(QPainter.TextAntialiasing)
    return pm, p


def _pen(color, w):
    pen = QPen(QColor(color))
    pen.setWidthF(w)
    pen.setCapStyle(Qt.PenCapStyle.RoundCap)
    pen.setJoinStyle(Qt.PenJoinStyle.RoundJoin)
    return pen


# Обертки сохранены для совместимости с существующими вызовами; все они
# рисуются глифами Material Symbols Rounded через material_icon().
def icon_shuffle(color="#E3E3E8", size=26):
    """shuffle — случайный порядок."""
    return material_icon("shuffle", color, size)


def icon_plus(color="#FFFFFF", size=18):
    """add — добавить трек."""
    return material_icon("add", color, size)


def icon_menu(color="#E3E3E8", size=24):
    """menu — свернуть/развернуть боковую панель."""
    return material_icon("menu", color, size)


def icon_close(color="#E3E3E8", size=20):
    """close — закрыть панель настроек."""
    return material_icon("close", color, size)


def icon_trash(color="#E3E3E8", size=22):
    """delete — удалить трек."""
    return material_icon("delete", color, size)


def icon_gear(color="#E3E3E8", size=22):
    """settings — настройки."""
    return material_icon("settings", color, size)


def icon_speaker(color="#E3E3E8", size=20):
    """volume_up — громкость."""
    return material_icon("volume_up", color, size)


def icon_speaker_muted(color="#E3E3E8", size=20):
    """volume_off — звук выключен."""
    return material_icon("volume_off", color, size)


def pixel_icon(size=256):
    """Иконка в стиле Google: буква P из 4 фирменных цветов."""
    pm = QPixmap(size, size)
    pm.fill(Qt.GlobalColor.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.Antialiasing)
    s = size / 256.0
    W = 40 * s  # толщина штриха

    BLUE = "#4285F4"
    RED = "#EA4335"
    YELLOW = "#FBBC05"
    GREEN = "#34A853"

    # --- ствол (синий) ---
    p.setPen(_pen(BLUE, W))
    p.drawLine(QPointF(82 * s, 58 * s), QPointF(82 * s, 198 * s))

    # --- чашка буквы P: дуга, разбитая на цветные участки ---
    cx, cy, R = 128 * s, 104 * s, 46 * s

    def arc_points(a0, a1, step=2.0):
        pts = []
        a = a0
        direction = -1 if a1 < a0 else 1
        while (direction < 0 and a >= a1) or (direction > 0 and a <= a1):
            rad = math.radians(a)
            pts.append(QPointF(cx + R * math.cos(rad), cy - R * math.sin(rad)))
            a += direction * step
        rad = math.radians(a1)
        pts.append(QPointF(cx + R * math.cos(rad), cy - R * math.sin(rad)))
        return pts

    def stroke(pts, color):
        p.setPen(_pen(color, W))
        path = QPainterPath(pts[0])
        for pt in pts[1:]:
            path.lineTo(pt)
        p.drawPath(path)

    stroke(arc_points(180, 60), RED)     # сверху
    stroke(arc_points(60, -30), YELLOW)  # справа
    stroke(arc_points(-30, -90), GREEN)  # снизу справа

    # низ чашки — горизонтально к стволу (зелёный)
    p.setPen(_pen(GREEN, W))
    p.drawLine(QPointF(cx, cy + R), QPointF(82 * s, cy + R))

    p.end()
    return pm


def fmt_time(ms):
    ms = max(0, int(ms))
    total = ms // 1000
    m = total // 60
    s = total % 60
    return f"{m}:{s:02d}"
