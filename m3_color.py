"""Dynamic M3 color tokens via matugen (optional).

- Источник: обложка трека (файл) или hex-цвет.
- Кэш по хешу источника (JSON во временной папке).
- Если matugen не установлен/упал/платформа не поддерживается — возвращаем None,
  а вызывающий код использует встроенную M3-схему (fallback).
"""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import tempfile
from typing import Optional


_CACHE_DIR = os.path.join(tempfile.gettempdir(), "pixel_player_matugen_cache")


def _cache_path(key: str) -> str:
    os.makedirs(_CACHE_DIR, exist_ok=True)
    return os.path.join(_CACHE_DIR, f"{key}.json")


def _hash_source(source: str) -> str:
    st = ""
    try:
        if os.path.exists(source):
            s = os.stat(source)
            st = f"|{s.st_mtime_ns}|{s.st_size}"
    except Exception:
        st = ""
    raw = (source + st).encode("utf-8", errors="ignore")
    return hashlib.sha1(raw).hexdigest()


def _read_cache(key: str) -> Optional[dict]:
    path = _cache_path(key)
    try:
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        return data if isinstance(data, dict) else None
    except Exception:
        return None


def _write_cache(key: str, data: dict) -> None:
    try:
        path = _cache_path(key)
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False)
        os.replace(tmp, path)
    except Exception:
        pass


def _find_matugen() -> Optional[str]:
    return shutil.which("matugen")


def _normalize_hex(v: str) -> Optional[str]:
    if not isinstance(v, str):
        return None
    v = v.strip()
    if len(v) == 7 and v.startswith("#"):
        return v.upper()
    if len(v) == 9 and v.startswith("#"):
        # #RRGGBBAA -> #RRGGBB
        return v[:7].upper()
    return None


def _pick(obj, *keys):
    cur = obj
    for k in keys:
        if not isinstance(cur, dict) or k not in cur:
            return None
        cur = cur[k]
    return cur


def _extract_tokens(payload: dict) -> Optional[dict]:
    """Пытается вытащить нужные M3 токены из JSON вывода matugen.

    Поддерживаем несколько возможных форм (версии matugen отличаются).
    Возвращаем только те токены, которые реально нашли.
    """
    if not isinstance(payload, dict):
        return None

    # Возможные корни.
    candidates = []
    for root in (payload, payload.get("colors"), payload.get("material")):
        if isinstance(root, dict):
            candidates.append(root)
            for mode in ("dark", "default", "dark_mode"):
                if isinstance(root.get(mode), dict):
                    candidates.append(root[mode])

    def find_color(name: str) -> Optional[str]:
        # Ищем ключ в плоском/вложенном виде.
        lname = name.lower()
        for c in candidates:
            # прямое совпадение
            for k, v in c.items():
                if str(k).lower() == lname:
                    if isinstance(v, str):
                        hx = _normalize_hex(v)
                        if hx:
                            return hx
                    if isinstance(v, dict):
                        for subk in ("color", "default", "dark"):
                            hx = _normalize_hex(v.get(subk))
                            if hx:
                                return hx
        # Рекурсивный поиск по словарю (ограниченно).
        stack = list(candidates)
        seen = 0
        while stack and seen < 500:
            cur = stack.pop()
            seen += 1
            if not isinstance(cur, dict):
                continue
            for k, v in cur.items():
                if str(k).lower() == lname:
                    if isinstance(v, str):
                        hx = _normalize_hex(v)
                        if hx:
                            return hx
                    if isinstance(v, dict):
                        for subk in ("color", "default", "dark"):
                            hx = _normalize_hex(v.get(subk))
                            if hx:
                                return hx
                if isinstance(v, dict):
                    stack.append(v)
        return None

    mapping = {
        "bg": ["background", "surface"],
        "surface": ["surface"],
        "surface_container_lowest": ["surface_container_lowest"],
        "surface_container_low": ["surface_container_low"],
        "surface_container": ["surface_container"],
        "surface_container_high": ["surface_container_high"],
        "surface_container_highest": ["surface_container_highest", "surface_variant"],
        "surface_variant": ["surface_variant", "surface_container_highest"],
        "outline": ["outline"],
        "outline_variant": ["outline_variant"],
        "primary": ["primary"],
        "on_primary": ["on_primary"],
        "primary_container": ["primary_container"],
        "on_primary_container": ["on_primary_container"],
        "text": ["on_surface", "on_background"],
        "text_secondary": ["on_surface_variant", "outline"],
        "danger": ["error"],
        "danger_container": ["error_container"],
    }

    out = {}
    for dst, names in mapping.items():
        for name in names:
            hx = find_color(name)
            if hx:
                out[dst] = hx
                break

    # Минимально необходимые ключи.
    if "primary" not in out or "bg" not in out:
        return None
    # Нормализуем алиасы.
    if "surface" in out and "bg" not in out:
        out["bg"] = out["surface"]
    if "surface_container_highest" in out and "surface_variant" not in out:
        out["surface_variant"] = out["surface_container_highest"]
    return out


def tokens_from_image(image_path: str, *, timeout_sec: float = 6.0) -> Optional[dict]:
    """Вернуть M3-токены для обложки или None (fallback)."""
    if not image_path or not isinstance(image_path, str):
        return None
    if not os.path.exists(image_path):
        return None

    key = _hash_source("img:" + image_path)
    cached = _read_cache(key)
    if isinstance(cached, dict) and cached.get("_ok") is True:
        data = cached.get("tokens")
        return data if isinstance(data, dict) else None

    exe = _find_matugen()
    if not exe:
        return None

    # Пробуем несколько форм CLI (версии matugen различаются).
    commands = [
        [exe, "image", image_path, "--json", "hex", "--dry-run"],
        [exe, "image", image_path, "-j", "hex", "--dry-run"],
        [exe, "image", image_path, "--json", "hex"],
        [exe, "image", image_path, "-j", "hex"],
    ]

    for cmd in commands:
        try:
            proc = subprocess.run(
                cmd,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                timeout=timeout_sec,
                check=False,
                text=True,
                encoding="utf-8",
                errors="ignore",
            )
        except Exception:
            continue
        if proc.returncode != 0:
            continue
        raw = (proc.stdout or "").strip()
        if not raw:
            continue
        # Иногда matugen печатает лишний текст до JSON.
        json_start = min([i for i in (raw.find("{"), raw.find("[")) if i >= 0], default=-1)
        if json_start > 0:
            raw = raw[json_start:]
        try:
            payload = json.loads(raw)
        except Exception:
            continue
        tokens = _extract_tokens(payload)
        if tokens:
            _write_cache(key, {"_ok": True, "tokens": tokens, "source": image_path})
            return tokens

    # Негативный кэш (чтобы не дёргать matugen повторно на битом источнике).
    _write_cache(key, {"_ok": False, "source": image_path})
    return None
