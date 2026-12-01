import json
import os
import shutil
import tempfile
import uuid

import mutagen
from mutagen.flac import FLAC
from mutagen.id3 import ID3
from mutagen.mp4 import MP4

from utils import load_cover


def _ext_for(data: bytes) -> str:
    if data[:3] == b"\xff\xd8\xff":
        return ".jpg"
    if data[:8] == b"\x89PNG\r\n\x1a\n":
        return ".png"
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return ".webp"
    return ".img"


def save_temp_image(data: bytes) -> str:
    ext = _ext_for(data)
    fd, path = tempfile.mkstemp(suffix=ext, prefix="mp_cover_")
    with os.fdopen(fd, "wb") as f:
        f.write(data)
    return path


def extract_embedded_cover(path: str):
    try:
        mf = mutagen.File(path)
        if mf is None:
            return None
        if isinstance(mf, FLAC) and mf.pictures:
            return mf.pictures[0].data
        tags = mf.tags
        if tags is None:
            return None
        try:
            apics = tags.getall("APIC")
            if apics:
                return apics[0].data
        except Exception:
            pass
        try:
            if "covr" in tags and tags["covr"]:
                return bytes(tags["covr"][0])
        except Exception:
            pass
        try:
            if "metadata_block_picture" in tags:
                import base64
                from mutagen.flac import Picture
                pic = Picture(base64.b64decode(tags["metadata_block_picture"][0]))
                return pic.data
        except Exception:
            pass
    except Exception:
        return None
    return None


def read_tags(path: str):
    title = artist = None
    try:
        mf = mutagen.File(path, easy=True)
        if mf and mf.tags:
            t = mf.tags.get("title")
            a = mf.tags.get("artist")
            if t:
                title = t[0] if isinstance(t, list) else t
            if a:
                artist = a[0] if isinstance(a, list) else a
    except Exception:
        pass
    return title, artist


def read_duration(path: str) -> int:
    """Длительность в мс.

    У некоторых MP3 (например, спед-ап треков) заголовок Xing врёт:
    пишет 97 секунд, хотя в файле 30 секунд звука. Тогда плеер на
    конце прыгает на «середину» шкалы и переключает трек.
    Для CBR/среднего битрейта длительность можно проверить по размеру
    файла — если расхождение большое, доверяем размеру.
    """
    try:
        mf = mutagen.File(path)
        # MP3 без тегов — пустой dict-подобный объект, поэтому `not mf`
        # ошибочно срабатывал. Проверяем только None.
        if mf is None or not getattr(mf, "info", None) \
                or not hasattr(mf.info, "length"):
            return 0
        length = float(mf.info.length)
        bitrate = float(getattr(mf.info, "bitrate", 0) or 0)
        if bitrate > 0 and length > 0:
            approx = os.path.getsize(path) * 8.0 / bitrate
            # большая обложка внутри тегов может искажать оценку — правим
            # только при явном расхождении (>20%)
            if abs(approx - length) / length > 0.20:
                length = approx
        return int(max(0, length) * 1000)
    except Exception:
        return 0


class Library:
    def __init__(self, data_dir=None):
        from pathlib import Path
        base = Path(data_dir) if data_dir else (Path.home() / ".music_player")
        self.covers_dir = base / "covers"
        self.music_dir = base / "music"
        self.lib_file = base / "library.json"
        self.covers_dir.mkdir(parents=True, exist_ok=True)
        self.music_dir.mkdir(parents=True, exist_ok=True)
        self.tracks = []
        self.load()

    def prepare_file(self, path):
        """Копирует добавляемый файл в папку плеера и возвращает новый путь.

        Так оригиналы можно смело удалять из загрузок — плеер играет
        из своей копии.
        """
        try:
            src = os.path.abspath(path)
            if os.path.dirname(src).lower() == str(self.music_dir).lower():
                return src  # уже в папке плеера
            if not os.path.exists(src):
                return src
            name = os.path.basename(src)
            dest = str(self.music_dir / name)
            # если такой файл уже скопирован (по имени и размеру) — не дублируем
            if os.path.exists(dest):
                try:
                    if os.path.getsize(dest) == os.path.getsize(src):
                        return dest
                except Exception:
                    pass
                stem, ext = os.path.splitext(name)
                i = 1
                while os.path.exists(dest):
                    dest = str(self.music_dir / f"{stem} ({i}){ext}")
                    i += 1
            shutil.copy2(src, dest)
            return dest
        except Exception:
            return path

    def load(self):
        if self.lib_file.exists():
            try:
                with open(self.lib_file, encoding="utf-8") as f:
                    self.tracks = json.load(f)
            except Exception:
                self.tracks = []
        # Чиним уже добавленные треки с неверной длительностью из заголовка
        repaired = False
        for t in self.tracks:
            file = t.get("file")
            if not file or not os.path.exists(file):
                continue
            good = read_duration(file)
            if good <= 0:
                continue
            stored = int(t.get("duration") or 0)
            if stored <= 0 or abs(stored - good) > 2000:
                t["duration"] = good
                repaired = True
        if repaired:
            self.save()

    def save(self):
        with open(self.lib_file, "w", encoding="utf-8") as f:
            json.dump(self.tracks, f, ensure_ascii=False, indent=2)

    def _copy_cover(self, track_id: str, src: str):
        ext = os.path.splitext(src)[1] or ".img"
        dest = self.covers_dir / f"{track_id}{ext}"
        shutil.copy(src, dest)
        return str(dest)

    def add_track(self, path, title, artist, cover_src=None, at=0):
        """Добавляет трек; по умолчанию — наверх списка (новые сверху).

        at — позиция вставки (для пачек файлов, чтобы порядок выбора
        сохранялся: первый выбранный — самый верхний).
        """
        tid = uuid.uuid4().hex
        cover_final = None
        if cover_src and os.path.exists(cover_src):
            cover_final = self._copy_cover(tid, cover_src)
        track = {
            "id": tid,
            "file": os.path.abspath(path),
            "title": title,
            "artist": artist or "",
            "cover": cover_final,
            "duration": read_duration(path),
        }
        if not 0 <= at <= len(self.tracks):
            at = 0
        self.tracks.insert(at, track)
        self.save()
        return at

    def update_track(self, index, title, artist, cover_src=None, remove_cover=False):
        t = self.tracks[index]
        t["title"] = title
        t["artist"] = artist or ""
        if remove_cover:
            if t.get("cover") and os.path.exists(t["cover"]):
                try:
                    os.remove(t["cover"])
                except Exception:
                    pass
            t["cover"] = None
        elif cover_src and os.path.exists(cover_src) and cover_src != t.get("cover"):
            if t.get("cover") and os.path.exists(t["cover"]):
                try:
                    os.remove(t["cover"])
                except Exception:
                    pass
            t["cover"] = self._copy_cover(t["id"], cover_src)
        self.save()

    def remove_track(self, index, delete_file=False):
        t = self.tracks.pop(index)
        if t.get("cover") and os.path.exists(t["cover"]):
            try:
                os.remove(t["cover"])
            except Exception:
                pass
        if delete_file and t.get("file") and os.path.exists(t["file"]):
            try:
                os.remove(t["file"])
            except Exception:
                pass
        self.save()

    def cover_path(self, index):
        return self.tracks[index].get("cover")
