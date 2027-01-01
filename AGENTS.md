# AGENTS.md — правила работы с репозиторием

Этот репозиторий — **актуальный** `desktop-pixel-player` (origin: `dably-kek/Desktop-Pixel-Player`).
Форк с опциональным Rust-ядром: `snowy300/Pixel-Player-Extended` (remote `fork`).

Статус миграции: PySide6-версия заархивирована как `pyside6-v1.4.0-archive` / `archive/pyside6-v1.4.0` (commit `9787973`). Основная разработка продолжается в `main`; Kotlin-скелет находится в `kotlin/` (изолированно, без поломки legacy-приложения).

## Жёсткие правила (обязательны)

1. **Коммит после каждого завершённого шага.** После каждого завершённого шага работы обязательно делать осмысленный git-коммит с подробным описанием: что сделано, зачем, какие файлы/подсистемы затронуты, как проверялось.
2. **Версия после каждого шага.** После каждого завершённого шага повышать версию проекта в формате `1.x.x` по масштабу изменений (patch — фиксы/документация/мелкие правки, minor — новая функциональность/интеграция). Версия хранится в файле `VERSION` и должна совпадать с упоминаниями в README/релизных заметках, где это уместно.
3. **README актуален.** После изменений, влияющих на поведение, сборку, запуск или зависимости, обновлять `README.md`.
4. **Linux/Hyprland ярлык и кэш (legacy PySide6-only).** Это правило применяется только когда меняется legacy PySide6/PyInstaller запуск, иконка или desktop-интеграция: актуализировать `packaging/linux/pixelplayer.desktop`, `packaging/linux/install.sh` и (при локальной установке, best-effort) обновлять desktop/icon-кэш и кэш лаунчеров (`update-desktop-database`, `gtk-update-icon-cache`, очистка `~/.cache/wofi-drun*` и `~/.cache/rofi*.druncache`), чтобы новый `.desktop` был виден сразу (в т.ч. в wofi). Для Kotlin-слоя отдельные правила упаковки/desktop-интеграции фиксируются в `kotlin/README.md`/ADR по мере появления.
5. **Не ломать опциональность Rust-ядра.** Rust-ядро (`rust/`, модуль `pixel_core`) опционально: сборка и запуск приложения должны работать без него. При отсутствии/ошибке загрузки расширения — штатный fallback на чистый Python. Принудительный fallback: `PIXEL_SC_BACKEND=python`. При подготовке FFI для Kotlin сохранять текущий PyO3/maturin контракт и не смешивать C ABI-эксперименты с Python-обвязкой без явной границы.
6. **Не затирать изменения коллабораторов.** Перед переносом чужих коммитов проверять конфликты с текущим upstream. Предпочитать cherry-pick/selective merge с проверкой.
7. **Проверки перед коммитом.** Минимум для затронутого legacy Python-кода: `python3 -m unittest discover -s tests -v`. Для затронутого Rust-ядра: `cargo test` в `rust/` и интеграционные тесты с собранным расширением. Для GUI — offscreen/smoke-проверка (`QT_QPA_PLATFORM=offscreen ...`), если применимо. Для Kotlin-слоя (когда затронут `kotlin/` и доступен toolchain): `cd kotlin && ./gradlew help` (smoke конфигурации) и профильная сборка (`./gradlew :app:classes` или эквивалент) с фиксацией результата в коммите.
8. **UI-правки только по M3-гайду.** При любых правках UI (PySide6 legacy или Kotlin) сначала читать `docs/design/M3_EXPRESSIVE_GUIDE.md` и опираться на него. Использовать ассеты из `assets/fonts/` и `assets/icons/m3/` (не подменять случайными шрифтами/иконками), соблюдать правила matugen + fallback и анти-паттерны из гайда.

## Полезные команды

```bash
# Тесты Python (без Rust-расширения, Rust-тесты будут пропущены)
python3 -m unittest discover -s tests -v

# Тесты Rust-ядра
cd rust && cargo test

# Сборка Rust-ядра (dev)
cd rust && maturin develop --release

# Запуск с принудительным Python-бэкендом
PIXEL_SC_BACKEND=python python3 main.py

# Offscreen smoke
QT_QPA_PLATFORM=offscreen python3 -c "import main; print('ok')"
```
