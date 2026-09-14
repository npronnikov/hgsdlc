# Установка через Docker Compose

Текущий deployment рассчитан на одну Linux VM и три сервиса: PostgreSQL, backend и frontend.

> [!IMPORTANT]
> Backend image устанавливает только Qwen CLI и при старте требует Qwen `settings.json`. Для Claude, GigaCode, Codex и OpenCode готовых images в текущем репозитории нет.

## Оглавление

- [Подготовка VM](#подготовка-vm)
- [Images и env](#images-и-env)
- [Авторизация Qwen в контейнере](#авторизация-qwen-в-контейнере)
- [Первый запуск](#первый-запуск)
- [Проверка](#проверка)
- [Остановка](#остановка)

## Подготовка VM

Установите Docker Engine и Compose plugin, затем создайте каталоги:

```bash
sudo mkdir -p /opt/hgsdlc/compose
sudo mkdir -p /opt/hgsdlc/secrets
sudo mkdir -p /opt/hgsdlc/workspace
sudo mkdir -p /opt/hgsdlc/backups/postgres
```

Скопируйте содержимое `deploy/` в `/opt/hgsdlc/compose`.

## Images и env

Compose не собирает приложение автоматически. Укажите заранее собранные images в `.env.prod`. При ручной сборке из корня репозитория:

```bash
docker build -f deploy/backend.Dockerfile -t ghcr.io/your-org/hgsdlc-backend:1.0.0 .
docker build -f deploy/frontend.Dockerfile -t ghcr.io/your-org/hgsdlc-frontend:1.0.0 .
```

На VM:

```bash
cd /opt/hgsdlc/compose
cp .env.prod.example .env.prod
```

Задайте как минимум:

- `BACKEND_IMAGE_REPO` и `BACKEND_TAG`;
- `FRONTEND_IMAGE_REPO` и `FRONTEND_TAG`;
- сильный `POSTGRES_PASSWORD`;
- `QWEN_SETTINGS_FILE=/opt/hgsdlc/secrets/qwen-settings.json`;
- `INITIAL_ADMIN_USERNAME`;
- `INITIAL_ADMIN_PASSWORD_FILE=/opt/hgsdlc/secrets/initial-admin-password`.

Не добавляйте `.env.prod` в Git.

## Авторизация Qwen в контейнере

HG SDLC не выполняет интерактивный login внутри backend-контейнера. Подготовьте рабочий Qwen `settings.json` на доверенной машине согласно способу авторизации вашей поставки Qwen, проверьте его локальным Qwen CLI и перенесите на VM:

```bash
sudo install -m 600 /path/to/qwen-settings.json /opt/hgsdlc/secrets/qwen-settings.json
```

Compose монтирует файл read-only в `/home/app/.qwen/settings.json`. Контейнер запускается от пользователя `app`, поэтому файл должен быть доступен для чтения контейнеру. Если ваша конфигурация использует переменные окружения, добавьте их через защищённый механизм deployment, а не в Flow YAML или Git.

Проверяемая цепочка выглядит так:

```text
Qwen credentials на host
  → QWEN_SETTINGS_FILE в .env.prod
  → read-only mount /home/app/.qwen/settings.json
  → qwen --acp внутри backend
```

## Первый запуск

Создайте одноразовый пароль первого администратора без записи в history:

```bash
read -rsp "Initial admin password: " HGSDLC_INITIAL_ADMIN_PASSWORD
printf '\n'
sudo install -m 600 /dev/null /opt/hgsdlc/secrets/initial-admin-password
printf '%s' "$HGSDLC_INITIAL_ADMIN_PASSWORD" | sudo tee /opt/hgsdlc/secrets/initial-admin-password >/dev/null
unset HGSDLC_INITIAL_ADMIN_PASSWORD
```

Пароль должен содержать не менее 6 символов. Запустите bootstrap:

```bash
cd /opt/hgsdlc/compose
./bootstrap.sh ./.env.prod
```

Bootstrap создаёт первого `ADMIN`, только если база новая и пользователей нет, затем пересоздаёт backend без bootstrap-secret. После успешного входа удалите secret:

```bash
sudo rm /opt/hgsdlc/secrets/initial-admin-password
```

Для последующих обновлений используйте `./deploy.sh ./.env.prod`, а не повторный bootstrap.

## Проверка

```bash
docker compose --env-file .env.prod -f compose.prod.yml ps
curl -fsS http://127.0.0.1:8080/actuator/health
curl -fsS http://127.0.0.1/healthz
docker compose --env-file .env.prod -f compose.prod.yml logs --tail=200 backend
```

Если порты переопределены, используйте значения `BACKEND_PORT` и `FRONTEND_PORT` из `.env.prod`.

## Остановка

```bash
docker compose --env-file .env.prod -f compose.prod.yml down
```

Не добавляйте `-v`, если требуется сохранить базу. Обновление, rollback и backup описаны в [эксплуатационном руководстве](../operations/README.md).

[Назад: пользовательский CLI](cli-installation.md) · [Далее: coding agents](coding-agents.md)
