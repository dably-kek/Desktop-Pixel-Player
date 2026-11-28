"""Глобальные медиа-клавиши: работают, когда плеер не в фокусе или свёрнут.

Space и стрелки остаются локальными (QShortcut в окне) — иначе пробел и
стрелки ломали бы набор текста в других программах. Здесь регистрируются
только системные медиа-клавиши: ▶/⏸, следующий, предыдущий.

Реализация: pynput (низкоуровневый хук клавиатуры, без администратора).
Слушатель живёт в отдельном потоке, поэтому сигналы переводятся в GUI-поток
автоматически (queued connection).
"""

from PySide6.QtCore import QObject, Signal


class GlobalMediaKeys(QObject):
    """Системные медиа-клавиши → сигналы плеера."""

    play_pause = Signal()
    next_track = Signal()
    prev_track = Signal()

    def __init__(self, parent=None):
        super().__init__(parent)
        self._listener = None
        self.available = False
        try:
            from pynput import keyboard
        except Exception:
            return   # pynput недоступен — просто без глобальных клавиш
        try:
            self._listener = keyboard.GlobalHotKeys({
                "<media_play_pause>": self._emit_play_pause,
                "<media_next>": self.next_track.emit,
                "<media_previous>": self.prev_track.emit,
            })
            self._listener.start()   # неблокирующий фоновый поток хуков
            self.available = True
        except Exception:
            self._listener = None

    def _emit_play_pause(self):
        self.play_pause.emit()

    def stop(self):
        if self._listener is not None:
            try:
                self._listener.stop()
            except Exception:
                pass
            self._listener = None
            self.available = False
