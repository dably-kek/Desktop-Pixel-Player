# ADR-0001: Миграция Desktop-Pixel-Player на Kotlin с сохранением опционального Rust-ядра

- Статус: accepted (фаза фундамента)
- Дата: 2027-01-01
- База: `origin/main` @ `9787973` (`v1.4.0`, PySide6/M3 Expressive), архивирована тегом `pyside6-v1.4.0-archive` и веткой `archive/pyside6-v1.4.0`
- Текущий рабочий HEAD на момент ADR: `v1.4.1` (`92a053a`) + этот шаг миграционного фундамента

## Контекст

Desktop-Pixel-Player — десктопный музыкальный плеер (Python 3.12+, PySide6/Qt Multimedia) с локальной библиотекой, SoundCloud (`api-v2`), системной интеграцией (MPRIS2/SMTC), M3 Expressive UI и опциональным Rust-ядром `pixel_core` (PyO3/maturin) для тяжёлой части SoundCloud.

Цель миграции: перенести приложение на Kotlin, сохранив:
- продуктовые возможности и UX-направление M3 Expressive;
- опциональность Rust-ядра и безопасный fallback;
- воспроизводимую сборку/релизы и понятную историю (архив PySide6 остаётся доступным).

Это ADR фиксирует границы первого этапа (разведка + архив + фундамент), а не переписывание всего плеера.

## Инвентаризация текущего репозитория

### Что есть сейчас (по факту)

| Область | Файлы | Роль | Переносимость |
|---|---|---|---|
| Точка входа / UI-оркестрация | `main.py` (~97k строковый файл, монолит) | Окно, экраны, playback queue, wiring сервисов, анимации | **Переписывается** на Kotlin/Compose. Бизнес-сценарии извлечь как спецификацию поведения. |
| M3 тема/токены | `theme.py` | M3 dark tokens, акценты, генерация QSS/цветов | **Портировать концептуально** (токены/роли/акценты). QSS-специфика не переносится. |
| Динамические цвета | `m3_color.py` | Вызов `matugen`, парсинг JSON, кэш по хешу источника, fallback на встроенную схему | **Портировать логику** (контракт: источник->токены, кэш, fallback). CLI-интеграция matugen переносима; реализация кэша/парсинга — Kotlin. |
| Иконки/шрифты/ассеты | `utils.py`, `assets/fonts/`, `assets/icons/m3/` | Регистрация Google Sans Flex и Material Symbols Rounded, выбор variable/static icon mode, pixmap-хелперы | **Ассеты переносимы 1:1**. Код загрузки шрифтов/иконок переписывается под Compose/Desktop. |
| Волновой прогресс | `wave_progress.py` | Кастомный виджет прогресса (синус, анимация амплитуды) | **Портировать алгоритм/поведение** в Compose Canvas. |
| Drawer / диалоги | `drawer.py`, `track_dialog.py` | Нижний sheet, диалог трека | **Переписывается**, с сохранением M3-паттернов из гайда. |
| Локальная библиотека | `library.py` | Индекс `~/.music_player/library.json`, копирование файлов в `music/`, извлечение обложек/тегов/длительности (mutagen), нормализация | **Портировать контракт и формат данных**. Реализация на Kotlin (JVM) с медиатег-библиотекой; JSON-формат сохранить совместимым. |
| Настройки | `settings.py` | `~/.music_player/settings.json`, defaults/merge/save | **Портировать 1:1** (простой контракт, совместимый JSON). |
| SoundCloud клиент | `sc_client.py` | Поиск/резолв/HLS/Range download/кэш/обложки, Qt signals, ThreadPoolExecutor, fallback на Python при отсутствии `pixel_core` | **Разделить**: протокол/модели/кэш/выбор стратегии — портировать; Qt signals/urllib-детали — заменить. Rust-выход оставить через FFI-мост. |
| Горячие клавиши | `hotkeys.py` | Глобальные хоткеи (Windows RegisterHotKey, Linux pynput/X11) | **Платформенно-специфично**, переписать по платформам (JVM/Desktop + native hooks). |
| MPRIS2 | `mpris_linux.py` | D-Bus MPRIS2 сервис (python-dasbus/GLib) | **Linux-специфично**, переписать (Kotlin/JVM D-Bus библиотека или нативный адаптер). |
| SMTC | `smtc_win.py` | Windows SMTC интеграция (winsdk) | **Windows-специфично**, переписать (JNI/JNA/WinRT interop). |
| Иконка/генерация | `gen_icon.py`, `assets/pixel_player.*` | Генерация/хранение иконки | **Переносимо** (ассеты 1:1), генератор можно оставить Python-утилитой. |
| Упаковка PySide6 | `PixelPlayer.spec`, `packaging/linux/*` | PyInstaller, .desktop, install/build scripts, wofi/rofi cache refresh | **PySide6/Linux-legacy**. Не удалять сразу; пометить legacy и параллельно ввести Kotlin packaging. |
| CI релиз | `.github/workflows/release.yml` | Сборка wheel `pixel_core` + PyInstaller для Linux/Windows | **Адаптировать**: сохранить staged rollout (старый PySide6 релизный путь не ломать до готовности Kotlin-пути). |
| Тесты | `tests/*` | MPRIS contract tests, list perf, icons, SC facade/rust-core/search modes | **Частично переносимы как контрактные спецификации**. Python/Qt-специфичные тесты останутся для legacy; Rust integration tests сохраняются. |
| Rust core | `rust/src/lib.rs`, `Cargo.toml`, `pyproject.toml` | HLS/Range/download/search/client_id/cover logic + PyO3 bindings в одном модуле | **Ядро переносимо, обвязка PyO3 — нет**. Нужна чистая core-граница. |

### Что можно переиспользовать / портировать 1-в-1

1. **Форматы пользовательских данных** (`~/.music_player/settings.json`, `library.json`, структура `covers/`, `music/`, `cache_sc/`) — сохранить для бесшовной миграции.
2. **Алгоритмы/контракты**: выбор акцента/токенов + fallback, кэш matugen по хешу источника, LRU-кэш аудио, определение «подходящего» изображения обложки, разрешение HLS master/variant, Range download план.
3. **Rust core бизнес-логика**: клиент SoundCloud v2, scan client_id, search, resolve stream URL, HLS/range download, artwork download — уже изолированы как функции (но PyO3-связанные).
4. **M3 ассеты и визуальные референсы**: `assets/fonts/Google_Sans_Flex/*`, `assets/icons/m3/*`, `docs/design/refs/photo_2027-01-01_*.jpg`, правила из `docs/design/M3_EXPRESSIVE_GUIDE.md`.
5. **Контрактные тесты**: `tests/test_sc_*` и `tests/test_search_modes.py` задают поведение фасада/режимов поиска (важно воспроизвести в Kotlin).

### Что является PySide6/Linux-спецификой (legacy при миграции)

- `PySide6`/Qt widgets, QSS, QFontDatabase/QPixmap/QPainter UI-код (`main.py`, `theme.py`, `utils.py`, `wave_progress.py`, `drawer.py`, `track_dialog.py`).
- `PixelPlayer.spec` / PyInstaller hiddenimports/excludes/bundle layout.
- `packaging/linux/build.sh` + `install.sh` (PyInstaller onefile, `.desktop` Exec patch, wofi/rofi/gtk cache refresh).
- `pynput` хоткеи на X11, `dasbus`/GLib MPRIS2, `winsdk` SMTC.
- Python-зависимости `requirements*.txt` для runtime/UI.

Эти части не удаляются немедленно: они остаются рабочим legacy-путём до готовности Kotlin-приложения.

## Rust `pixel_core`: текущее состояние и целевая граница

### Текущее состояние

- `rust/` собирается как `cdylib + rlib` через maturin (`crate-type = ["cdylib", "rlib"]`).
- `src/lib.rs` содержит и доменную логику, и PyO3-экспорт (`#[pymodule]`, `PyResult`, преобразования в Python-объекты).
- Python фасад (`sc_client.py`) выбирает backend по наличию `pixel_core` и `PIXEL_SC_BACKEND=python`.

### Проблема для Kotlin

PyO3-модуль удобен для Python, но не является стабильным C ABI для JNI/JNA/KMP. Для Kotlin нужен отдельный FFI-слой.

### Целевая архитектура (обязательное направление)

```
rust/
  core/        (чистая Rust-логика, без pyo3, serde/json/ureq/regex/rayon OK)
  ffi_c/       (C ABI: #[no_mangle] extern "C", opaque handles, JSON/buffers)
  ffi_py/      (PyO3 обвязка, тонкий адаптер поверх core)  <- сохраняет текущий Python контракт
```

Промежуточный этап (совместимый с текущим репо):
- не ломать текущий `maturin`/PyO3 build;
- явно считать текущий `lib.rs` "PyO3 adapter + core mixed";
- новые функции добавлять так, чтобы их можно было вынести в `core` без изменения поведения;
- зафиксировать FFI-контракт (вход/выход/ошибки/потоки/буферы) до появления Kotlin-вызовов.

### FFI-контракт (минимум для будущего Kotlin)

- Формат данных: JSON-строки/байтовые буферы для сложных структур (tracks, errors), примитивы для простых аргументов.
- Ошибки: код + UTF-8 сообщение (не паника через FFI).
- Память: явные `*_free_string` / `*_free_buffer` функции.
- Потоки: либо блокирующие вызовы в стороне Kotlin dispatcher, либо отдельные async job-handle (позже).
- Опциональность: Kotlin-слой обязан работать без нативной библиотеки (fallback на чистый Kotlin/HTTP backend).

## Выбор Kotlin UI/desktop стека

### Варианты

1. **Compose Multiplatform (Kotlin/JVM Desktop + опция KMP позже)**
   - Плюсы: современный декларативный UI, хороший матч с M3 (Material3), единый Kotlin-код для UI+доменной логики, быстрый старт на JVM, простая интеграция с JNI/JNA.
   - Минусы: упаковка/размер рантайма, нативные интеграции (MPRIS/SMTC/global hotkeys/media keys) всё равно платформенные.

2. **Kotlin/JVM + Swing/JavaFX**
   - Плюсы: зрелая JVM-экосистема.
   - Минусы: хуже матч с M3 Expressive, больше ручной работы по дизайну/анимациям/компонентам.

### Решение

**Выбрать Compose Multiplatform (первый таргет: JVM/Desktop).**

Причины:
- M3-компоненты и токены естественно ложатся на Compose Material3;
- проще переносить выразительные состояния/анимации (shape/motion/progress) чем в Swing/JavaFX;
- сохраняется путь к будущему KMP (shared core), но без преждевременного усложнения.

## Стратегия миграции (поэтапно)

### Фаза 0 (этот шаг) — архив и фундамент
- Архивировать PySide6 `v1.4.0` тегом/веткой в origin.
- Зафиксировать ADR и границы.
- Добавить изолированный Kotlin scaffold (`kotlin/`), не влияющий на Python runtime.

### Фаза 1 — Kotlin shell + дизайн-система
- Поднять Compose Desktop окно, тему M3, токены, типографику (Google Sans Flex), иконки (Material Symbols).
- Перенести статические экраны/компоненты без реального аудио.

### Фаза 2 — Доменный порт
- Порт `settings/library` контрактов (совместимость с JSON).
- Порт SoundCloud metadata/search/cache контракта.

### Фаза 3 — Playback + интеграции
- Playback backend (JVM/платформенный) и системные интеграции по платформам.
- MPRIS2/SMTC/global hotkeys как отдельные адаптеры.

### Фаза 4 — Rust FFI
- Вынести чистое Rust core.
- Добавить C ABI + Kotlin JNI/JNA обвязку.
- Сохранить Python PyO3 обвязку как legacy adapter до удаления Python-версии.

## План релизов / совместимость

- **Linux-first** для Kotlin desktop прототипа (соответствует текущему рабочему окружению и packaging).
- **Windows** — второй таргет после стабилизации core/UI (нужны SMTC/hotkeys/media stack проверки).
- Пока Kotlin не достигнет feature parity, PySide6 остаётся доступным через архивный тег/ветку и текущий legacy-код.
- Релизный workflow не переключать "вслепую": добавлять Kotlin job параллельно, затем менять default.

## Риски и меры

| Риск | Влияние | Мера |
|---|---|---|
| FFI-граница в Rust сейчас завязана на PyO3 | Блокирует Kotlin-интеграцию | Вынести `core` без pyo3, затем два адаптера (PyO3 и C ABI) |
| Потеря UX/M3-качества при переписывании | Регресс интерфейса | Переносить по M3-гайду и референсам, ассеты использовать 1:1 |
| Packaging/рантайм JVM тяжелее PyInstaller | Размер/старт/дистрибуция | Отдельный Kotlin packaging этап, измерения, Linux-first |
| Платформенные интеграции (MPRIS/SMTC/hotkeys) | Неполный feature parity | Адаптеры по платформам, feature flags, сохранение legacy пути |
| Регресс форматов данных | Потеря библиотеки/настроек пользователя | Совместимость JSON/путей `~/.music_player` как обязательный контракт |
| Случайная поломка Python fallback | Потеря надёжности SoundCloud | Не менять поведение `PIXEL_SC_BACKEND=python` и тесты фасада/core |

## Решения, принятые сейчас

- Архивировать PySide6 `v1.4.0` в origin (`tag + branch`) до дальнейших миграционных коммитов.
- Не делать force-push в `main`.
- Не переписывать плеер целиком в этом шаге.
- Добавить только изолированный Kotlin scaffold и документацию.
- Считать Rust-core опциональным и сохранить fallback-контракт.

## Следующий шаг (первый рабочий Kotlin milestone)

1. Поднять `kotlin/` Compose Desktop Gradle-проект (окно + M3 тема + загрузка Google Sans Flex / Material Symbols из `../assets`).
2. Сверстать один экран-паритет (плеер) по `docs/design/refs/photo_2027-01-01_18-33-04.jpg` без бизнес-логики.
3. Зафиксировать Kotlin smoke-проверку (`./gradlew help` / `:app:assemble` при доступном toolchain) и CI-план.
