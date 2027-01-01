import os
import tempfile

from PySide6.QtCore import Qt, QEasingCurve
from PySide6.QtGui import QColor, QFont, QPixmap
from PySide6.QtWidgets import QProxyStyle, QStyle

from utils import material_pixmap, ui_font_family

# Material 3 dark scheme (tonal surfaces). Используется как встроенный
# fallback, когда matugen недоступен или не смог дать палитру.
COLORS = {
    # base surfaces (M3 dark)
    "bg": "#111318",              # surface / window background
    "surface": "#111318",
    "surface_container_lowest": "#0C0E13",
    "surface_container_low": "#191C20",
    "surface_container": "#1D2024",
    "surface_container_high": "#282A2F",
    "surface_container_highest": "#33353A",
    # backward-compatible aliases used across the codebase
    "surface_variant": "#33353A",
    "outline": "#44474E",
    "outline_variant": "#44474E",
    "primary": "#A8C7FA",
    "on_primary": "#062E6F",
    "primary_dim": "#7FA7E0",
    "primary_hover": "#C3DAFF",
    "primary_pressed": "#8FB4EA",
    "primary_container": "#284777",
    "on_primary_container": "#D7E3FF",
    "text": "#E2E2E9",
    "text_secondary": "#C4C6D0",
    "danger": "#F2B8B5",
    "on_danger": "#601410",
    "danger_container": "#3B2527",
    # progress / legacy
    "track": "#0C0E13",
    "track_border": "#44474E",
    "wave_idle": "#5A5E68",
}

# Доступные акценты: (название, основной цвет, цвет текста на нём)
# Порядок первых 7 не менять — в настройках сохраняется индекс!
ACCENTS = [
    ("Голубой (Google)", "#A8C7FA", "#062E6F"),
    ("Зелёный",          "#A8DAB5", "#0F2E1A"),
    ("Фиолетовый",       "#D0BCFF", "#381E72"),
    ("Розовый",          "#F2B8B5", "#601410"),
    ("Жёлтый",           "#F6E388", "#3A3000"),
    ("Бирюзовый",        "#80D5D4", "#003737"),
    ("Оранжевый",        "#FFB77C", "#4A2800"),
    # --- добавленные позже (индексы 7+) ---
    ("Красный",          "#FFB4AB", "#690005"),
    ("Небесный",         "#B9C8FF", "#112A5C"),
    ("Индиго",           "#BAC3FF", "#1E2D61"),
    ("Пурпурный",        "#E4B7F3", "#452152"),
    ("Маджента",         "#FFB0CB", "#5D1135"),
    ("Лайм",             "#C5E1A5", "#233600"),
    ("Мятный",           "#9DD9C8", "#00382F"),
    ("Сине-серый",       "#BCC8D4", "#26323B"),
    ("Графит",           "#C4C7CF", "#2D3137"),
]


def _rgb(h):
    h = h.lstrip("#")
    return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)


def _hex(r, g, b):
    r = max(0, min(255, int(r)))
    g = max(0, min(255, int(g)))
    b = max(0, min(255, int(b)))
    return f"#{r:02X}{g:02X}{b:02X}"


def darken(h, t):
    r, g, b = _rgb(h)
    return _hex(r * t, g * t, b * t)


def lighten(h, t):
    r, g, b = _rgb(h)
    return _hex(r + (255 - r) * t, g + (255 - g) * t, b + (255 - b) * t)


def blend(a, b, t):
    """t — вес цвета b."""
    ra, ga, ba = _rgb(a)
    rb, gb, bb = _rgb(b)
    return _hex(ra * (1 - t) + rb * t, ga * (1 - t) + gb * t, ba * (1 - t) + bb * t)


def _mix(a, b, t):
    return blend(a, b, t)


def on_color_for(primary):
    """Читаемый цвет текста поверх ПРОИЗВОЛЬНОГО акцента."""
    r, g, b = _rgb(primary)
    lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
    if lum > 0.55:
        return darken(primary, 0.30)
    return blend("#FFFFFF", primary, 0.12)


def apply_scheme_tokens(tokens, *, preserve_base=True):
    """Применяет набор токенов (например, из matugen) поверх базовой схемы.

    Неизвестные ключи игнорируются. Отсутствующие ключи не затираются.
    Это позволяет использовать частичный вывод matugen + встроенный fallback.
    """
    if not isinstance(tokens, dict):
        return
    for k, v in tokens.items():
        if k in COLORS and isinstance(v, str) and v.startswith("#") and len(v) == 7:
            COLORS[k] = v.upper()
    # Гарантируем алиасы.
    COLORS.setdefault("surface_variant", COLORS.get("surface_container_highest", "#33353A"))
    COLORS.setdefault("outline_variant", COLORS.get("outline", "#44474E"))


def set_accent(primary, on_primary):
    """Смена акцента — пересчитывает производные токены.

    Динамические surface-роли сохраняют M3-характер (тональные слои),
    а не «плоский» цвет + рамки.
    """
    primary = primary.upper()
    on_primary = on_primary.upper()
    COLORS["primary"] = primary
    COLORS["on_primary"] = on_primary
    COLORS["primary_dim"] = darken(primary, 0.78)
    COLORS["primary_hover"] = lighten(primary, 0.18)
    COLORS["primary_pressed"] = darken(primary, 0.86)

    # Тональные контейнеры (M3-like, без рамок).
    COLORS["primary_container"] = _mix(COLORS["surface_container_high"], primary, 0.28)
    COLORS["on_primary_container"] = _mix("#FFFFFF", primary, 0.10)

    # Слегка тонируем поверхности акцентом, чтобы тема ощущалась живой,
    # но контраст и нейтральность сохраняются.
    neutral = "#111318"
    COLORS["bg"] = _mix(neutral, primary, 0.04)
    COLORS["surface"] = COLORS["bg"]
    COLORS["surface_container_lowest"] = _mix("#0C0E13", primary, 0.03)
    COLORS["surface_container_low"] = _mix("#191C20", primary, 0.05)
    COLORS["surface_container"] = _mix("#1D2024", primary, 0.06)
    COLORS["surface_container_high"] = _mix("#282A2F", primary, 0.07)
    COLORS["surface_container_highest"] = _mix("#33353A", primary, 0.08)
    COLORS["surface_variant"] = COLORS["surface_container_highest"]
    COLORS["outline"] = _mix("#8D9199", primary, 0.10)
    COLORS["outline_variant"] = _mix("#44474E", primary, 0.10)
    COLORS["track"] = COLORS["surface_container_lowest"]
    COLORS["wave_idle"] = _mix("#8C9099", primary, 0.10)
    COLORS["danger"] = "#F2B8B5"
    COLORS["danger_container"] = _mix("#2A1A1A", "#F2B8B5", 0.10)


# вычисляем производные для цвета по умолчанию
set_accent(COLORS["primary"], COLORS["on_primary"])


class LongToolTipDelay(QProxyStyle):
    """Тултип появляется только после долгого наведения (не мигает)."""

    DELAY_MS = 1800

    def styleHint(self, hint, option=None, widget=None, returnData=None):
        if hint == QStyle.StyleHint.SH_ToolTip_WakeUpDelay:
            return self.DELAY_MS
        return super().styleHint(hint, option, widget, returnData)


def check_png(stroke):
    """Иконка-галочка для отмеченного чекбокса (кэш по цвету)."""
    folder = os.path.join(tempfile.gettempdir(), "pixel_player_icons")
    path = os.path.join(folder, f"check_m3_{stroke.lstrip('#')}.png")
    if not os.path.exists(path):
        os.makedirs(folder, exist_ok=True)
        pm = material_pixmap("check", stroke, 20)
        pm.save(path)
    return path.replace("\\", "/")


def spring_easing():
    """Пружинная кривая для shape/motion (без linear)."""
    # OutBack даёт мягкий overshoot — ближе к M3 expressive, чем linear.
    e = QEasingCurve(QEasingCurve.Type.OutBack)
    e.setOvershoot(1.2)
    return e


def build_qss():
    c = COLORS
    check = check_png(c["on_primary"])
    fam = ui_font_family()
    family_css = f'"{fam}", "Segoe UI", Roboto, sans-serif' if fam else '"Segoe UI", Roboto, sans-serif'
    return f"""
/* ---------- Base: общий фон (M3 surface) ---------- */
QWidget {{
    background: {c['bg']};
    color: {c['text']};
    font-family: {family_css};
    font-size: 14px;
}}

/* ---------- Текст без фона ---------- */
QLabel {{ background: transparent; }}

/* ---------- Панели: разделение слоями, без декоративных рамок ---------- */
#Card {{
    background: {c['surface_container_low']};
    border: none;
    border-radius: 28px;
}}
#TopBar {{
    background: {c['surface_container']};
    border: none;
    border-radius: 24px;
}}
#DrawerPanel {{
    background: {c['surface_container_high']};
    border: none;
}}
#Scrim {{ background: rgba(10, 10, 12, 150); }}

/* ---------- Labels ---------- */
#TitleLabel {{
    color: {c['text']};
    font-size: 30px;
    font-weight: 700;
    background: transparent;
}}
#ArtistLabel {{
    color: {c['text_secondary']};
    font-size: 18px;
    font-weight: 500;
    background: transparent;
}}
#HeadingLabel {{
    color: {c['text']};
    font-size: 18px;
    font-weight: 700;
    background: transparent;
}}
#SecondaryLabel {{
    color: {c['text_secondary']};
    font-size: 13px;
    background: transparent;
}}
#BrandLabel {{
    color: {c['text']};
    font-size: 16px;
    font-weight: 700;
    letter-spacing: 1px;
    background: transparent;
}}

/* ---------- Buttons ---------- */
QPushButton {{
    border: none;
    border-radius: 20px;
    padding: 10px 18px;
    font-weight: 600;
    background: transparent;
}}
QPushButton:focus {{
    outline: none;
}}

#PrimaryButton {{
    background: {c['primary']};
    color: {c['on_primary']};
    border: none;
    border-radius: 20px;
}}
#PrimaryButton:hover {{ background: {c['primary_hover']}; }}
#PrimaryButton:pressed {{ background: {c['primary_pressed']}; }}

#TonalButton {{
    background: {c['surface_container_high']};
    color: {c['text']};
    border: none;
    border-radius: 20px;
}}
#TonalButton:hover {{ background: {c['surface_container_highest']}; }}
#TonalButton:pressed {{ background: {c['surface_container']}; }}

#IconButton {{
    background: transparent;
    border: none;
    border-radius: 22px;
    padding: 0;
}}
#IconButton:hover {{ background: {c['surface_container_high']}; }}
#IconButton:pressed {{ background: {c['surface_container_highest']}; }}

#IconButtonActive {{
    background: {c['primary_container']};
    border: none;
    border-radius: 22px;
    padding: 0;
}}
#IconButtonActive:hover {{ background: {_mix(c['primary_container'], c['primary'], 0.10)}; }}

#FabPlay {{
    background: {c['primary_container']};
    border: none;
    border-radius: 28px;
    padding: 0;
}}
#FabPlay:hover {{ background: {_mix(c['primary_container'], c['primary'], 0.12)}; }}
#FabPlay:pressed {{ background: {_mix(c['primary_container'], c['primary'], 0.20)}; }}

#BareButton {{ background: transparent; border: none; border-radius: 20px; padding: 0; }}
#BareButton:hover {{ background: {c['surface_container_high']}; }}
#BareButton:pressed {{ background: {c['surface_container_highest']}; }}

#DangerButton {{
    background: {c['danger_container']};
    color: {c['danger']};
    border: none;
    border-radius: 20px;
}}
#DangerButton:hover {{ background: {_mix(c['danger_container'], c['danger'], 0.18)}; }}

/* ---------- Переключатель «Библиотека / SoundCloud» (segmented) ---------- */
#SegBtn {{
    background: {c['surface_container_high']};
    color: {c['text_secondary']};
    border: none;
    border-radius: 18px;
    padding: 8px 14px;
    font-weight: 600;
    font-size: 13px;
}}
#SegBtn:hover {{
    background: {c['surface_container_highest']};
    color: {c['text']};
}}
#SegBtn:checked {{
    background: {c['primary_container']};
    color: {c['on_primary_container']};
    border: none;
}}

/* ---------- Цветовые кружки в настройках ---------- */
#Swatch {{ border-radius: 22px; padding: 0; border: none; }}

/* ---------- CheckBox (компонентный outline допустим) ---------- */
QCheckBox {{ spacing: 10px; background: transparent; }}
QCheckBox::indicator {{
    width: 20px; height: 20px; border-radius: 6px;
    border: 2px solid {c['outline']}; background: transparent;
}}
QCheckBox::indicator:hover {{ border-color: {c['primary']}; }}
QCheckBox::indicator:checked {{
    background: {c['primary']}; border-color: {c['primary']};
    image: url({check});
}}

/* ---------- Sliders (громкость) ---------- */
QSlider {{ background: transparent; }}
QSlider::groove:horizontal {{
    height: 6px;
    background: {c['surface_container_highest']};
    border-radius: 3px;
}}
QSlider::sub-page:horizontal {{ background: {c['primary']}; border-radius: 3px; }}
QSlider::handle:horizontal {{
    background: {c['primary']};
    width: 18px; height: 18px;
    margin: -6px 0; border-radius: 9px;
    border: none;
}}
QSlider::handle:horizontal:hover {{ background: {c['primary_hover']}; }}

/* ---------- Список треков (grouped list, без рамок) ---------- */
QListWidget {{
    background: transparent;
    border: none;
    outline: none;
    padding: 4px;
}}
QListWidget::item {{
    padding: 10px 10px;
    border-radius: 18px;
    color: {c['text']};
    margin: 3px 2px;
    background: transparent;
    border: none;
}}
QListWidget::item:hover {{
    background: {c['surface_container_high']};
}}
QListWidget::item:selected {{
    background: {c['primary_container']};
    color: {c['on_primary_container']};
}}
QListWidget::item:selected:hover {{
    background: {_mix(c['primary_container'], c['primary'], 0.10)};
}}

/* ---------- LineEdit ---------- */
QLineEdit {{
    background: {c['surface_container_high']};
    border: 2px solid transparent;
    border-radius: 16px;
    padding: 10px 14px;
    color: {c['text']};
    selection-background-color: {c['primary_container']};
}}
QLineEdit:hover {{
    background: {c['surface_container_highest']};
}}
QLineEdit:focus {{
    border: 2px solid {c['primary']};
    background: {c['surface_container_highest']};
}}

/* ---------- Scrollbars (тонкие, не шумные) ---------- */
QScrollBar:vertical {{
    background: transparent;
    width: 10px;
    margin: 4px 2px 4px 2px;
}}
QScrollBar::handle:vertical {{
    background: {c['outline']};
    min-height: 30px;
    border-radius: 4px;
}}
QScrollBar::handle:vertical:hover {{ background: {c['text_secondary']}; }}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{
    height: 0px; width: 0px;
}}
QScrollBar::add-page:vertical, QScrollBar::sub-page:vertical {{
    background: transparent;
}}

/* ---------- Menu ---------- */
QMenu {{
    background: {c['surface_container_high']};
    border: none;
    border-radius: 16px;
    padding: 6px;
}}
QMenu::item {{
    padding: 10px 14px;
    border-radius: 10px;
    background: transparent;
}}
QMenu::item:selected {{
    background: {c['surface_container_highest']};
}}
QMenu::separator {{
    height: 1px;
    background: {c['outline_variant']};
    margin: 6px 8px;
}}

/* ---------- Tooltips ---------- */
QToolTip {{
    background: {c['surface_container_highest']};
    color: {c['text']};
    border: none;
    padding: 6px 8px;
    border-radius: 8px;
}}
"""


def apply_theme(app):
    c = COLORS
    # Если шрифт уже выбран в main (Google Sans Flex) — не затираем его.
    if not app.font().family() or app.font().family() == "Sans Serif":
        app.setFont(QFont("Segoe UI", 10))
    app.setStyleSheet(build_qss())


def refresh_app(app):
    """Перестроить QSS на всём приложении (после смены акцента)."""
    if app is None:
        return
    app.setStyleSheet(build_qss())
    for w in app.allWidgets():
        w.style().unpolish(w)
        w.style().polish(w)
        w.update()
