# Contributing

## Обязательные правила

1. **Коммит после каждого завершённого шага.** Каждый завершённый шаг = отдельный осмысленный коммит с подробным описанием (что/зачем/как проверено).
2. **Версия после каждого шага.** Поднимать версию в формате `1.x.x` по масштабу изменений. Источник версии — файл `VERSION`.
3. **README в актуальном состоянии.** Любые изменения поведения/сборки/запуска/зависимостей отражать в `README.md`.
4. **Linux/Hyprland интеграция (legacy PySide6-only).** Применяется только к legacy PySide6/PyInstaller пути. При изменениях, влияющих на запуск приложения, обновлять `packaging/linux/pixelplayer.desktop` и `packaging/linux/install.sh`; при локальной установке обновлять desktop/icon cache и очищать кэши `wofi`/`rofi` drun (`~/.cache/wofi-drun`, `~/.cache/rofi3.druncache` и т.п.), если они используются. `PixelPlayer.spec` и Linux packaging-скрипты считаются legacy PySide6-only до отдельного Kotlin packaging-этапа.
5. **Опциональный Rust-core.** Изменения в `sc_client.py`/`rust/` не должны ломать работу без собранного `pixel_core`. Fallback на Python обязателен (`PIXEL_SC_BACKEND=python`). При будущей Kotlin FFI-интеграции сохранять текущий PyO3/maturin контракт.
6. **Проверка перед коммитом.**
   - Legacy Python/PySide6: минимум `python3 -m unittest discover -s tests -v`.
   - Rust-ядро (если затронуто): `cargo test` в `rust/` и интеграционные тесты с собранным расширением.
   - GUI (если затронуто): offscreen/smoke-проверка (`QT_QPA_PLATFORM=offscreen ...`).
   - Kotlin scaffold/слой (если затронут `kotlin/` и toolchain доступен): `cd kotlin && ./gradlew help` (smoke конфигурации) и `./gradlew :app:classes` (или профильный эквивалент). Если toolchain недоступен — зафиксировать это и выполнить структурную smoke-проверку конфигурации.

## Формат коммитов

- Короткий заголовок (что сделано).
- Тело с подробностями: контекст, затронутые файлы, результат проверок.
- Упоминать bump версии, если он входит в шаг.

## Ветки и перенос изменений

- `origin` — актуальный репозиторий (`dably-kek/Desktop-Pixel-Player`).
- `fork` — форк с экспериментальными/дополнительными ветками (`snowy300/Pixel-Player-Extended`).
- `archive/pyside6-v1.4.0` / тег `pyside6-v1.4.0-archive` — архив PySide6 baseline (`9787973`).
- Перед cherry-pick/merge проверять конфликты с `origin/main`.

## Релиз (GitHub Actions)

Релиз собирается автоматически workflow `.github/workflows/release.yml` при push тега `v*.*.*` (или вручную через `workflow_dispatch`).

Порядок:
1. Обновить `VERSION` (формат `1.x.x`) и при необходимости версию/заметки в `README.md`.
2. Закоммитить изменения и запушить `main`.
3. Поставить тег и запушить его:

```bash
git tag v1.x.x
git push origin v1.x.x
```

Workflow собирает `pixel_core` (Rust, `maturin`, release), упаковывает PyInstaller-билды для Linux/Windows, генерирует `SHA256SUMS.txt` и публикует GitHub Release с артефактами. Kotlin packaging/release будет добавляться отдельно, не ломая legacy PySide6 путь до готовности.
