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

Для запуска backend обязательно заполните в `.env.prod` ключ шифрования секретов.
Параметры External Gates:

- `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` — один раз сгенерированный
  `openssl rand -base64 32` ключ для шифрования токенов адаптеров в БД. Храните его
  между обновлениями и перезапусками: при потере ключа сохранённые токены нельзя расшифровать.
  Если оставить значение пустым, Docker Compose не запустит backend.
- `HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL` — базовый URL HGSDLC, доступный из Jenkins/GitLab,
  например `https://hgsdlc.example.com`. Нужен для режима входящего запроса;
  для опроса результата его можно оставить пустым.
- `HGSDLC_EXTERNAL_GATE_HTTP_TIMEOUT` — таймаут исходящего HTTP-запроса
  триггера или опроса, по умолчанию `15s`.
- `HGSDLC_EXTERNAL_GATE_MAX_DISPATCH_ATTEMPTS` — максимум попыток отправить
  триггер при повторяемой ошибке, по умолчанию `3`.
- `HGSDLC_EXTERNAL_GATE_DISPATCH_RETRY_DELAY` — задержка между попытками
  отправки триггера, по умолчанию `10s`.

`compose.prod.yml` передаёт эти значения из `.env.prod` в backend-контейнер.
Он также прокидывает переменные single sign-on (`AUTH_OIDC_*`): SSO включается
фактом задания `AUTH_OIDC_JWK_SET_URI` — настройка описана в
[Single sign-on (OIDC/Keycloak)](sso-oidc.md).

### Кэш списка моделей

Список моделей платформа получает у coding-агента, запуская его процесс. Ответ кэшируется
в памяти backend отдельно для каждого агента, поэтому запуск происходит не при каждом запросе.

| Переменная окружения | Настройка в `application.yml` | По умолчанию | Что задаёт |
|---|---|---|---|
| `HGSDLC_MODEL_NAMES_CACHE_TTL` | `runtime.model-names-cache.ttl` | `24h` | сколько живёт закэшированный список с момента загрузки |
| `HGSDLC_MODEL_NAMES_CACHE_REFRESH_ON_MISS_MIN_AGE` | `runtime.model-names-cache.refresh-on-miss-min-age` | `1h` | сколько должен прожить список, чтобы запрос отсутствующей в нём модели привёл к перечитыванию |

Ниже настройки названы по коротким именам, `ttl` и `refresh-on-miss-min-age`.
Значения записываются в формате Spring Duration (`30s`, `10m`, `1h`, `24h`). Нулевой или
отрицательный `ttl` не даёт backend запуститься.

#### Когда настройки работают

Кэш участвует везде, где платформа запрашивает у агента список моделей: выбор модели
по умолчанию в настройках, выбор модели при запуске, проверка моделей перед запуском.

| Сценарий | Что происходит | Какая настройка действует |
|---|---|---|
| Модель добавили на стороне агента: новая версия, вход в другой аккаунт | Появится в списках после истечения срока жизни закэшированного списка | `ttl` |
| Модель удалили или переименовали на стороне агента | Осталась в списках до истечения срока; запуск с ней падает, после чего список этого агента сбрасывается и следующий запуск читает его заново | `ttl` |
| Запросили модель, которой нет в закэшированном списке | Если список старше минимального возраста, он перечитывается сразу и запрос проверяется заново; иначе запрос сразу отклоняется | `refresh-on-miss-min-age` |
| Изменили агента в настройках платформы: самого агента, команду запуска, `settings.json`, его включение или загрузку login shell | Кэш сбрасывается сразу, при следующем запросе список читается заново | не действует |
| Перезапустили backend | Кэш пуст, первый запрос читает список заново | не действует |

Добавленную модель никакая настройка не делает видимой раньше срока: на добавление агент
платформу не уведомляет. Если модели меняются часто, уменьшайте `ttl`. Цена — после каждого
истечения срока первый запрос ждёт запуска агента (до 30 секунд).

`refresh-on-miss-min-age` защищает от запуска агента на каждый запуск с опечаткой в имени
модели. Значение `0` разрешает перечитывание при каждом таком запросе.

#### Как изменить

- **Docker Compose**: укажите значения в `.env.prod`, `compose.prod.yml` передаёт их в контейнер:

  ```
  HGSDLC_MODEL_NAMES_CACHE_TTL=10m
  HGSDLC_MODEL_NAMES_CACHE_REFRESH_ON_MISS_MIN_AGE=2m
  ```

  Новые значения применяются после пересоздания контейнера backend.
- **Запуск из исходников** (`./gradlew bootRun`): задайте переменные в окружении процесса:

  ```
  HGSDLC_MODEL_NAMES_CACHE_TTL=10m HGSDLC_MODEL_NAMES_CACHE_REFRESH_ON_MISS_MIN_AGE=2m ./gradlew bootRun
  ```

- **Без переменных**: используются значения из `application.yml`.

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
