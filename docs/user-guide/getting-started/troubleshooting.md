# Устранение проблем при установке

## Backend не запускается

| Симптом | Проверка | Действие |
|---|---|---|
| Несовместимая Java | `java -version` | Активировать Java 21 |
| Порт 8080 занят | проверить процесс на порту | Остановить процесс или задать `SERVER_PORT` |
| PostgreSQL недоступен | `docker compose -f deploy/compose.dev.yaml ps` | Запустить контейнер, проверить порт и credentials |
| Liquibase завершился ошибкой | backend logs | Не удалять БД автоматически; проверить миграцию и профиль |

## Frontend не видит backend

- Убедитесь, что `http://localhost:8080/actuator/health` доступен.
- Проверьте адрес Vite и proxy `/api`.
- Если backend запущен на другом порту, согласуйте frontend proxy.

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
