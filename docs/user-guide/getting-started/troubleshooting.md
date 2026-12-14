# Устранение проблем при установке

## Backend не запускается

| Симптом | Проверка | Действие |
|---|---|---|
| Несовместимая Java | `java -version` | Активировать Java 21 |
| Порт 8080 занят | проверить процесс на порту | Остановить процесс или задать `SERVER_PORT` и `VITE_API_TARGET` |
| PostgreSQL недоступен | `docker compose -f deploy/compose.dev.yaml ps` | Запустить контейнер, проверить порт и credentials |
| Ошибка ключа хранилища секретов | `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` в окружении backend | Использовать сохранённый для этой БД Base64-ключ длиной 32 байта после декодирования |
| На Linux не найден process supervisor | `HGSDLC_PROCESS_SUPERVISOR_PATH` и права запуска | Собрать supervisor и указать абсолютный путь к нему |
| Worker требует исходный workspace или UUID не совпадает | `HGSDLC_WORKER_ID`, `.hgsdlc-volume-id`, `.hgsdlc-workers` | Подключить исходный каталог этого воркера и сохранить его UUID |
| Liquibase завершился ошибкой | backend logs | Не удалять БД автоматически; проверить миграцию и профиль |

[Окружение standalone](local-installation.md#подготовить-окружение-backend)

## Frontend не видит backend

- Убедитесь, что `http://localhost:8080/actuator/health` доступен.
- Проверьте адрес Vite и proxy `/api`.
- Если backend запущен на другом порту, задайте `VITE_API_TARGET`, например `VITE_API_TARGET=http://127.0.0.1:8081 npm run dev`.

## Несколько вкладок подвисают, запросы ждут

Симптом: при нескольких открытых вкладках запросы подолгу висят в состоянии pending, новые
вкладки грузятся по полминуты и дольше, хотя backend нагружен слабо.

Причина: браузер держит не больше шести соединений HTTP/1.1 на хост, а поток событий
ассистента (SSE) не закрывался, пока открыта вкладка. По соединению на вкладку шесть вкладок
занимали их все.

Что сделано: поток событий ассистента живёт, только пока вкладка видима. Скрытая вкладка
соединение освобождает; став видимой, она переподключается и заново читает ожидающие
предложения, так что ничего показанного не пропадает. Проверка: DevTools → Network, фильтр
`assistant/events` — соединение держат только видимые вкладки.

Если соединения всё равно заканчиваются, их держат другие долгие запросы: шесть и больше
одновременно видимых окон с платформой либо вкладки с открытым журналом приложения (у каждой
свой поток). Тогда нужно транспортное решение — HTTP/2 на reverse proxy перед приложением:
браузеры говорят по нему только поверх TLS.

## Coding agent не запускается

- Выполните launch command вручную от имени пользователя backend.
- Проверьте `PATH`, executable permissions и выбранный Runtime ID.
- В `Settings → Runtime` снова используйте `Load Defaults`, затем проверьте settings JSON.
- Убедитесь, что agent credentials доступны процессу, а не только вашей интерактивной shell-сессии.
- При пустом model catalog проверьте ACP adapter, авторизацию и совместимость версии.

## Docker backend unhealthy

- Проверьте `QWEN_SETTINGS_FILE` и read permission.
- Убедитесь, что файл смонтирован как `/home/app/.qwen/settings.json`.
- Посмотрите `docker compose ... logs backend`.
- На первой установке проверьте `INITIAL_ADMIN_USERNAME` и bootstrap secret.
- Не используйте обычный `deploy.sh` вместо `bootstrap.sh` для новой пустой production-базы.

## Каталог не импортируется

- Проверьте repository URL, branch и credentials.
- Ветка должна называться как Runtime ID: `qwen`, `claude`, `gigacode`, `codex` или `opencode`.
- Проверьте совпадение `coding_agent` в Flow и metadata зависимостей.
- Используйте repair/import повторно только после исправления первопричины.

## Run не стартует

Подробные runtime-коды собраны в [справочнике ошибок](../reference/errors.md). Начните с Run Console: launch summary, node log, artifacts, audit и состояние ACP process.

[К разделу установки](README.md) · [К руководству](../README.md)
