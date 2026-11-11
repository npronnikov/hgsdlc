# Обновление и откат

Production compose поддерживает обновление образов по тегам и безопасный откат на явно указанную предыдущую версию.

Для перехода с 2.2.0 на 2.3.0 обязательна отдельная [инструкция обновления](../../releases/upgrade-2.2.0-to-2.3.0.md): нужны постоянный ключ шифрования, перенос webhooks и резервная копия до несовместимых миграций.

Для patch-обновления с 2.3.0 используйте [инструкцию перехода на 2.3.1](../../releases/upgrade-2.3.0-to-2.3.1.md): новых миграций нет, но Git-таймаут по умолчанию сокращён до 30 секунд. При переходе с 2.2.0 сразу на 2.3.1 также выполните все требования инструкции для 2.3.0.

Для 2.4.0 используйте [инструкцию перехода с 2.3.1](../../releases/upgrade-2.3.1-to-2.4.0.md): миграции `123–132` меняют модель бенчмарков, MCP и checkpoint. До обновления сохраните БД и workspace; откат только образами не поддерживается.

## Перед обновлением

1. Прочитайте release notes и проверьте требования к БД/agent CLI.
2. Выполните `./backup-postgres.sh ./.env.prod`.
3. Зафиксируйте текущие immutable tags/digests.
4. Убедитесь, что нет критичных активных Run или gates.
5. Проверьте свободное место для новых образов и миграций.

## Обновление

В `.env.prod` перенесите текущие теги в `*_PREVIOUS_TAG` и задайте новые:

```dotenv
BACKEND_PREVIOUS_TAG=2.3.1
BACKEND_TAG=2.4.0
FRONTEND_PREVIOUS_TAG=2.3.1
FRONTEND_TAG=2.4.0
```

Запустите:

```bash
./deploy.sh ./.env.prod
```

Скрипт скачивает образы, выполняет `compose up -d --remove-orphans`, ждет healthchecks PostgreSQL/backend/frontend и выводит статус.

После обновления проверьте login, `/actuator/health`, версию UI, catalog sync и тестовый Run. Просмотрите backend log на ошибки Liquibase и запуска агента.

## Откат

```bash
./rollback.sh ./.env.prod
```

Скрипт требует заполненные `BACKEND_PREVIOUS_TAG` и `FRONTEND_PREVIOUS_TAG`. Перед откатом backend он проверяет label `org.hgsdlc.auth-initialization=explicit-v1` и отказывается запускать старый образ, который мог бы восстановить пользователей с известными паролями.

Откат образа не откатывает схему БД. Если релиз содержит несовместимую миграцию, используйте отдельно проверенный план восстановления БД из backup; не запускайте старый backend поверх неподдерживаемой схемы.

## Первый запуск и обновление — разные операции

- Новая установка: `./bootstrap.sh ./.env.prod` с временно смонтированным initial-admin password file.
- Любое следующее обновление: только `./deploy.sh ./.env.prod`.

Не возвращайте bootstrap secret после установки. После успешного входа первого администратора файл должен быть удален.

## Аварийная проверка

```bash
docker compose --env-file .env.prod -f compose.prod.yml ps
docker compose --env-file .env.prod -f compose.prod.yml logs --tail=200 backend
curl -fsS http://127.0.0.1:8080/actuator/health
```

[Назад: backup и restore](backup-and-restore.md) · [К разделу](README.md) · [К руководству](../README.md)
