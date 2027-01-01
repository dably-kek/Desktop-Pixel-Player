import os
import random
import re
import shutil
import sys
import tempfile
import time

from PySide6.QtCore import (
    Qt, QSize, QUrl, QPropertyAnimation, QEasingCurve, QPoint, QRectF,
    QTimer, QObject, Signal, QVariantAnimation,
)
from PySide6.QtGui import (
    QIcon, QKeySequence, QShortcut, QPixmap, QPainter, QPainterPath,
    QDesktopServices, QFont, QFontMetrics,
)
from PySide6.QtWidgets import (
    QApplication, QMainWindow, QWidget, QHBoxLayout, QVBoxLayout,
    QLabel, QPushButton, QSlider, QListWidget, QListWidgetItem,
    QFrame, QFileDialog, QMessageBox, QDialog,
    QMenu, QSizePolicy, QLineEdit, QCheckBox,
)
from PySide6.QtMultimedia import QMediaPlayer, QAudioOutput

from utils import (
    load_cover, material_icon, fmt_time, placeholder,
    icon_shuffle, icon_menu, icon_trash, icon_gear, icon_speaker,
    icon_speaker_muted, pixel_icon, icon_plus,
    register_ui_fonts, ui_font_family,
)
from library import Library, read_tags, extract_embedded_cover, save_temp_image
from track_dialog import TrackDialog

# SMTC: системные медиа-контролы Windows (только win32; ошибка — не фатально)
try:
    from smtc_win import SMTC
except Exception:
    SMTC = None

# MPRIS: системные медиа-контролы Linux через D-Bus (ошибка — не фатально)
MPRIS = None
if sys.platform.startswith("linux"):
    try:
        from mpris_linux import MPRIS
    except Exception:
        MPRIS = None

from hotkeys import GlobalMediaKeys
from wave_progress import WaveProgress
from drawer import SettingsDrawer
from settings import SettingsStore, DEFAULTS
from theme import COLORS, ACCENTS, set_accent, build_qss, refresh_app, apply_scheme_tokens, on_color_for
from sc_client import SoundCloud
from m3_color import tokens_from_image
import threading

# --- Список треков: размер обложки и высота строки ---
TRACK_COVER_SIZE = 72       # было 48 — иконки почти не были видны
TRACK_COVER_RADIUS = 999    # круглая обложка (M3 expressive, pill-row + circle cover)
TRACK_ROW_HEIGHT = 96       # было 66 — под 72px обложку
TRACK_ITEM_FONT_PT = 11     # текст строки чуть крупнее глобальных 10pt
TRACK_COVER_MIN = 48
TRACK_COVER_MAX = 112

# Роль QListWidgetItem: True, если обложка строки уже загружена
# (ленивая загрузка только видимых строк).
COVER_DONE_ROLE = Qt.ItemDataRole.UserRole + 1

# Как часто (мс) перерисовывать системный таймлайн (SMTC/MPRIS):
# прогресс-бар обновляется чаще напрямую, а системный — не чаще 1 Гц.
TIMELINE_PUSH_MIN_MS = 1000


def _row_height_for(size):
    """Высота строки под обложку given размера + отступы текста."""
    return size + 24


def _set_playing_priority(playing):
    """Поднять приоритет процесса на время игры.

    Пока играет музыка, поток декодирования/вывода звука в Qt не должен
    конкурировать с остальными процессами системы — иначе при переключении
    окон возможны слышимые подлагивания. На паузе/стопе возвращаем обычный
    приоритет, чтобы плеер не мешал другим программам.

    Реализовано только для Windows; на Linux/macOS — no-op (Qt и там сам
    выделяет потоку звука достаточный приоритет).
    """
    if sys.platform != "win32":
        return
    try:
        import ctypes
        k = ctypes.windll.kernel32
        cls = 0x80 if playing else 0x20   # ABOVE_NORMAL : NORMAL
        k.SetPriorityClass(k.GetCurrentProcess(), cls)
    except Exception:
        pass


class TopBar(QFrame):
    """Верхняя панель: бренд слева, кнопка меню справа (меню справа)."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setObjectName("TopBar")
        self.setFixedHeight(58)
        hbox = QHBoxLayout(self)
        hbox.setContentsMargins(16, 8, 12, 8)
        hbox.setSpacing(12)

        icon_lbl = QLabel()
        icon_lbl.setPixmap(pixel_icon(30))
        hbox.addWidget(icon_lbl)

        brand = QLabel("PIXEL PLAYER")
        brand.setObjectName("BrandLabel")
        hbox.addWidget(brand)

        hbox.addStretch(1)

        self.menu_btn = QPushButton()
        self.menu_btn.setObjectName("IconButton")
        self.menu_btn.setFixedSize(42, 42)
        self.menu_btn.setIcon(icon_menu(COLORS["text"], 24))
        self.menu_btn.setIconSize(QSize(24, 24))
        self.menu_btn.setToolTip("Скрыть / показать список треков")
        hbox.addWidget(self.menu_btn)


class CoverLabel(QLabel):
    """Обложка: углы ВСЕГДА закруглены, картинка ВСЕГДА целиком.

    При resize окна картинка просто масштабируется (сжимается/растёт),
    а не обрезается рамкой. Размер обложки не зависит от play/pause.
    """

    RADIUS = 32

    def __init__(self, size=360, parent=None):
        super().__init__(parent)
        self._src = None
        self._base = size
        self.setMinimumSize(size // 2, size // 2)
        self.setMaximumSize(size, size)
        self.setSizePolicy(QSizePolicy.Policy.Preferred,
                           QSizePolicy.Policy.Preferred)
        self.setAlignment(Qt.AlignmentFlag.AlignCenter)

    def sizeHint(self):
        return QSize(self._base, self._base)

    def minimumSizeHint(self):
        return QSize(self._base // 2, self._base // 2)

    def resizeEvent(self, e):
        super().resizeEvent(e)
        # картинка всегда перерисовывается под фактический размер виджета,
        # иначе pixmap останется 360 и будет вылезать за края
        self._render()

    def set_source(self, pm):
        """Исходная картинка (без скругления) — вписывается в виджет целиком."""
        self._src = pm
        self._render()

    def _render(self):
        if self._src is None or self._src.isNull():
            return
        w, h = self.width(), self.height()
        if w <= 0 or h <= 0:
            return
        canvas = QPixmap(w, h)
        canvas.fill(Qt.GlobalColor.transparent)
        p = QPainter(canvas)
        p.setRenderHint(QPainter.Antialiasing)
        p.setRenderHint(QPainter.SmoothPixmapTransform)
        # рисуем КВАДРАТ по меньшей стороне: сам виджет бывает не
        # квадратным (узкое окно / нехватка высоты), а обложка — всегда
        side = float(min(w, h))
        x0, y0 = (w - side) / 2.0, (h - side) / 2.0
        # скругление ВСЕГДА по краю виджета — даже когда картинка увеличена
        path = QPainterPath()
        path.addRoundedRect(QRectF(x0, y0, side, side),
                            self.RADIUS, self.RADIUS)
        p.setClipPath(path)
        # картинка ВСЕГДА целиком: вписываем в меньшую сторону виджета.
        # При resize окна — просто масштаб, обрезки нет.
        scaled = self._src.scaled(
            int(side), int(side),
            Qt.AspectRatioMode.KeepAspectRatio,
            Qt.TransformationMode.SmoothTransformation,
        )
        x = x0 + (side - scaled.width()) / 2
        y = y0 + (side - scaled.height()) / 2
        p.drawPixmap(int(x), int(y), scaled)
        p.end()
        self.setPixmap(canvas)


class PlayerPanel(QFrame):
    """Левая часть: обложка, управление, волна-прогресс, что играет, автор, громкость."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setObjectName("Card")
        self._build_ui()

    def _build_ui(self):
        vbox = QVBoxLayout(self)
        # одинаковые отступы со всех сторон
        vbox.setContentsMargins(32, 32, 32, 32)
        # одинаковые расстояния между ВСЕМИ элементами
        vbox.setSpacing(12)
        vbox.setAlignment(Qt.AlignmentFlag.AlignCenter)

        # --- Обложка (побольше, скруглённые края) ---
        self.cover_lbl = CoverLabel(360)
        self.cover_lbl.set_source(placeholder(400))
        vbox.addWidget(self.cover_lbl, alignment=Qt.AlignmentFlag.AlignCenter)
        vbox.addStretch(1)   # место делится поровну между ВСЕМИ элементами

        # --- Под ней: название и автор ---
        self.title_lbl = QLabel("Ничего не играет")
        self.title_lbl.setObjectName("TitleLabel")
        self.title_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.title_lbl.setWordWrap(True)
        self.title_lbl.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Preferred)
        vbox.addWidget(self.title_lbl)
        vbox.addStretch(1)

        self.artist_lbl = QLabel("—")
        self.artist_lbl.setObjectName("ArtistLabel")
        self.artist_lbl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self.artist_lbl.setWordWrap(True)
        vbox.addWidget(self.artist_lbl)
        vbox.addStretch(1)

        # --- Дальше ползунок прогресса (волна) ---
        self.progress = WaveProgress()
        self.progress.setToolTip("Перемотка: кликните или потяните мышкой")
        vbox.addWidget(self.progress)
        vbox.addStretch(1)

        time_row = QHBoxLayout()
        self.cur_time = QLabel("0:00")
        self.cur_time.setObjectName("SecondaryLabel")
        self.total_time = QLabel("0:00")
        self.total_time.setObjectName("SecondaryLabel")
        time_row.addWidget(self.cur_time)
        time_row.addStretch(1)
        time_row.addWidget(self.total_time)
        vbox.addLayout(time_row)
        vbox.addStretch(1)

        # --- И только потом кнопки управления ---
        ctrl = QHBoxLayout()
        ctrl.setAlignment(Qt.AlignmentFlag.AlignCenter)
        ctrl.setSpacing(16)

        self.shuffle_btn = QPushButton()
        self.shuffle_btn.setObjectName("IconButton")
        self.shuffle_btn.setFixedSize(52, 52)
        self.shuffle_btn.setIcon(icon_shuffle(COLORS["text_secondary"], 26))
        self.shuffle_btn.setIconSize(QSize(26, 26))
        self.shuffle_btn.setToolTip("Случайный порядок (shuffle)")
        self._shuffle_on = False

        self.prev_btn = self._ctrl_btn("skip_previous")
        self.prev_btn.setToolTip("Предыдущий трек")

        self.play_btn = QPushButton()
        self.play_btn.setObjectName("FabPlay")
        self.play_btn.setFixedSize(72, 72)
        self.play_btn.setIconSize(QSize(34, 34))
        self.play_btn.setToolTip("Играть")
        self._play_morph_radius = 28
        self._play_morph_anim = QVariantAnimation(self)
        self._play_morph_anim.setDuration(220)
        self._play_morph_anim.setEasingCurve(QEasingCurve.Type.OutBack)
        self._play_morph_anim.valueChanged.connect(self._apply_play_morph)
        self._set_play_icon(False)
        self._apply_play_morph(28)

        self.next_btn = self._ctrl_btn("skip_next")
        self.next_btn.setToolTip("Следующий трек")

        self.repeat_btn = QPushButton()
        self.repeat_btn.setObjectName("IconButton")
        self.repeat_btn.setFixedSize(52, 52)
        self.repeat_btn.setIcon(
            material_icon("repeat", COLORS["text_secondary"], 26)
        )
        self.repeat_btn.setIconSize(QSize(26, 26))
        self.repeat_btn.setToolTip("Повторять список с начала")
        self._repeat_on = False

        ctrl.addWidget(self.shuffle_btn)
        ctrl.addWidget(self.prev_btn)
        ctrl.addWidget(self.play_btn)
        ctrl.addWidget(self.next_btn)
        ctrl.addWidget(self.repeat_btn)
        vbox.addLayout(ctrl)

        # --- В самом низу по центру: громкость ---
        vbox.addStretch(1)
        vol = QHBoxLayout()
        vol.setSpacing(12)
        vol.addStretch(1)
        self.vol_btn = QPushButton()
        self.vol_btn.setObjectName("BareButton")
        self.vol_btn.setFixedSize(40, 40)
        self.vol_btn.setIcon(icon_speaker(COLORS["text_secondary"], 20))
        self.vol_btn.setIconSize(QSize(20, 20))
        self.vol_btn.setToolTip("Выключить звук")
        self._muted = False
        vol.addWidget(self.vol_btn)
        self.vol_slider = QSlider(Qt.Orientation.Horizontal)
        self.vol_slider.setRange(0, 100)
        self.vol_slider.setValue(70)
        self.vol_slider.setFixedWidth(240)
        self.vol_slider.setToolTip("Громкость")
        vol.addWidget(self.vol_slider)
        self.vol_val = QLabel("70")
        self.vol_val.setObjectName("SecondaryLabel")
        self.vol_val.setFixedWidth(28)
        vol.addWidget(self.vol_val)
        vol.addStretch(1)
        vbox.addLayout(vol)

    def _ctrl_btn(self, name):
        b = QPushButton()
        b.setObjectName("IconButton")
        b.setFixedSize(56, 56)
        b.setIcon(material_icon(name, COLORS["text"], 28))
        b.setIconSize(QSize(28, 28))
        return b

    def _apply_play_morph(self, radius):
        # Shape morphing (M3 expressive): play = круглее, pause = более «квадратная» пилюля.
        try:
            r = int(radius)
        except Exception:
            r = 28
        r = max(16, min(36, r))
        self._play_morph_radius = r
        c = COLORS
        self.play_btn.setStyleSheet(
            f"#FabPlay {{ background: {c['primary_container']}; border: none; "
            f"border-radius: {r}px; padding: 0; }}"
            f"#FabPlay:hover {{ background: {c['primary_container']}; border: none; "
            f"border-radius: {r}px; }}"
            f"#FabPlay:pressed {{ background: {c['primary_container']}; border: none; "
            f"border-radius: {max(14, r-2)}px; }}"
        )

    def _animate_play_morph(self, playing):
        # Пружинная анимация формы (не linear).
        start = int(getattr(self, "_play_morph_radius", 28))
        end = 20 if playing else 28
        anim = getattr(self, "_play_morph_anim", None)
        if anim is None:
            self._apply_play_morph(end)
            return
        anim.stop()
        anim.setStartValue(start)
        anim.setEndValue(end)
        anim.start()

    def _set_play_icon(self, playing):
        name = "pause" if playing else "play_arrow"
        # Акцентный контейнер -> иконка контрастного цвета.
        icon_color = COLORS.get("on_primary_container", COLORS["primary"])
        self.play_btn.setIcon(material_icon(name, icon_color, 36, filled=True))
        self.play_btn.setToolTip("Пауза" if playing else "Играть")

    def set_playing(self, playing):
        self._set_play_icon(playing)
        self._animate_play_morph(bool(playing))
        self.progress.set_playing(playing)
        # обложка НЕ меняет размер при play/pause — только волна прогресса

    def set_muted(self, muted):
        self._muted = muted
        if muted:
            self.vol_btn.setIcon(icon_speaker_muted(COLORS["danger"], 20))
            self.vol_btn.setToolTip("Включить звук")
        else:
            self.vol_btn.setIcon(icon_speaker(COLORS["text_secondary"], 20))
            self.vol_btn.setToolTip("Выключить звук")

    def set_shuffle(self, on):
        self._shuffle_on = on
        if on:
            self.shuffle_btn.setObjectName("IconButtonActive")
            color = COLORS["primary"]
        else:
            self.shuffle_btn.setObjectName("IconButton")
            color = COLORS["text_secondary"]
        self.shuffle_btn.setIcon(icon_shuffle(color, 26))
        self.shuffle_btn.style().unpolish(self.shuffle_btn)
        self.shuffle_btn.style().polish(self.shuffle_btn)

    def set_repeat(self, on):
        self._repeat_on = on
        if on:
            self.repeat_btn.setObjectName("IconButtonActive")
            color = COLORS["primary"]
        else:
            self.repeat_btn.setObjectName("IconButton")
            color = COLORS["text_secondary"]
        self.repeat_btn.setIcon(material_icon("repeat", color, 26))
        self.repeat_btn.style().unpolish(self.repeat_btn)
        self.repeat_btn.style().polish(self.repeat_btn)

    def recolor(self, playing=False):
        """Перекрасить динамические иконки после смены акцента."""
        self._set_play_icon(playing)
        self._apply_play_morph(getattr(self, "_play_morph_radius", 28))
        self.set_shuffle(self._shuffle_on)
        self.set_repeat(self._repeat_on)
        self.progress.update()

    def set_track(self, title, artist, cover_path):
        self.title_lbl.setText(title or "Без названия")
        self.artist_lbl.setText(artist or "—")
        self.cover_lbl.set_source(load_cover(cover_path, 400))

    def set_progress(self, cur_ms, total_ms):
        self.progress.set_range(cur_ms, total_ms)
        self.cur_time.setText(fmt_time(cur_ms))
        self.total_time.setText(fmt_time(total_ms))


class SidePanel(QFrame):
    """Правая панель: список треков + добавление/настройки внизу."""

    def __init__(self, parent=None, cover_size=TRACK_COVER_SIZE):
        super().__init__(parent)
        self.setObjectName("Card")
        self.cover_size = cover_size
        vbox = QVBoxLayout(self)
        vbox.setContentsMargins(16, 18, 16, 16)
        vbox.setSpacing(12)

        head_row = QHBoxLayout()
        head = QLabel("Все треки")
        head.setObjectName("HeadingLabel")
        self.head_lbl = head
        head_row.addWidget(head)
        head_row.addStretch(1)
        self.count_lbl = QLabel("0")
        self.count_lbl.setObjectName("SecondaryLabel")
        head_row.addWidget(self.count_lbl)
        vbox.addLayout(head_row)

        # --- Переключатель: библиотека / поиск SoundCloud ---
        seg_row = QHBoxLayout()
        seg_row.setSpacing(8)
        self.seg_lib = QPushButton("Библиотека")
        self.seg_sc = QPushButton("SoundCloud")
        for b in (self.seg_lib, self.seg_sc):
            b.setObjectName("SegBtn")
            b.setCheckable(True)
            b.setFixedHeight(36)
            b.setCursor(Qt.CursorShape.PointingHandCursor)
        self.seg_lib.setChecked(True)
        self.seg_lib.setToolTip("Локальные треки с диска")
        self.seg_sc.setToolTip("Поиск треков в SoundCloud (без VPN)")
        seg_row.addWidget(self.seg_lib, 1)
        seg_row.addWidget(self.seg_sc, 1)
        vbox.addLayout(seg_row)

        # --- Поиск по трекам (над списком) ---
        self.search_edit = QLineEdit()
        self.search_edit.setPlaceholderText("Поиск по трекам…")
        self.search_edit.setClearButtonEnabled(True)
        self.search_edit.setObjectName("SearchEdit")
        self.search_edit.setToolTip("Фильтровать список по названию или автору")
        vbox.addWidget(self.search_edit)

        self.listw = QListWidget()
        self.listw.setObjectName("TrackList")
        # Без явного iconSize Qt уменьшает обложки до стилевых ~32px,
        # поэтому они были еле видны даже при крупном pixmap'е.
        self.listw.setIconSize(QSize(cover_size, cover_size))
        self.listw.setContextMenuPolicy(Qt.ContextMenuPolicy.CustomContextMenu)
        # Длинные подсказки/названия не должны порождать горизонтальный скроллбар
        self.listw.setHorizontalScrollBarPolicy(
            Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        # Строка всегда ровно две линии: название и автор. Перенос выключен,
        # длинный текст обрезается многоточием в _track_item_text().
        self.listw.setWordWrap(False)
        vbox.addWidget(self.listw, 1)

        self.add_btn = QPushButton("  Добавить трек")
        self.add_btn.setObjectName("PrimaryButton")
        self.add_btn.setIcon(icon_plus(COLORS["on_primary"], 18))
        self.add_btn.setIconSize(QSize(18, 18))
        self.add_btn.setToolTip("Добавить трек из файла")
        vbox.addWidget(self.add_btn)

        self.settings_btn = QPushButton("  Настройки")
        self.settings_btn.setObjectName("TonalButton")
        self.settings_btn.setIcon(icon_gear(COLORS["text"], 20))
        self.settings_btn.setIconSize(QSize(20, 20))
        self.settings_btn.setToolTip("Открыть настройки")
        vbox.addWidget(self.settings_btn)


class SmtcBridge(QObject):
    """Кнопки системных медиа-контролов приходят из системного/D-Bus-потока —
    прямой вызов Qt оттуда роняет приложение. Гоним их в GUI-поток через
    queued-сигналы."""

    buttonPressed = Signal(int)
    volumeRequested = Signal(float)


class MatugenBridge(QObject):
    """Результат фоновой генерации M3-токенов (matugen)."""
    tokensReady = Signal(object, int)  # tokens dict|None, request id


class MainWindow(QMainWindow):
    def __init__(self, store=None):
        super().__init__()
        self.setWindowTitle("Pixel Player")
        self.resize(1180, 860)
        self.setMinimumSize(900, 760)
        self.setWindowIcon(QIcon(pixel_icon(64)))

        self.settings = store or SettingsStore()
        self.library = Library()
        self.current = -1
        self.gapless = bool(self.settings.get("gapless"))
        self.remember = bool(self.settings.get("remember"))
        # размер обложек в списке (меняется в настройках)
        self.cover_size = max(TRACK_COVER_MIN, min(
            TRACK_COVER_MAX, int(self.settings.get("cover_size") or TRACK_COVER_SIZE)))
        self.row_height = _row_height_for(self.cover_size)
        self.shuffle = False
        self.repeat = False
        self._shuffle_order = []   # рандомный проход по списку (цикл без повторов)
        self._shuffle_pos = -1
        self._recent = []          # два последних сыгранных трека (для границы цикла)
        self._filter = ""          # текст поиска по трекам
        self._queries = {False: "", True: ""}   # запросы: библиотека / SC
        # --- SoundCloud ---
        self._sc_mode = False      # список показывает результаты поиска SC
        self._sc_results = []      # треки последнего поиска
        self._sc_gen = 0           # поколение отправленного запроса
        self._sc_loading = False
        self._sc_error = None
        self._sc_active = False    # источник плеера — трек из SoundCloud
        self._sc_current = None    # какой трек SC играет/качается
        self._sc_meta_dur = 0      # его длительность из метаданных (мс)
        self._sc_dl = 0            # токен загрузки «играть»
        self._sc_save = 0          # токен загрузки «сохранить в библиотеку»
        self._sc_save_track = None
        self.side_visible = True
        self.side_width = 340
        self._drawer = None
        self._resume_after_seek = False

        # --- Аудио/системные интеграции создаём отложенно (после первого
        # кадра): инициализация Qt Multimedia (FFmpeg/аудио-сервер) стоит
        # около секунды и не должна задерживать появление окна. ---
        self.audio = None
        self.player = None
        self._smtc = None
        self._smtc_bridge = None
        self.media_keys = None
        self._playback_timer = None
        self._tl_last_pos = None
        self._tl_last_dur = None

        # --- Ленивые обложки списка: очередь видимых строк и таймер ---
        self._item_fm = None
        self._cover_queue = []
        self._cover_queued = set()
        self._cover_timer = QTimer(self)
        self._cover_timer.setInterval(16)
        self._cover_timer.timeout.connect(self._pump_covers)

        # --- Дебаунс живого предпросмотра размера обложек ---
        self._pending_cover_size = self.cover_size
        self._size_timer = QTimer(self)
        self._size_timer.setSingleShot(True)
        self._size_timer.setInterval(120)
        self._size_timer.timeout.connect(self._apply_cover_size)

        # --- Динамические M3-токены из обложки (matugen, опционально) ---
        self._matugen_bridge = MatugenBridge()
        self._matugen_bridge.tokensReady.connect(self._on_matugen_tokens)
        self._matugen_req = 0
        self._matugen_last_source = None

        # SoundCloud: поиск и скачивание идут в фоне, сигналы приходят
        # в GUI-поток. Токены (self._sc_dl / self._sc_save) отсекают
        # устаревшие ответы, если пользователь уже кликнул что-то другое.
        self.sc = SoundCloud(self)
        self.sc.searchDone.connect(self._on_sc_results)
        self.sc.searchFailed.connect(self._on_sc_error)
        self.sc.downloadProgress.connect(self._on_sc_progress)
        self.sc.downloadDone.connect(self._on_sc_done)
        self.sc.downloadFailed.connect(self._on_sc_failed)
        self.sc.artworkReady.connect(self._on_sc_artwork)
        self._sc_timer = QTimer(self)      # дегаунс: не дергаем API на букву
        self._sc_timer.setSingleShot(True)
        self._sc_timer.setInterval(700)
        self._sc_timer.timeout.connect(self._do_sc_search)

        # --- Центральный виджет ---
        central = QWidget()
        outer = QVBoxLayout(central)
        outer.setContentsMargins(16, 16, 16, 16)
        outer.setSpacing(14)

        self.top_bar = TopBar()
        outer.addWidget(self.top_bar)

        body = QHBoxLayout()
        body.setSpacing(14)

        self.player_panel = PlayerPanel()
        self.side_panel = SidePanel(cover_size=self.cover_size)
        self.side_panel.setFixedWidth(self.side_width)

        body.addWidget(self.player_panel, 1)
        body.addWidget(self.side_panel, 0)
        outer.addLayout(body, 1)

        self.setCentralWidget(central)

        # громкость из настроек (или значение по умолчанию, если
        # пользователь выключил «Запоминать громкость»)
        if self.remember:
            vol = int(self.settings.get("volume"))
        else:
            vol = int(DEFAULTS["volume"])
        self._muted = False
        self.player_panel.vol_slider.setValue(vol)
        self.player_panel.vol_val.setText(str(vol))
        self.player_panel.set_muted(False)

        # --- Сигналы UI ---
        pp = self.player_panel
        pp.play_btn.clicked.connect(self._toggle_play)
        pp.prev_btn.clicked.connect(self._prev)
        pp.next_btn.clicked.connect(self._next)
        pp.shuffle_btn.clicked.connect(self._toggle_shuffle)
        pp.repeat_btn.clicked.connect(self._toggle_repeat)
        pp.progress.seekRequested.connect(self._seek_to)
        pp.progress.seekStarted.connect(self._seek_start)
        pp.progress.seekFinished.connect(self._seek_end)
        pp.vol_slider.valueChanged.connect(self._on_volume)
        pp.vol_btn.clicked.connect(self._toggle_mute)

        tb = self.top_bar
        tb.menu_btn.clicked.connect(self._toggle_side)

        sp = self.side_panel
        sp.add_btn.clicked.connect(self._add_tracks)
        sp.settings_btn.clicked.connect(self._open_settings)
        sp.listw.itemDoubleClicked.connect(self._on_double_click)
        sp.listw.customContextMenuRequested.connect(self._context_menu)
        # ленивая подгрузка обложек при прокрутке
        sp.listw.verticalScrollBar().valueChanged.connect(
            self._schedule_visible_covers)
        sp.search_edit.textChanged.connect(self._on_search)
        sp.seg_lib.clicked.connect(lambda: self._set_sc_mode(False))
        sp.seg_sc.clicked.connect(lambda: self._set_sc_mode(True))

        # Горячие клавиши: обработчик подключаем ЯВНО (конструктор QShortcut
        # с callout в этой версии PySide6 его не подключает — из-за этого
        # Space/стрелки и не работали). Ссылки держим в списке, иначе
        # шорткаты могут быть собраны сборщиком мусора.
        self._shortcuts = []
        for key, slot in (
            (Qt.Key.Key_Space, self._toggle_play),
            (Qt.Key.Key_Right, self._next),
            (Qt.Key.Key_Left, self._prev),
            (getattr(Qt.Key, "Key_MediaTogglePlayPause", None), self._toggle_play),
            (getattr(Qt.Key, "Key_MediaPlayPause", None), self._toggle_play),
        ):
            if key is None:
                continue
            sc = QShortcut(QKeySequence(key), self)
            sc.setContext(Qt.ShortcutContext.WindowShortcut)
            sc.activated.connect(slot)
            self._shortcuts.append(sc)

        # Список строится сразу, но обложки подгружаются лениво (см.
        # _schedule_visible_covers), поэтому это быстро даже для тысяч треков.
        self._refresh_list()

        # Тяжёлый аудио-бэкенд и системные интеграции поднимаем после
        # первого показа окна (старт — в первом showEvent), чтобы окно
        # сначала гарантированно отрисовалось.
        self._playback_started = False
        self._playback_timer = QTimer(self)
        self._playback_timer.setSingleShot(True)
        self._playback_timer.timeout.connect(self._init_playback)

    # ================= Отложенная инициализация аудио =================
    def _init_playback(self):
        """Создаёт QMediaPlayer/QAudioOutput и системные медиа-интеграции.

        Вызывается один раз — по таймеру после показа окна или лениво
        из действия пользователя через _ensure_playback().
        """
        if getattr(self, "_playback_inited", False):
            return
        self._playback_inited = True
        try:
            self.audio = QAudioOutput()
            self.player = QMediaPlayer()
            self.player.setAudioOutput(self.audio)

            # --- Сигналы плеера ---
            self.player.positionChanged.connect(self._on_position)
            self.player.durationChanged.connect(self._on_duration)
            self.player.playbackStateChanged.connect(self._on_state)
            self.player.mediaStatusChanged.connect(self._on_media_status)
            self.player.errorOccurred.connect(self._on_error)
        except Exception:
            # Если аудио-бэкенд недоступен — окно и библиотека продолжают
            # работать, действия воспроизведения просто ничего не сделают.
            self.audio = None
            self.player = None

        # Системные медиа-контролы: Windows — SMTC, Linux — MPRIS.
        # Регистрируем независимо от аудио-бэкенда: на Linux/Wayland
        # медиа-клавиши наушников приходят через MPRIS, и плеер должен
        # быть виден в системе даже до первого успешного play.
        self._smtc = None
        self._smtc_bridge = None
        try:
            if SMTC is not None:
                self._smtc = SMTC(int(self.winId()))
            elif MPRIS is not None:
                self._smtc = MPRIS()
            if self._smtc is not None:
                enabled = self._smtc.enable()
                if enabled is False:      # MPRIS: имя на шине уже занято
                    try:
                        self._smtc.close()
                    except Exception:
                        pass
                    self._smtc = None
            if self._smtc is not None:
                self._smtc_bridge = SmtcBridge()
                # события приходят из системного/D-Bus-потока — только queued
                self._smtc_bridge.buttonPressed.connect(
                    self._on_smtc_button, Qt.ConnectionType.QueuedConnection
                )
                self._smtc_bridge.volumeRequested.connect(
                    self._on_external_volume, Qt.ConnectionType.QueuedConnection
                )
                self._smtc.set_button_callback(self._smtc_bridge.buttonPressed.emit)
                if hasattr(self._smtc, "set_volume_callback"):
                    self._smtc.set_volume_callback(
                        self._smtc_bridge.volumeRequested.emit
                    )
                # Публикуем начальное состояние/громкость сразу после
                # регистрации, чтобы playerctl/DE видели плеер корректно.
                try:
                    self._smtc.set_status(False)
                    if hasattr(self._smtc, "set_volume"):
                        self._smtc.set_volume(
                            int(self.player_panel.vol_slider.value()) / 100.0)
                except Exception:
                    pass
        except Exception:
            self._smtc = None
            self._smtc_bridge = None

        # Громкость из слайдера — в аудио-выход и (если есть) в системный виджет.
        self._apply_volume()

        # Глобальные медиа-клавиши — работают, когда окно не в фокусе
        # или плеер свёрнут (Space/стрелки остаются локальными, чтобы
        # не ломать набор текста в других программах).
        # QueuedConnection обязателен: сигнал приходит из потока хуков.
        # Если системная интеграция поднялась (SMTC/MPRIS) — pynput-хук не нужен:
        # клавиша отработает дважды (система + хук).
        # На Wayland (Hyprland) pynput глобально не работает, поэтому
        # основной путь — MPRIS; pynput оставляем только как X11-fallback.
        if self._smtc is None:
            self.media_keys = GlobalMediaKeys(self)
            qc = Qt.ConnectionType.QueuedConnection
            self.media_keys.play_pause.connect(self._toggle_play, qc)
            self.media_keys.next_track.connect(self._next, qc)
            self.media_keys.prev_track.connect(self._prev, qc)
        else:
            self.media_keys = None

    def _ensure_playback(self):
        """Гарантирует созданный плеер для действий пользователя."""
        if self.player is None:
            self._init_playback()
        return self.player

    def _seek_to(self, ms):
        player = self._ensure_playback()
        if player is not None:
            player.setPosition(int(ms))

    # ================= События окна =================
    def showEvent(self, event):
        super().showEvent(event)
        # после первого показа известен реальный размер вьюпорта —
        # можно загрузить обложки первой видимой страницы
        self._schedule_visible_covers()
        # и только после первого кадра поднимаем тяжёлый аудио-бэкенд
        if not self._playback_started and self.player is None:
            self._playback_started = True
            self._playback_timer.start(120)

    def resizeEvent(self, event):
        super().resizeEvent(event)
        if getattr(self, "side_panel", None) is not None:
            self._schedule_visible_covers()

    # ================= Боковое меню =================
    def _toggle_side(self):
        self.side_visible = not self.side_visible
        anim = QPropertyAnimation(self.side_panel, b"maximumWidth", self)
        anim.setDuration(280)
        anim.setEasingCurve(QEasingCurve.Type.InOutCubic)
        if self.side_visible:
            self.side_panel.setMinimumWidth(0)
            anim.setStartValue(0)
            anim.setEndValue(self.side_width)
            anim.finished.connect(lambda: self.side_panel.setMinimumWidth(self.side_width))
        else:
            self.side_panel.setMinimumWidth(0)
            anim.setStartValue(self.side_width)
            anim.setEndValue(0)
        self.top_bar.menu_btn.setToolTip(
            "Показать список треков" if not self.side_visible else "Скрыть список треков"
        )
        self._side_anim = anim
        anim.start()

    # ================= Список =================
    def _on_search(self, text):
        """Поиск: в библиотеке — фильтр, в SoundCloud — запрос к API.

        У каждого режима свой запрос: поиск в SoundCloud не должен
        подменять фильтр библиотеки (иначе найденное название остаётся
        в строке поиска и прячет локальные треки).
        """
        raw = text or ""
        self._queries[self._sc_mode] = raw
        self._filter = raw.strip().lower()
        if self._sc_mode:
            self._sc_timer.stop()
            if not self._filter:
                self._sc_results = []
                self._sc_loading = False
                self._sc_error = None
                self._render_sc_list()
            else:
                self._sc_timer.start()   # дегаунс: не мучаем API на каждую букву
            return
        # Библиотека: элементы уже построены — только прячем несовпадающие,
        # без пересоздания списка и повторного декодирования обложек.
        self._apply_library_filter()

    # ================= SoundCloud =================
    def _set_sc_mode(self, on):
        """Переключатель «Библиотека / SoundCloud».

        Кнопки всегда отражают текущий режим: клик по уже активной ничего
        не меняет (но Qt успевает снять с неё checked — возвращаем).
        """
        sp = self.side_panel
        sp.seg_lib.setChecked(not on)
        sp.seg_sc.setChecked(on)
        if on == self._sc_mode:
            return
        self._sc_mode = on
        sp.head_lbl.setText("SoundCloud" if on else "Все треки")
        sp.add_btn.setVisible(not on)
        sp.search_edit.setPlaceholderText(
            "Поиск в SoundCloud…" if on else "Поиск по трекам…"
        )
        # Возвращаем запрос, набранный именно в этом режиме. Сигналы
        # блокируем: поле обновляем программно, повторный поиск не нужен.
        raw = self._queries[on]
        sp.search_edit.blockSignals(True)
        sp.search_edit.setText(raw)
        sp.search_edit.blockSignals(False)
        self._filter = raw.strip().lower()
        self._sc_timer.stop()
        if on:
            if self._filter:
                self._do_sc_search()   # запрос уже набран — ищем сразу
            else:
                self._render_sc_list()
        else:
            self._refresh_list(keep_current=False)

    def _do_sc_search(self):
        if not self._sc_mode or not self._filter:
            return
        self._sc_loading = True
        self._sc_error = None
        self._render_sc_list()
        self._sc_gen = self.sc.search(self._filter)

    def _on_sc_results(self, tracks, gen):
        if not self._sc_mode or gen != self._sc_gen:
            return   # устаревший поиск
        self._sc_loading = False
        self._sc_error = None
        self._sc_results = tracks
        self._render_sc_list()
        for t in tracks:
            self.sc.artwork(t, gen)

    def _on_sc_error(self, reason, gen):
        if not self._sc_mode or gen != self._sc_gen:
            return
        self._sc_loading = False
        self._sc_error = reason
        self._sc_results = []
        self._render_sc_list()

    def _track_text_width(self):
        """Ширина под текст строки с учётом обложки и отступов."""
        vp = self.side_panel.listw.viewport().width()
        if vp < 100:   # список ещё не показан — считаем от ширины панели
            vp = self.side_width - 40
        return max(60, vp - self.cover_size - 60)

    def _track_fm(self):
        """Один QFontMetrics для всех строк (создание на каждую строку
        при перестройке списка — заметная лишняя работа)."""
        if self._item_fm is None:
            f = QFont()
            f.setPointSize(TRACK_ITEM_FONT_PT)
            self._item_fm = QFontMetrics(f)
        return self._item_fm

    def _track_item_text(self, title, artist="", suffix="", fm=None):
        """Ровно две строки: название (с «…») и автор (с «…»)."""
        fm = fm or self._track_fm()
        w = self._track_text_width()
        first = fm.elidedText(str(title or "—"), Qt.ElideRight, w)
        second = fm.elidedText(
            str(artist or "—") + suffix, Qt.ElideRight, w)
        return f"  {first}\n  {second}"

    def _render_sc_list(self):
        """Заполняет список результатами SoundCloud (или подсказкой)."""
        lw = self.side_panel.listw
        lw.clear()
        # строки списка теперь принадлежат SC — библиотечная очередь
        # обложек не должна до них дотянуться
        self._cancel_covers()

        def hint(text):
            vp = max(self.side_width - 40,
                     self.side_panel.listw.viewport().width() - 40)
            f = QFont()
            f.setPointSize(TRACK_ITEM_FONT_PT)
            short = QFontMetrics(f).elidedText(text, Qt.ElideRight, vp)
            it = QListWidgetItem("  " + short)
            it.setFlags(it.flags() & ~Qt.ItemFlag.ItemIsEnabled)
            lw.addItem(it)

        if self._sc_loading:
            hint("Ищем в SoundCloud…")
            self.side_panel.count_lbl.setText("…")
            return
        if self._sc_error:
            hint(f"Не удалось найти: {self._sc_error}")
            self.side_panel.count_lbl.setText("—")
            return
        if not self._filter:
            hint("Введите запрос — найдём треки на SoundCloud")
            self.side_panel.count_lbl.setText("0")
            return
        if not self._sc_results:
            hint("Ничего не найдено")
            self.side_panel.count_lbl.setText("0")
            return
        for t in self._sc_results:
            dur = fmt_time(t.get("duration") or 0)
            it = QListWidgetItem(self._track_item_text(
                t["title"], t.get("artist"), f" · {dur}"))
            art = self.sc.artwork_path(t)
            pm = load_cover(art, self.cover_size, TRACK_COVER_RADIUS) if art \
                else placeholder(self.cover_size, TRACK_COVER_RADIUS)
            it.setIcon(QIcon(pm))
            it.setSizeHint(QSize(0, self.row_height))
            f = it.font()
            f.setPointSize(TRACK_ITEM_FONT_PT)
            it.setFont(f)
            lw.addItem(it)
        self.side_panel.count_lbl.setText(str(len(self._sc_results)))
        if self._sc_active and self._sc_current:
            for i, t in enumerate(self._sc_results):
                if t.get("id") == self._sc_current.get("id"):
                    lw.setCurrentRow(i)
                    break

    def _sc_index_of_current(self):
        if not (self._sc_active and self._sc_current):
            return -1
        for i, t in enumerate(self._sc_results):
            if t.get("id") == self._sc_current.get("id"):
                return i
        return -1

    def _play_sc(self, row):
        """Играть трек из результатов SoundCloud: в кэше — сразу,
        иначе качаем (с показом процента) и играем локальный файл.

        Прямой стриминг не работает: CDN SoundCloud отдаёт тело обычного
        запроса только первыми ~16 КБ и «замерзает» — поэтому скачиваем
        кусками Range и играем с диска."""
        if not (0 <= row < len(self._sc_results)):
            return
        if self._ensure_playback() is None:
            return
        track = self._sc_results[row]
        self._sc_dl += 1
        token = self._sc_dl
        # гасим текущее воспроизведение, пока качается новый трек
        self.player.stop()
        self.player.setSource(QUrl())
        self.current = -1
        self._sc_active = True
        self._sc_current = track
        self._sc_meta_dur = int(track.get("duration") or 0)
        art = self.sc.artwork_path(track)
        self.player_panel.set_track(
            track["title"], track.get("artist") or "SoundCloud", art
        )
        self._request_matugen_for_cover(art)
        self._smtc_set_meta(track["title"], track.get("artist") or "SoundCloud")
        self.player_panel.set_progress(0, self._sc_meta_dur)
        if row < self.side_panel.listw.count():
            self.side_panel.listw.setCurrentRow(row)
        cached = self.sc.cached_path(track)
        if cached:
            self._start_sc_source(cached)
            return
        self.player_panel.artist_lbl.setText("Загрузка с SoundCloud… 0%")
        self.player_panel.progress.set_loading(True)   # волна движется
        self.sc.download(track, token)

    def _start_sc_source(self, path):
        self.player.setSource(QUrl.fromLocalFile(path))
        self.player.play()
        self.player_panel.progress.set_loading(False)  # волна в обычное состояние
        # загрузка закончилась — показываем артиста вместо процентов
        if self._sc_active and self._sc_current:
            artist = self._sc_current.get("artist") or "SoundCloud"
            self.player_panel.artist_lbl.setText(artist)

    def _on_sc_progress(self, pct, token):
        if token == self._sc_save:
            if self._sc_mode:
                self.side_panel.count_lbl.setText(f"{pct}%")
            return
        if token != self._sc_dl or not self._sc_active:
            return
        if self.player.source().isEmpty():
            # файл ещё не готов — показываем процент загрузки
            self.player_panel.artist_lbl.setText(
                f"Загрузка с SoundCloud… {pct}%"
            )

    def _on_sc_done(self, path, track, token):
        if token == self._sc_dl and self._sc_active \
                and self._sc_current and track.get("id") == self._sc_current.get("id"):
            self._start_sc_source(path)
        elif token == self._sc_save and self._sc_save_track \
                and track.get("id") == self._sc_save_track.get("id"):
            self._finish_save_sc(path)

    def _on_sc_failed(self, reason, token):
        if token == self._sc_dl and self._sc_active:
            self.player_panel.progress.set_loading(False)
            # источник уже сброшен: Space молчит до выбора другого трека
            self.player_panel.artist_lbl.setText(f"Не удалось загрузить: {reason}")
        elif token == self._sc_save:
            if self._sc_mode:
                self._render_sc_list()
            QMessageBox.warning(
                self, "SoundCloud", f"Не удалось скачать трек:\n{reason}"
            )

    def _on_sc_artwork(self, tid, path, gen):
        if gen != self._sc_gen:
            return
        if self._sc_mode:
            for i, t in enumerate(self._sc_results):
                if str(t.get("id")) == str(tid):
                    it = self.side_panel.listw.item(i)
                    if it is not None:
                        it.setIcon(QIcon(load_cover(
                            path, self.cover_size, TRACK_COVER_RADIUS)))
                    break
        if self._sc_active and self._sc_current \
                and str(self._sc_current.get("id")) == str(tid):
            self.player_panel.cover_lbl.set_source(load_cover(path, 400))
            self._request_matugen_for_cover(path)

    def _save_sc_track(self, row):
        """«Сохранить в библиотеку»: качаем (если надо) → диалог → add_track."""
        if not (0 <= row < len(self._sc_results)):
            return
        track = self._sc_results[row]
        self._sc_save += 1
        self._sc_save_track = track
        if self._sc_mode:
            self.side_panel.count_lbl.setText("…")
        self.sc.download(track, self._sc_save)

    def _finish_save_sc(self, path):
        track = self._sc_save_track
        self._sc_save_track = None
        if self._sc_mode:
            self._render_sc_list()
        if not track:
            return
        art = self.sc.artwork_path(track)
        dlg = TrackDialog(
            self, title=track["title"],
            artist=track.get("artist") or "", cover_path=art,
        )
        if dlg.exec() != QDialog.DialogCode.Accepted:
            return
        vals = dlg.values()
        cover_src = None if vals["remove_cover"] else vals["cover"]
        # даём файлу нормальное имя (в кэше он лежит как «123456.m4a»)
        ext = os.path.splitext(path)[1] or ".mp3"
        nice = re.sub(r'[\\/:*?"<>|]', "", vals["title"]).strip() or str(track.get("id"))
        staged = os.path.join(tempfile.gettempdir(), f"{nice}{ext}")
        try:
            shutil.copyfile(path, staged)
            src = staged
        except OSError:
            src = path
        new_path = self.library.prepare_file(src)
        self.library.add_track(new_path, vals["title"], vals["artist"], cover_src)
        for tmp in (staged,):
            if tmp != path and os.path.exists(tmp):
                try:
                    os.remove(tmp)
                except OSError:
                    pass
        # трек встал наверх списка — индексы играющего сместились
        if self.current >= 0:
            self.current += 1
        self._recent = [i + 1 for i in self._recent]
        # состав изменился — рандомный цикл строим заново
        self._shuffle_order = []
        self._shuffle_pos = -1
        if not self._sc_mode:
            self._refresh_list(keep_current=self.current >= 0)
        QMessageBox.information(
            self, "Готово", f"«{vals['title']}» сохранён в библиотеку."
        )

    def _open_sc_page(self, row):
        if not (0 <= row < len(self._sc_results)):
            return
        url = self._sc_results[row].get("permalink") or ""
        if url:
            QDesktopServices.openUrl(QUrl(url))

    def _row_to_index(self, row):
        """Номер строки списка == индекс в библиотеке: элементы создаются
        по одному на трек и никогда не переупорядочиваются, а фильтр лишь
        прячет строки (hidden rows сохраняют свой row)."""
        if 0 <= row < len(self.library.tracks):
            return row
        return -1

    def _refresh_list(self, keep_current=True):
        """Полная перестройка элементов (состав библиотеки или размер
        обложек). Для поиска используется _apply_library_filter — он
        прячет строки и не пересоздаёт список."""
        self._rebuild_library_items(keep_current=keep_current)

    def _rebuild_library_items(self, keep_current=True):
        lw = self.side_panel.listw
        self._cancel_covers()
        lw.clear()
        fm = self._track_fm()
        for t in self.library.tracks:
            it = QListWidgetItem(
                self._track_item_text(t["title"], t.get("artist"), fm=fm))
            cover = t.get("cover")
            # Сразу ставим лёгкую заглушку; настоящую обложку подгрузим
            # лениво, когда строка попадёт в область видимости.
            it.setIcon(QIcon(placeholder(self.cover_size, TRACK_COVER_RADIUS)))
            it.setData(COVER_DONE_ROLE, not cover)
            it.setSizeHint(QSize(0, self.row_height))
            f = it.font()
            f.setPointSize(TRACK_ITEM_FONT_PT)
            it.setFont(f)
            lw.addItem(it)
        self._apply_library_filter()
        if keep_current and 0 <= self.current < lw.count() \
                and not lw.isRowHidden(self.current):
            lw.setCurrentRow(self.current)

    def _apply_library_filter(self):
        """Быстрый фильтр без пересоздания элементов: прячет строки,
        не совпадающие с self._filter. 2000 строк — порядка миллисекунд."""
        lw = self.side_panel.listw
        q = self._filter
        total = len(self.library.tracks)
        shown = 0
        lw.setUpdatesEnabled(False)
        try:
            for row, t in enumerate(self.library.tracks):
                hit = (not q) \
                    or (q in (t.get("title") or "").lower()) \
                    or (q in (t.get("artist") or "").lower())
                lw.setRowHidden(row, not hit)
                if hit:
                    shown += 1
        finally:
            lw.setUpdatesEnabled(True)
        # Старая реализация пересоздавала элементы (clear/addItem), и скролл
        # всегда возвращался наверх. Скрытие строк сохраняет значение
        # скроллбара — без явного сброса глубокий скролл + новый запрос
        # показывал бы хвост результатов вместо первых совпадений.
        lw.verticalScrollBar().setValue(0)
        self.side_panel.count_lbl.setText(
            f"{shown}/{total}" if q else str(total))
        # только что показанные строки могут нуждаться в обложках
        self._schedule_visible_covers()

    # ---------------- ленивая загрузка обложек ----------------
    def _cancel_covers(self):
        """Сбрасывает очередь фоновой подгрузки (при любой перестройке
        списка строки получают новый смысл)."""
        self._cover_queue = []
        self._cover_queued = set()
        timer = getattr(self, "_cover_timer", None)
        if timer is not None:
            timer.stop()

    def _visible_row_range(self):
        """Диапазон row, пересекающий вьюпорт (+overscan в 6 строк).

        Нижнюю границу нельзя брать одной пробой у нижнего края: когда
        результатов мало или это последняя страница, точка попадает в
        пустую область и indexAt возвращает -1. Поэтому пробуем несколько
        точек и подстраховываемся оценкой по высоте строки; диапазон
        всегда возвращаем согласованным (lo <= hi).
        """
        lw = self.side_panel.listw
        n = lw.count()
        if n <= 0:
            return 0, -1
        vp = lw.viewport()
        h = max(10, vp.height())
        top = lw.indexAt(QPoint(8, 8)).row()
        if top < 0:
            top = 0
        bottom = -1
        for y in (h - 8, int(h * 0.75), h // 2, 40):
            r = lw.indexAt(QPoint(8, max(4, y))).row()
            if r > bottom:
                bottom = r
        if bottom < 0:
            row_h = max(1, self.row_height)
            bottom = min(n - 1, top + max(1, h // row_h))
        bottom = max(bottom, min(n - 1, top))
        lo = max(0, top - 6)
        hi = min(n - 1, bottom + 6)
        if hi < lo:
            hi = lo
        return lo, hi

    def _schedule_visible_covers(self, *args):
        """Ставит в очередь обложки строк, видимых сейчас во вьюпорте."""
        if getattr(self, "_sc_mode", False):
            return
        if not hasattr(self, "side_panel"):
            return
        lw = self.side_panel.listw
        if lw.count() == 0 or not lw.isVisible():
            return
        lo, hi = self._visible_row_range()
        if hi < lo:
            return
        rows = [r for r in range(lo, hi + 1) if not lw.isRowHidden(r)]
        self._enqueue_cover_rows(rows, priority=True)

    def _enqueue_cover_rows(self, rows, priority=False):
        lw = self.side_panel.listw
        fresh = []
        for r in rows:
            if not (0 <= r < len(self.library.tracks)) or r in self._cover_queued:
                continue
            it = lw.item(r)
            if it is None or it.data(COVER_DONE_ROLE) is True:
                continue
            fresh.append(r)
        if not fresh:
            return
        if priority:
            head = set(fresh)
            self._cover_queue = fresh + [
                r for r in self._cover_queue if r not in head]
        else:
            self._cover_queue.extend(fresh)
        self._cover_queued.update(fresh)
        if not self._cover_timer.isActive():
            self._cover_timer.start()

    def _pump_covers(self):
        """Обрабатывает очередь обложек небольшими порциями по времени,
        чтобы декодирование не занимало GUI-поток надолго."""
        if self._sc_mode:
            self._cancel_covers()
            return
        lw = self.side_panel.listw
        budget_s = 0.012
        start = time.perf_counter()
        while self._cover_queue:
            if time.perf_counter() - start > budget_s:
                break
            r = self._cover_queue.pop(0)
            self._cover_queued.discard(r)
            if not (0 <= r < len(self.library.tracks)):
                continue
            it = lw.item(r)
            if it is None or it.data(COVER_DONE_ROLE) is True:
                continue
            if lw.isRowHidden(r):
                continue  # показана — вернём в очередь через _schedule
            cover = self.library.tracks[r].get("cover")
            if cover:
                pm = load_cover(cover, self.cover_size, TRACK_COVER_RADIUS)
                it.setIcon(QIcon(pm))
            it.setData(COVER_DONE_ROLE, True)
        if not self._cover_queue:
            self._cover_timer.stop()

    # ================= Контекстное меню =================
    def _context_menu(self, pos):
        item = self.side_panel.listw.itemAt(pos)
        if item is None:
            return
        lw = self.side_panel.listw
        if self._sc_mode:
            row = lw.row(item)
            if not (0 <= row < len(self._sc_results)):
                return   # подсказка/заглушка
            menu = QMenu(self)
            act_play = menu.addAction("Играть")
            act_save = menu.addAction("Сохранить в библиотеку…")
            menu.addSeparator()
            act_open = menu.addAction("Открыть на SoundCloud")
            chosen = menu.exec(lw.mapToGlobal(pos))
            if chosen == act_play:
                self._play_sc(row)
            elif chosen == act_save:
                self._save_sc_track(row)
            elif chosen == act_open:
                self._open_sc_page(row)
            return
        row = self._row_to_index(lw.row(item))
        if row < 0:
            return
        menu = QMenu(self)
        act_play = menu.addAction("Играть")
        act_edit = menu.addAction("Изменить…")
        menu.addSeparator()
        act_del = menu.addAction("Удалить")
        act_del.setIcon(icon_trash(COLORS["danger"], 18))
        chosen = menu.exec(self.side_panel.listw.mapToGlobal(pos))
        if chosen == act_play:
            self._play_index(row)
        elif chosen == act_edit:
            self._edit_track(row)
        elif chosen == act_del:
            self._delete_track(row)

    # ================= Добавление =================
    # расширения, которые плеер умеет играть (единый список для фильтра
    # диалога и для ручной проверки — чтобы .py/.zip не проскочили)
    AUDIO_EXTS = (".mp3", ".wav", ".flac", ".m4a", ".aac", ".ogg", ".wma")

    def _add_tracks(self):
        files, _ = QFileDialog.getOpenFileNames(
            self, "Выбрать аудиофайлы", "",
            "Аудиофайлы (*.mp3 *.wav *.flac *.m4a *.aac *.ogg *.wma)",
        )
        if not files:
            return
        good = [f for f in files
                if os.path.splitext(f)[1].lower() in self.AUDIO_EXTS]
        if len(good) != len(files):
            QMessageBox.warning(
                self, "Это не музыка",
                "Плеер принимает только аудиофайлы:\n"
                "mp3, wav, flac, m4a, aac, ogg, wma.\n\n"
                "Выбранные не-аудиофайлы пропущены.",
            )
        files = good
        if not files:
            return
        first_new = None
        batch_at = 0        # новые треки встают в верхнюю часть списка
        for path in files:
            # копируем файл в папку плеера — оригинал можно удалить из загрузок
            path = self.library.prepare_file(path)
            title, artist = read_tags(path)
            if not title:
                title = os.path.splitext(os.path.basename(path))[0]
            embedded = extract_embedded_cover(path)
            tmp_cover = save_temp_image(embedded) if embedded else None

            dlg = TrackDialog(self, title=title, artist=artist or "", cover_path=tmp_cover)
            if dlg.exec() != QDialog.DialogCode.Accepted:
                if tmp_cover and os.path.exists(tmp_cover):
                    try:
                        os.remove(tmp_cover)
                    except Exception:
                        pass
                continue
            vals = dlg.values()
            cover_src = None if vals["remove_cover"] else vals["cover"]
            idx = self.library.add_track(
                path, vals["title"], vals["artist"], cover_src, at=batch_at
            )
            batch_at += 1
            if first_new is None:
                first_new = idx
            if tmp_cover and os.path.exists(tmp_cover):
                try:
                    os.remove(tmp_cover)
                except Exception:
                    pass
        if first_new is not None:
            # новые треки встали наверх — индексы сместились
            if self.current >= 0:
                self.current += batch_at
            self._recent = [i + batch_at for i in self._recent]
            # состав списка изменился — рандомный цикл строим заново
            self._shuffle_order = []
            self._shuffle_pos = -1
        self._refresh_list(keep_current=self.current >= 0)
        if first_new is not None and self.current < 0:
            self._play_index(first_new)

    # ================= Редактирование и удаление =================
    def _edit_track(self, row):
        if not (0 <= row < len(self.library.tracks)):
            return
        t = self.library.tracks[row]
        dlg = TrackDialog(
            self, mode="edit",
            title=t["title"], artist=t.get("artist", ""),
            cover_path=t.get("cover"),
        )
        if dlg.exec() != QDialog.DialogCode.Accepted:
            return
        vals = dlg.values()
        self.library.update_track(
            row, vals["title"], vals["artist"],
            vals["cover"], vals["remove_cover"],
        )
        self._refresh_list()
        if row == self.current:
            nt = self.library.tracks[row]
            self.player_panel.set_track(nt["title"], nt["artist"], nt.get("cover"))
            self._request_matugen_for_cover(nt.get("cover"))

    def _delete_track(self, row):
        if not (0 <= row < len(self.library.tracks)):
            return
        t = self.library.tracks[row]

        # диалог: убрать из библиотеки + опционально удалить файл с диска
        box = QMessageBox(self)
        box.setIcon(QMessageBox.Icon.Question)
        box.setWindowTitle("Удалить трек")
        box.setText(f"Убрать «{t['title']}» из библиотеки?")
        cb = QCheckBox(box)
        # копия в папке плеера — удаляем по умолчанию; чужой оригинал — нет
        in_player = (
            os.path.dirname(os.path.abspath(t.get("file") or "")).lower()
            == str(self.library.music_dir).lower()
        )
        shared = any(
            i != row and os.path.abspath(o.get("file") or "")
            == os.path.abspath(t.get("file") or "")
            for i, o in enumerate(self.library.tracks)
        )
        if shared:
            # файлом пользуется другой трек — удалять его нельзя
            cb.setText("Также удалить файл с диска (недоступно: используется другим треком)")
            cb.setEnabled(False)
        else:
            cb.setText(
                "Также удалить файл из папки плеера" if in_player
                else "Также удалить файл с диска"
            )
            cb.setChecked(in_player)
        box.setCheckBox(cb)
        box.setStandardButtons(
            QMessageBox.StandardButton.Yes | QMessageBox.StandardButton.No
        )
        box.button(QMessageBox.StandardButton.Yes).setText("Да")
        box.button(QMessageBox.StandardButton.No).setText("Нет")
        box.setDefaultButton(QMessageBox.StandardButton.No)
        if box.exec() != QMessageBox.StandardButton.Yes:
            return
        delete_file = cb.isChecked()

        player_ready = self.player is not None
        was_playing = (
            row == self.current and player_ready
            and self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState
        )
        if self.current == row:
            if player_ready:
                self.player.stop()
                self.player.setSource(QUrl())
            self.current = -1
            self.player_panel.set_track("Ничего не играет", "—", None)
            self._matugen_last_source = None
            self.player_panel.set_progress(0, 0)
        elif self.current > row:
            self.current -= 1

        self.library.remove_track(row, delete_file=delete_file)
        # индексы сместились — рандомный цикл строим заново
        self._shuffle_order = []
        self._shuffle_pos = -1
        self._refresh_list(keep_current=False)
        if was_playing and 0 <= self.current < len(self.library.tracks):
            self._play_index(self.current)

    # ================= Воспроизведение =================
    def _on_double_click(self, item):
        if self._sc_mode:
            self._play_sc(self.side_panel.listw.row(item))
            return
        row = self._row_to_index(self.side_panel.listw.row(item))
        if row >= 0:
            self._play_index(row)

    def _play_index(self, idx):
        if not (0 <= idx < len(self.library.tracks)):
            return
        if self._ensure_playback() is None:
            return
        # играем локальный трек — отложенная загрузка из SC отменяется
        self._sc_dl += 1
        self._sc_active = False
        self._sc_current = None
        # волна «загрузки» относится только к качающемуся SC-треку:
        # перешли на локальный — возвращаем обычный вид (иначе она
        # продолжает бежать по всей длине, пока тот качается в фоне)
        self.player_panel.progress.set_loading(False)
        t = self.library.tracks[idx]
        self.current = idx
        # shuffle: запоминаем позицию трека внутри рандомного цикла,
        # чтобы «следующий» шёл по порядку цикла, а не повторял случайный
        if self.shuffle:
            self._ensure_shuffle_order(anchor=idx)
            if idx in self._shuffle_order:
                self._shuffle_pos = self._shuffle_order.index(idx)
        # два последних сыгранных трека — чтобы новый цикл не начинался
        # с только что звучавшего
        self._recent.append(idx)
        if len(self._recent) > 2:
            del self._recent[:-2]
        self.player.setSource(QUrl.fromLocalFile(t["file"]))
        self.player.play()
        self.player_panel.set_track(t["title"], t["artist"], t.get("cover"))
        self._request_matugen_for_cover(t.get("cover"))
        self._smtc_set_meta(t["title"], t["artist"])
        lw = self.side_panel.listw
        if 0 <= idx < lw.count() and not lw.isRowHidden(idx):
            lw.setCurrentRow(idx)

    def _toggle_play(self):
        if self._ensure_playback() is None:
            return
        if self._sc_active:
            if self.player.source().isEmpty():
                return   # трек ещё качается или загрузка не удалась
            if self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
                self.player.pause()
            else:
                self.player.play()
            return
        if self.current < 0:
            if self.library.tracks:
                self._play_index(0)
            return
        if self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
            self.player.pause()
        else:
            self.player.play()

    def _ensure_shuffle_order(self, anchor=None):
        """Строит рандомный цикл под текущий состав списка.

        anchor — трек, с которого должен начинаться цикл: он встаёт на
        ПЕРВУЮ позицию. Иначе цикл оказался бы обрывочным (текущий трек
        вставал бы в середину перестановки, играло 1–2 трека и цикл
        «заканчивался») — из-за этого треки и повторялись.
        """
        n = len(self.library.tracks)
        if len(self._shuffle_order) == n:
            return
        order = list(range(n))
        random.shuffle(order)
        if anchor is not None and 0 <= anchor < n:
            order.remove(anchor)
            order.insert(0, anchor)
        self._shuffle_order = order
        self._shuffle_pos = -1

    def _reshuffle(self, avoid=None):
        """Новый рандомный проход по ВСЕМУ списку: каждый трек ровно
        один раз (повторов внутри цикла нет). avoid — трек(и), с которых
        новый цикл начинать нельзя (недавно сыгранные)."""
        n = len(self.library.tracks)
        order = list(range(n))
        random.shuffle(order)
        if avoid and n > 1:
            bad = set(avoid) if isinstance(avoid, (list, tuple, set)) else {avoid}
            bad = {i for i in bad if 0 <= i < n}
            # отодвигаем «недавно сыгранные» с первой позиции цикла
            for i, v in enumerate(order):
                if v not in bad:
                    if i:
                        order[0], order[i] = order[i], order[0]
                    break
        self._shuffle_order = order
        self._shuffle_pos = -1

    def _next(self):
        if self._sc_active:
            n = len(self._sc_results)
            if not n:
                return
            i = self._sc_index_of_current()
            self._play_sc(0 if i < 0 else (i + 1) % n)
            return
        n = len(self.library.tracks)
        if not n:
            return
        if self.shuffle:
            if len(self._shuffle_order) != n or self._shuffle_pos + 1 >= n:
                # весь список прослушан — начинаем новый рандомный цикл;
                # он не стартует с двух последних сыгранных треков
                self._reshuffle(avoid=list(self._recent))
            self._shuffle_pos += 1
            nxt = self._shuffle_order[self._shuffle_pos]
        else:
            nxt = self.current + 1
            if nxt >= n:
                nxt = 0
        self._play_index(nxt)

    def _prev(self):
        if self._ensure_playback() is None:
            return
        if self.player.position() > 3000:
            self.player.setPosition(0)
            return
        if self._sc_active:
            n = len(self._sc_results)
            if not n:
                return
            i = self._sc_index_of_current()
            self._play_sc(n - 1 if i <= 0 else i - 1)
            return
        n = len(self.library.tracks)
        if not n:
            return
        if self.shuffle:
            if len(self._shuffle_order) != n:
                # свежий цикл: текущий трек — первый, «назад» уходит
                # в конец этого же цикла (не в новый)
                self._ensure_shuffle_order(anchor=self.current)
            if 0 <= self.current < n and self.current in self._shuffle_order:
                self._shuffle_pos = self._shuffle_order.index(self.current)
            if self._shuffle_pos < 0:
                prv = n - 1   # ничего не играет — берём последний трек цикла
            else:
                prv = self._shuffle_pos - 1 if self._shuffle_pos > 0 else n - 1
            self._play_index(self._shuffle_order[prv])
        else:
            prv = self.current - 1
            if prv < 0:
                prv = n - 1
            self._play_index(prv)

    def _toggle_shuffle(self):
        self.shuffle = not self.shuffle
        if self.shuffle:
            # свежий рандомный цикл начнётся со следующего «вперёд»
            self._shuffle_order = []
            self._shuffle_pos = -1
        self.player_panel.set_shuffle(self.shuffle)

    def _toggle_repeat(self):
        self.repeat = not self.repeat
        self.player_panel.set_repeat(self.repeat)

    def _on_volume(self, v):
        self.player_panel.vol_val.setText(str(v))
        # двигаешь слайдер — снимаешь mute автоматически
        if self._muted and v > 0:
            self._muted = False
            self.player_panel.set_muted(False)
        self._apply_volume()

    def _toggle_mute(self):
        """Клик по иконке громкости — звук пропадает полностью / возвращается."""
        self._muted = not self._muted
        self.player_panel.set_muted(self._muted)
        self._apply_volume()

    def _seek_start(self):
        """Ползунок взяли в руки — если играло, ставим на паузу."""
        if self.player is None:
            self._resume_after_seek = False
            return
        self._resume_after_seek = (
            self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState
        )
        if self._resume_after_seek:
            self.player.pause()

    def _seek_end(self):
        """Ползунок отпустили — если до этого играло, продолжаем."""
        if self._resume_after_seek and self.player is not None:
            self._resume_after_seek = False
            self.player.play()
        # перемотка могла быть мельче порога троттлинга, а на паузе тиков
        # позиции больше нет — проталкиваем новую позицию в системный виджет
        if self.player is not None:
            self._sync_timeline(force=True)

    def _apply_volume(self):
        v = 0 if self._muted else int(self.player_panel.vol_slider.value())
        # аудио-бэкенд создаётся отложенно — до него громкость только в слайдере
        if self.audio is not None:
            self.audio.setVolume(v / 100.0)
        # Linux/MPRIS: отдаём громкость в системный виджет плеера
        smtc = getattr(self, "_smtc", None)
        if smtc is not None and hasattr(smtc, "set_volume"):
            try:
                smtc.set_volume(v / 100.0)
            except Exception:
                pass

    def _on_external_volume(self, value):
        """Громкость поменяли из системного виджета (MPRIS/playerctl)."""
        self.player_panel.vol_slider.setValue(
            max(0, min(100, round(value * 100)))
        )

    # ================= Сигналы плеера =================
    def _display_duration(self):
        """Длительность для волны: у SC-треков берём метаданные
        (для склеенных HLS-mp3 плеер иногда оценивает её неверно)."""
        if self._sc_active and self._sc_meta_dur:
            return self._sc_meta_dur
        return self.player.duration()

    def _on_position(self, pos):
        dur = self._display_duration()
        # прогресс-бар и время обновляем на каждый тик (плавно)
        self.player_panel.set_progress(pos, dur)
        # а вот системный таймлайн (COM/D-Bus) — не чаще ~1 Гц
        self._sync_timeline(pos, dur)

    def _sync_timeline(self, pos=None, dur=None, force=False):
        """Обновляет позицию в SMTC/MPRIS с троттлингом.

        Прогресс в самом приложении обновляется отдельно и всегда плавно;
        системным виджетам достаточно ~1 обновления в секунду, а на Windows
        каждый update_timeline — это несколько COM-вызовов.
        """
        smtc = self._smtc
        if smtc is None:
            return
        if pos is None:
            pos = self.player.position() if self.player is not None else 0
        if dur is None:
            dur = self._display_duration() if self.player is not None else 0
        pos = max(0, int(pos or 0))
        dur = max(0, int(dur or 0))
        last_pos, last_dur = self._tl_last_pos, self._tl_last_dur
        jumped = last_pos is None or pos < last_pos \
            or abs(pos - last_pos) >= TIMELINE_PUSH_MIN_MS
        dur_changed = dur != last_dur
        if not (force or jumped or dur_changed):
            return
        try:
            smtc.update_timeline(pos, dur)
        except Exception:
            pass
        self._tl_last_pos = pos
        self._tl_last_dur = dur

    def _on_duration(self, dur):
        self.player_panel.set_progress(
            self.player.position(), self._display_duration()
        )
        self._sync_timeline(force=True)

    def _on_smtc_button(self, btn):
        """Кнопки из системных медиа-контролов (Play/Pause/Next/Previous).

        Вызывается из D-Bus/системного потока через queued-сигнал.
        btn: 0 play, 1 pause, 2 toggle, 3 stop, 6 next, 7 prev, 8 raise.
        """
        # Поднимаем аудио-бэкенд лениво: команда могла прийти до первого play.
        player = self._ensure_playback()
        if btn == 8:    # Raise — не требует плеера
            self.showNormal()
            self.raise_()
            self.activateWindow()
            return
        if player is None:
            return
        st = player.playbackState()
        playing = st == QMediaPlayer.PlaybackState.PlayingState
        if btn == 0:      # Play
            if not playing:
                self._toggle_play()
        elif btn == 1:    # Pause
            if playing:
                player.pause()
        elif btn == 2:    # PlayPause (MPRIS — toggle / media key)
            self._toggle_play()
        elif btn == 3:    # Stop
            player.stop()
        elif btn == 6:    # Next
            self._next()
        elif btn == 7:    # Previous
            self._prev()

    def _smtc_set_meta(self, title, artist):
        """Метаданные трека в системные медиа-контролы."""
        if self._smtc is None:
            return
        try:
            self._smtc.set_metadata(title, artist)
            self._sync_timeline(force=True)
        except Exception:
            pass

    def _on_state(self, state):
        playing = state == QMediaPlayer.PlaybackState.PlayingState
        self.player_panel.set_playing(playing)
        _set_playing_priority(playing)
        if self._smtc is not None:
            try:
                self._smtc.set_status(playing)
                self._sync_timeline(force=True)
            except Exception:
                pass

    def _on_media_status(self, status):
        if status == QMediaPlayer.MediaStatus.EndOfMedia:
            if self._sc_active:
                # конец трека из SoundCloud — идём дальше по результатам
                if self.repeat:
                    i = self._sc_index_of_current()
                    if i >= 0:
                        self._play_sc(i)
                elif self.gapless:
                    self._next()
                else:
                    self.player_panel.set_playing(False)
                return
            n = len(self.library.tracks)
            if self.repeat and n:
                if self.shuffle:
                    # продолжаем рандомный цикл (когда все прослушаны —
                    # начнётся новый, повторы разрешены)
                    self._next()
                else:
                    self._play_index(self.current)
            elif self.gapless:
                if self.shuffle or (0 <= self.current < n - 1):
                    self._next()
                else:
                    self.player_panel.set_playing(False)
            else:
                self.player_panel.set_playing(False)

    def _on_error(self, *args):
        msg = self.player.errorString()
        if not msg:
            return
        if self._sc_active:
            # вместо модалки — строка под названием (трек из сети)
            self.player_panel.artist_lbl.setText(f"Ошибка: {msg}")
            return
        QMessageBox.warning(self, "Ошибка воспроизведения",
                            f"Не удалось проиграть файл:\n{msg}")

    # ================= Динамический M3 (matugen) =================
    def _request_matugen_for_cover(self, cover_path):
        """Фоново получить M3-токены из обложки (matugen) с кэшем по хешу."""
        if not cover_path or not isinstance(cover_path, str) or not os.path.exists(cover_path):
            return
        if cover_path == self._matugen_last_source:
            return
        self._matugen_last_source = cover_path
        self._matugen_req += 1
        req = self._matugen_req

        def worker():
            try:
                tokens = tokens_from_image(cover_path)
            except Exception:
                tokens = None
            try:
                self._matugen_bridge.tokensReady.emit(tokens, req)
            except Exception:
                pass

        threading.Thread(target=worker, daemon=True).start()

    def _on_matugen_tokens(self, tokens, req):
        """Применить токены matugen (если это актуальный запрос)."""
        if req != self._matugen_req:
            return
        if not isinstance(tokens, dict):
            return
        # Не перебиваем явный пользовательский выбор цвета.
        accent_hex = str(self.settings.get("accent_hex") or "")
        accent_idx = int(self.settings.get("accent") or 0)
        if accent_hex or accent_idx != 0:
            return
        try:
            apply_scheme_tokens(tokens)
            # Пересчитать производные от primary, сохранив динамические поверхности.
            primary = tokens.get("primary", COLORS.get("primary"))
            on_primary = tokens.get("on_primary") or on_color_for(primary)
            # Сначала применяем поверхности из matugen, затем аккуратно обновляем accent-производные.
            base = dict(COLORS)
            set_accent(primary, on_primary)
            # Вернём surface-роли из matugen, если они были.
            for k in ("bg", "surface", "surface_container_lowest", "surface_container_low",
                      "surface_container", "surface_container_high", "surface_container_highest",
                      "surface_variant", "outline", "outline_variant", "text", "text_secondary"):
                if k in tokens:
                    COLORS[k] = tokens[k]
            refresh_app(QApplication.instance())
            playing = self.player is not None and \
                self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState
            self.player_panel.recolor(playing)
            self.side_panel.add_btn.setIcon(icon_plus(COLORS["on_primary"], 18))
            self.side_panel.settings_btn.setIcon(icon_gear(COLORS["text"], 20))
            self.top_bar.menu_btn.setIcon(icon_menu(COLORS["text"], 24))
            self.side_panel.listw.update()
        except Exception:
            # Любая ошибка динамики не должна ломать UI.
            pass

    # ================= Настройки =================
    def _open_settings(self):
        if self._drawer is None:
            self._drawer = SettingsDrawer(
                self,
                on_apply=self._apply_settings,
                on_accent=self._accent_changed,
                on_cover_size=self._preview_cover_size,
            )
        accent_idx = int(self.settings.get("accent"))
        accent_hex = str(self.settings.get("accent_hex") or "")
        self._drawer.set_values(self.gapless, self.remember, accent_idx,
                                accent_hex, self.cover_size)
        self._drawer.open_drawer()

    def _preview_cover_size(self, size):
        """Живой предпросмотр размера обложек во время настройки.

        Перетаскивание слайдера шлёт значение на каждый пиксель —
        пересобирать список с новым размером на каждый тик дорого
        (декодирование обложек под новый размер). Перезапускаем дебаунс
        и применяем размер, когда пользователь остановился."""
        size = max(TRACK_COVER_MIN, min(TRACK_COVER_MAX, int(size)))
        self._pending_cover_size = size
        self._size_timer.start()

    def _apply_cover_size(self):
        """Собственно применение размера обложек (после дебаунса)."""
        size = self._pending_cover_size
        if size == self.cover_size:
            return
        self.cover_size = size
        self.row_height = _row_height_for(size)
        lw = self.side_panel.listw
        lw.setIconSize(QSize(size, size))
        self.side_panel.cover_size = size
        vbar = lw.verticalScrollBar()
        scroll = vbar.value()
        if self._sc_mode:
            self._render_sc_list()
        else:
            self._refresh_list()
        vbar.setValue(scroll)

    def _apply_settings(self, vals):
        self.gapless = vals["gapless"]
        self.remember = vals["remember"]
        self.settings.set("gapless", self.gapless, save=False)
        self.settings.set("remember", self.remember, save=False)
        self.settings.set("cover_size", int(vals.get("cover_size", self.cover_size)),
                          save=False)
        self.settings.save()

    def _accent_changed(self, idx, hexv=""):
        # idx >= 0 — пресет из ACCENTS; idx == -1 — свой цвет из палитры
        if idx >= 0:
            self.settings.set("accent", idx, save=False)
            self.settings.set("accent_hex", "", save=False)
        else:
            self.settings.set("accent_hex", hexv or "", save=False)
        self.settings.save()
        playing = self.player is not None and \
            self.player.playbackState() == QMediaPlayer.PlaybackState.PlayingState
        self.player_panel.recolor(playing)
        # кнопки боковой панели / верхней панели
        self.side_panel.add_btn.setIcon(icon_plus(COLORS["on_primary"], 18))
        self.side_panel.settings_btn.setIcon(icon_gear(COLORS["text"], 20))
        self.top_bar.menu_btn.setIcon(icon_menu(COLORS["text"], 24))
        self.side_panel.listw.update()

    def closeEvent(self, event):
        # останавливаем отложенные таймеры, чтобы они не сработали на
        # уже закрывающемся окне
        for name in ("_playback_timer", "_size_timer", "_cover_timer", "_sc_timer"):
            t = getattr(self, name, None)
            if t is not None:
                try:
                    t.stop()
                except Exception:
                    pass
        if self._smtc is not None:
            try:
                self._smtc.close()
            except Exception:
                pass
        if getattr(self, "media_keys", None) is not None:
            self.media_keys.stop()
        # громкость запоминаем только если включена соответствующая настройка
        if self.remember:
            self.settings.set(
                "volume", int(self.player_panel.vol_slider.value()), save=False)
        self.settings.save()
        super().closeEvent(event)


def run():
    from theme import apply_theme, on_color_for
    store = SettingsStore()
    # свой цвет из палитры имеет приоритет над пресетом
    accent_hex = store.get("accent_hex")
    if isinstance(accent_hex, str) and re.fullmatch(r"#[0-9A-Fa-f]{6}", accent_hex):
        set_accent(accent_hex, on_color_for(accent_hex))
    else:
        accent_idx = store.get("accent")
        if isinstance(accent_idx, int) and 0 <= accent_idx < len(ACCENTS):
            _n, primary, on = ACCENTS[accent_idx]
            set_accent(primary, on)

    app = QApplication(sys.argv)
    app.setApplicationName("Pixel Player")
    app.setOrganizationName("PixelPlayer")
    # Wayland/X11: связываем окно с .desktop-файлом — от этого зависят
    # иконка в доке и сопоставление с MPRIS-сервисом.
    app.setDesktopFileName("pixelplayer")
    app.setWindowIcon(QIcon(pixel_icon(64)))

    # Регистрация шрифтов (Google Sans Flex + Material Symbols) с fallback.
    try:
        register_ui_fonts()
    except Exception:
        pass
    fam = ui_font_family()
    if fam:
        app.setFont(QFont(fam, 10))
    else:
        app.setFont(QFont("Segoe UI", 10))

    apply_theme(app)
    win = MainWindow(store)
    win.show()
    # Все долгоживущие объекты уже созданы — замораживаем поколения GC,
    # чтобы случайные сборки мусора не вызывали микро-подвисания.
    try:
        import gc
        gc.freeze()
    except Exception:
        pass
    return app.exec()


if __name__ == "__main__":
    sys.exit(run())
