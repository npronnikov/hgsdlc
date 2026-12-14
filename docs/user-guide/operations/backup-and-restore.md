# Резервное копирование и восстановление

Production-состояние состоит как минимум из PostgreSQL, `.env.prod`/секретов, workspace и внешнего catalog repository. Главный обязательный backup — PostgreSQL; Git-каталог должен резервироваться средствами SCM.

Для восстановления файлов и продолжения существующих Run сохраните согласованные копии БД и томов worker. Сохраните исходные `worker_id`, абсолютные пути, `.hgsdlc-volume-id`, `.hgsdlc-workers` и ключ `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`. Перед согласованным снимком или возвратом тома завершите работу воркеров штатно и дождитесь выхода писателей. В раздельном развёртывании восстановление включает все владельческие тома, нужные для продолжения работы. [Восстановление воркера](../../../deploy/k8s-split/README.md#наблюдение)

## Создание backup PostgreSQL

Из каталога `deploy`:

```bash
./backup-postgres.sh ./.env.prod
```

Скрипт выполняет `pg_dump`, сжимает результат в `${BACKUP_DIR}/postgres-<db>-<timestamp>.sql.gz`, проверяет непустой файл и удаляет backup старше `BACKUP_RETENTION_DAYS`.

Настройте ежедневный systemd timer/cron и копирование файлов на отдельный носитель. Backup на том же диске не защищает от потери VM.

## Проверка backup

После каждого изменения схемы разверните свежий dump в отдельном PostgreSQL и проверьте:

- вход тестового пользователя;
- список Project и каталога;
- открытие нескольких Run и audit;
- успешный старт тестового Run.

Одного успешного exit code `pg_dump` недостаточно: регулярно тестируйте restore.

## Восстановление

Операция перезаписывает состояние целевой БД. Выполняйте ее в согласованное окно и сначала сохраните текущий dump.

1. Остановите frontend/backend:

   ```bash
   docker compose --env-file .env.prod -f compose.prod.yml stop backend frontend
   ```

2. Подготовьте пустую целевую БД или очистите ее утвержденной операторской процедурой.
3. Восстановите dump, подставив реальные user/database из `.env.prod`:

   ```bash
   gunzip -c /opt/hgsdlc/backups/postgres/postgres-hgsdlc-YYYYMMDDTHHMMSSZ.sql.gz \
     | docker compose --env-file .env.prod -f compose.prod.yml exec -T postgres \
       psql -U hgsdlc -d hgsdlc
   ```

4. Запустите приложение:

   ```bash
   docker compose --env-file .env.prod -f compose.prod.yml up -d backend frontend
   ```

5. Проверьте health, вход, основные данные и новый тестовый Run.

## Что хранить отдельно

- `deploy/.env.prod` в защищенном хранилище конфигурации;
- Qwen settings и SCM/MCP credentials в secret manager;
- ключи/сертификаты Git;
- catalog repository в SCM;
- при необходимости незавершенные run workspaces.

Не помещайте секреты в обычный Git-репозиторий документации. Определите RPO/RTO, владельца restore и порядок ротации credential после аварии.

[Далее: обновление и откат](upgrading.md) · [К разделу](README.md)
