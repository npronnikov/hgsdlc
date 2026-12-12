# Выпуск HG SDLC Desktop

Исходный проект собирается в GitVerse. В публичный репозиторий [remygin/hgsdlc-desktop-releases](https://github.com/remygin/hgsdlc-desktop-releases/releases) отправляются установщики, пакеты обновления, подписи, latest.json и SHA256SUMS. Существующее зеркало платформы настраивается отдельно. Не используйте репозиторий дистрибутивов как назначение зеркала.

## Подготовка CI

1. Разместите изменения клиента и [workflow](../.gitverse/workflows/desktop-release.yml) в исходном репозитории. Ограничьте создание тегов `desktop-v*` доверенными авторами релизов. Релизная задача выполняет код отмеченного тегом коммита.
2. Подключите доверенные нативные раннеры с метками из матрицы workflow. Для macOS предусмотрены Apple Silicon и Intel, для Linux и Windows — x64. На них требуются Node 22 с npm, подходящий Rust, Python 3.11+ под командой `python3`, bash (Git Bash в Windows) и [системные зависимости Tauri](https://v2.tauri.app/start/prerequisites/). Для проверки AppImage на безэкранном Linux настройте рабочее окружение Tauri с WebKitGTK. Для сборки установщика Windows нужны инструменты NSIS. Публикующий Linux-раннер должен иметь GitHub CLI.
3. Передайте закрытый ключ Tauri в секрет GitVerse `DESKTOP_UPDATER_PRIVATE_KEY`. Для защищённого паролем ключа задайте `DESKTOP_UPDATER_KEY_PASSWORD`. Значения не записываются в исходники или артефакты. Сохраните резервную копию ключа в защищённом хранилище. Соответствующий публичный ключ встроен в конфигурацию приложения.
4. Для `DESKTOP_RELEASES_TOKEN` используйте отдельный fine-grained GitHub token с правом Contents read/write только для репозитория дистрибутивов. Токен передаётся только последней задаче публикации. Для Mac укажите `DESKTOP_APPLE_SIGNING_IDENTITY`, если раннеру доступен сертификат. По умолчанию используется подпись ad hoc. Для распространения с нотариальным заверением настройте учётные данные Apple на релизном раннере.
5. Обеспечьте место для временных артефактов в GitVerse. Они сохраняются на сутки и передаются между задачами по [штатному механизму GitVerse](https://gitverse.ru/docs/cicd/manuals/artifacts).

## Новый выпуск

Повышайте версию в `src-tauri/tauri.conf.json` и `src-tauri/Cargo.toml`, обновляйте Cargo.lock и добавляйте заметки в `releases/X.Y.Z.md`. Проверьте и отправьте коммит в GitVerse. Создайте на нём тег `desktop-vX.Y.Z`. Workflow не запускается из pull request.

Матрица собирает приложение с профилем `tauri.release.conf.json`. Каждый раннер проверяет настоящий пакет библиотекой Tauri, в том числе отказ при изменении байта и подписанного номера версии. Сценарий подписи macOS также проверяет DMG. Общая задача создаёт манифест со ссылками на конкретный тег GitHub и сначала загружает файлы в черновик. После сверки состава, размеров и доступных SHA-256 она публикует релиз и помечает его latest. При сбое черновик можно проверить и удалить перед повторным запуском. Рабочий релиз того же номера не перезаписывается. Срочное исправление выпускайте со следующим номером.

Первый выпуск 0.1.4 создан локально только для darwin-aarch64. Для обычных тегов публикация требует все цели матрицы. Приложение 0.1.3 не содержит обновлятора. Порядок перехода описан в [руководстве](../docs/user-guide/getting-started/desktop-tauri.md).

## Локальные проверки

Из корня репозитория можно запустить следующие проверки.

```sh
python3 -B -m unittest discover -s desktop/scripts -p 'test_*.py'
npm --prefix desktop run typecheck
npm --prefix desktop test
cargo test --manifest-path desktop/src-tauri/Cargo.toml --release --locked
```

Команда `python3 desktop/scripts/release.py stage --tag desktop-vX.Y.Z --target darwin-aarch64` готовит файлы после подписанной релизной сборки. Используйте пустой каталог вывода для каждого выпуска. На Mac ей нужен тот же ключ для подписи DMG. Для проверки установите `RELEASE_DIR` в абсолютный путь к подготовленным файлам. Выполните `cargo test --manifest-path desktop/src-tauri/Cargo.toml --release verify_staged_release -- --ignored`. После публикации `cargo test --manifest-path desktop/src-tauri/Cargo.toml --release check_published_release -- --ignored` на Mac проверит публичный канал и установит пакет в одноразовую копию приложения.

Обычный `npm --prefix desktop run build` не создаёт подписи для публикации. Для официального выпуска передайте ключ и `--config tauri.release.conf.json`. Для проверки источника и модели подписи см. [документацию Tauri Updater](https://v2.tauri.app/plugin/updater/).
