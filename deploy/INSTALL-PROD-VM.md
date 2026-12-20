# Production Deployment on One VM (docker compose)

Документ описывает продакшен-развертывание на **одной Linux VM** c тремя сервисами в одном compose:
- `postgres`
- `backend` (Spring Boot + qwen CLI)
- `frontend` (nginx + статические файлы)

## 1. Preconditions

На VM должны быть установлены:
- Docker Engine
- Docker Compose plugin (`docker compose`)
- доступ к registry с образами backend/frontend

Проверка:

```bash
docker --version
docker compose version
```

## 2. Подготовка директорий на VM

```bash
sudo mkdir -p /opt/hgsdlc/compose
sudo mkdir -p /opt/hgsdlc/secrets
sudo mkdir -p /opt/hgsdlc/workspace
sudo mkdir -p /opt/hgsdlc/backups/postgres
```

Скопируйте папку `deploy/` из репозитория на VM, например в `/opt/hgsdlc/compose`.

## 3. Секреты и env

1. Создайте env-файл:

```bash
cd /opt/hgsdlc/compose
cp .env.prod.example .env.prod
```

2. Отредактируйте `.env.prod`:
- `BACKEND_IMAGE_REPO`, `BACKEND_TAG`
- `FRONTEND_IMAGE_REPO`, `FRONTEND_TAG`
- `POSTGRES_PASSWORD`
- `QWEN_SETTINGS_FILE=/opt/hgsdlc/secrets/qwen-settings.json`
- `INITIAL_ADMIN_USERNAME` — логин первого администратора
- `INITIAL_ADMIN_PASSWORD_FILE=/opt/hgsdlc/secrets/initial-admin-password`

Для запуска backend также задайте обязательный `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` —
один раз создайте значение командой `openssl rand -base64 32` и сохраняйте его
между перезапусками для расшифровки секретов External Gate, SCM, MCP и webhook из общего хранилища БД. Для одной БД ключ одинаков во всех backend-ролях. Без ключа backend
не запустится. Для режима входящего запроса задайте
`HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL` — URL HGSDLC, доступный Jenkins/GitLab,
например `https://hgsdlc.example.com`. Для опроса результата URL не требуется.
Таймаут исходящих запросов, число попыток отправки триггера и паузу между
ними можно настроить через `HGSDLC_EXTERNAL_GATE_HTTP_TIMEOUT` (по умолчанию `15s`),
`HGSDLC_EXTERNAL_GATE_MAX_DISPATCH_ATTEMPTS` (`3`) и
`HGSDLC_EXTERNAL_GATE_DISPATCH_RETRY_DELAY` (`10s`) в `.env.prod`.
Compose передаёт эти параметры в backend.

3. Положите `qwen settings.json`:

```bash
sudo install -o 10001 -g 10001 -m 600 /path/to/your/settings.json /opt/hgsdlc/secrets/qwen-settings.json
```

Важно: файл монтируется в backend-контейнер read-only как `/home/app/.qwen/settings.json`.

4. Только для первой установки создайте пароль первого администратора:

```bash
read -rsp "Initial admin password: " HGSDLC_INITIAL_ADMIN_PASSWORD
printf '\n'
sudo install -o 10001 -g 10001 -m 600 /dev/null /opt/hgsdlc/secrets/initial-admin-password
printf '%s' "$HGSDLC_INITIAL_ADMIN_PASSWORD" | sudo tee /opt/hgsdlc/secrets/initial-admin-password >/dev/null
unset HGSDLC_INITIAL_ADMIN_PASSWORD
```

Пароль должен содержать не менее 6 символов. Он не записывается в историю shell или
`.env.prod`, не передаётся через environment и монтируется read-only только на время первого
запуска.

## 4. Сборка и публикация образов

Обычно делается в CI. Если нужно собрать вручную:

```bash
cd /path/to/repo
revision=$(git rev-parse HEAD)

docker build --target runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t "ghcr.io/your-org/hgsdlc-backend:$revision" .
docker build -f deploy/frontend.Dockerfile -t "ghcr.io/your-org/hgsdlc-frontend:$revision" .

docker push "ghcr.io/your-org/hgsdlc-backend:$revision"
docker push "ghcr.io/your-org/hgsdlc-frontend:$revision"
```

Backend-образ устанавливает `qwen` фиксированной версии через `QWEN_CLI_VERSION` в
`backend.Dockerfile`. Образ также содержит label
`org.hgsdlc.auth-initialization=explicit-v1`: по нему `rollback.sh` отличает версии с
безопасной инициализацией пользователей от старых образов с безусловным seed.

## 5. Первая установка (one-time bootstrap)

Перед запуском bootstrap подготовьте рабочий каталог. Backend применит миграции Liquibase при запуске. [Подготовка workspace и БД](../docs/user-guide/getting-started/docker-installation.md#подготовить-workspace-и-бд)

```bash
cd /opt/hgsdlc/compose
bash ./bootstrap.sh ./.env.prod
```

Скрипт:

- `docker compose pull`
- запускает backend с `compose.bootstrap.yml` и временно монтирует пароль;
- ожидает healthchecks `postgres`, `backend`, `frontend`;
- создаёт первого глобального администратора, только если установка новая и таблица
  пользователей пуста;
- повторно применяет обычный `compose.prod.yml`, пересоздавая backend уже без bootstrap-секрета.

После успешного входа удалите secret-файл:

```bash
sudo rm /opt/hgsdlc/secrets/initial-admin-password
```

Bootstrap одноразовый. При рестарте приложение не перезаписывает пароль, роли или статус
пользователей и не восстанавливает удалённого администратора. Повторно запускать
`bootstrap.sh` не требуется.

## 6. Проверка после запуска

```bash
docker compose --env-file .env.prod -f compose.prod.yml ps
curl -fsS http://127.0.0.1:${BACKEND_PORT:-8080}/actuator/health/readiness
curl -fsS http://127.0.0.1:${FRONTEND_PORT:-80}/healthz
```

Логи backend (в т.ч. проверка qwen на старте):

```bash
docker compose --env-file .env.prod -f compose.prod.yml logs --tail=200 backend
```

## 7. Обновление версии

Поставка запускает PostgreSQL 16 по умолчанию. При первом переходе на кластерную конфигурацию остановите прежнее приложение и дождитесь завершения писателей.

```bash
docker compose --env-file .env.prod -f compose.prod.yml stop frontend backend
```

Сохраните согласованные копии PostgreSQL и workspace и текущие теги комплекта. Задайте целевые теги `BACKEND_TAG` и `FRONTEND_TAG` в `.env.prod` и запустите обновление.

```bash
./deploy.sh ./.env.prod
```

Liquibase применит схему при обычном старте. При первом переходе списки Run и история будут пустыми. Проекты и настройки сохранятся, расписания будут приостановлены. Проверьте готовность и пробный запуск перед открытием доступа. [Переход и проверка результата](../docs/user-guide/operations/upgrading.md#переход-на-кластерную-конфигурацию)

## 8. Откат

Для кластерной установки выберите совместимый комплект, начиная с первого выпуска после перехода. Укажите его теги в `BACKEND_PREVIOUS_TAG` и `FRONTEND_PREVIOUS_TAG`. При откате меняются образы приложения, а PostgreSQL остаётся на текущей схеме. [Граница отката](../docs/user-guide/operations/upgrading.md#граница-отката)

`rollback.sh` сначала загружает предыдущий backend-образ и проверяет label
`org.hgsdlc.auth-initialization=explicit-v1`. Если label отсутствует, откат блокируется до
изменения `.env.prod`: старые backend-образы могли повторно создать пользователей с известными
паролями. После проверки скрипт фиксирует неизменяемый image ID и запускает backend из
проверенного образа. Целевые теги используются во временном env-файле. `.env.prod` получает
эти теги после успешных healthcheck backend и frontend.

Образы с поддержкой AI-уточнений объявляют метку `org.hgsdlc.ai-clarification=v1`.
Для целевого образа без этой метки скрипт читает `gate_instances` в текущем PostgreSQL.
Любой гейт вида `AI_CLARIFICATION`, включая закрытый, блокирует откат до смены тегов.
Для отката с такой БД выберите предыдущий backend-образ с меткой поддержки.

Если записей нет, скрипт останавливает backend и повторяет запрос после завершения
незавершённых записей в таблицу. Если гейт появился или запрос не удался, скрипт
отменяет откат и запускает прежний контейнер, если сам его остановил.

При ошибке запуска или healthcheck скрипт восстанавливает ранее работавшие сервисы.
Он запускает сохранившийся контейнер или пересоздаёт его из сохранённого локального
image ID. Исходные теги остаются в `.env.prod`.

```bash
./rollback.sh ./.env.prod
```

## 9. Бэкап PostgreSQL

Ручной запуск:

```bash
./backup-postgres.sh ./.env.prod
```

Что делает скрипт:
- `pg_dump` из контейнера postgres
- сохраняет `.sql.gz` в `BACKUP_DIR`
- удаляет старые бэкапы по `BACKUP_RETENTION_DAYS`

Рекомендуется запускать по cron/systemd timer (ежедневно).

## 10. Восстановление установки

Используйте согласованный снимок PostgreSQL и workspace после перехода на кластерную конфигурацию. Вместе с ним восстановите идентификаторы томов и воркеров, настройки развёртывания и исходный ключ шифрования. [Команды восстановления и проверки](../docs/user-guide/operations/backup-and-restore.md#восстановление)

## 11. Hardening (minimum)

- Не храните `.env.prod`, `qwen-settings.json` и пароль первого администратора в git.
- Права на секреты: `600`, владелец root/ops.
- Используйте immutable tags (не `latest`).
- Держите TLS на внешнем reverse proxy или добавьте TLS-терминацию в frontend слой.
- Регулярно тестируйте restore из backup на отдельной среде.

## 12. Troubleshooting

- Backend unhealthy:
  - проверить `qwen settings.json` path и права
  - проверить `docker compose logs backend`
  - на первой установке проверить `INITIAL_ADMIN_USERNAME`, путь и права bootstrap secret
  - ошибка `Username is required` означает, что логин первого администратора не передан
  - ошибка `Initial admin password secret is unavailable` означает, что secret не смонтирован
- Postgres unhealthy:
  - проверить `POSTGRES_PASSWORD`, volume и свободное место
- Frontend недоступен:
  - проверить порт `FRONTEND_PORT`
  - проверить `docker compose logs frontend`
