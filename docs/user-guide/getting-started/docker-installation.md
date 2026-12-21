# Установка через Docker Compose

На одной Linux VM можно запустить standalone с frontend или раздельный набор с двумя API и двумя worker. Поставка использует PostgreSQL 16.

Образы `runtime` и `worker-runtime` включают Qwen Code 0.20.1, JDK 21, Maven 3.9.11, Gradle 8.8, Node.js, npm, npx и Git. Агенты могут собирать и тестировать проекты в своих рабочих каталогах. В проектах с `./mvnw` или `./gradlew` используйте версию сборщика из wrapper. Для Qwen подготовьте служебный `settings.json`. Образ `hgsdlc/control-plane` (Docker target `control-plane-runtime`) обслуживает HTTP и работает без Qwen и workspace.

## Оглавление

- [Подготовка VM](#подготовка-vm)
- [Images и env](#images-и-env)
- [Авторизация Qwen в контейнере](#авторизация-qwen-в-контейнере)
- [Подготовить workspace и БД](#подготовить-workspace-и-бд)
- [Первый запуск](#первый-запуск)
- [Проверка](#проверка)
- [Остановка](#остановка)
- [Раздельный запуск двух API и двух worker](#раздельный-запуск-двух-api-и-двух-worker)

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

Для `compose.prod.yml` укажите заранее собранные образы в `.env.prod`. Соберите standalone target `runtime` и frontend из чистого checkout. Замените `ghcr.io/your-org` на адрес своего реестра.

```bash
revision=$(git rev-parse HEAD)
docker build -f deploy/backend.Dockerfile --target runtime \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t "ghcr.io/your-org/hgsdlc-backend:$revision" .
docker build -f deploy/frontend.Dockerfile -t "ghcr.io/your-org/hgsdlc-frontend:$revision" .
```

На VM:

```bash
cd /opt/hgsdlc/compose
cp .env.prod.example .env.prod
```

Задайте как минимум:

- `BACKEND_IMAGE_REPO` и `BACKEND_TAG` для standalone;
- `FRONTEND_IMAGE_REPO` и `FRONTEND_TAG` для frontend из той же ревизии;
- сильный `POSTGRES_PASSWORD`;
- `QWEN_SETTINGS_FILE=/opt/hgsdlc/secrets/qwen-settings.json`;
- `INITIAL_ADMIN_USERNAME`;
- `INITIAL_ADMIN_PASSWORD_FILE=/opt/hgsdlc/secrets/initial-admin-password`.

Для запуска backend обязательно заполните в `.env.prod` ключ шифрования секретов.
Параметры External Gates:

- `HGSDLC_SECRET_STORE_ENCRYPTION_KEY` — один раз сгенерированный
  `openssl rand -base64 32` ключ для общего зашифрованного хранилища секретов External Gate, SCM, MCP, webhook
  и настроек каталога (закрытых ключей и их парольной фразы). Храните его между обновлениями и перезапусками:
  при потере ключа сохранённые значения нельзя расшифровать, а секреты каталога читаются как незаданные —
  введите их заново. В раздельной установке передайте один ключ Control Plane и всем Worker, работающим с этой БД.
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

### Адрес пользователя в журнале действий

Браузер обращается к backend через nginx контейнера `frontend`, поэтому адрес соединения
для backend — это адрес nginx. Чтобы в журнале действий был адрес пользователя, backend
доверяет заголовку `X-Forwarded-For` от обратных прокси из списка
`AUDIT_USER_ACTIVITY_TRUSTED_PROXIES` (адрес или CIDR, через запятую). В журнал попадает
крайний правый адрес заголовка: его дописывает сам прокси, всё левее мог подделать клиент.

- По умолчанию — `172.16.0.0/12`: стандартные сети Docker, откуда `frontend` проксирует `/api/`.
- Если Docker на VM использует другие диапазоны, укажите сеть compose-проекта:
  `docker network inspect <проект>_default`.
- Пустая переменная отключает доверие: в журнал идёт адрес nginx.
- Если перед `frontend` стоит ещё один прокси, в журнале будет его адрес.

Порт backend (`BACKEND_PORT`, по умолчанию `8080`) опубликован на VM. Клиент из доверенного
диапазона, обратившийся к нему напрямую, может подделать адрес в журнале. Если прямой доступ
к порту не нужен, опубликуйте его только на loopback: `BACKEND_PORT=127.0.0.1:8080`.

### Куда пишет журнал действий

По умолчанию backend пишет события журнала в таблицу `user_activity_events` своей базы.
Перевод журнала на Kafka настраивается четырьмя переменными:

| Переменная | По умолчанию | Что делает |
| --- | --- | --- |
| `AUDIT_USER_ACTIVITY_SINK` | `jdbc` | `kafka` — backend публикует события в топик вместо записи в базу |
| `AUDIT_USER_ACTIVITY_KAFKA_TOPIC` | `user-activity-events` | топик, в который пишутся и из которого читаются события |
| `AUDIT_USER_ACTIVITY_KAFKA_CONSUMER_ENABLED` | `false` | `true` — включается читатель топика: прочитанные события записываются в базу журнала |
| `AUDIT_USER_ACTIVITY_KAFKA_GROUP_ID` | `user-activity-audit` | группа потребителя читателя |

Соединение с кластером — стандартные настройки Spring Kafka: `SPRING_KAFKA_BOOTSTRAP_SERVERS`,
а при необходимости `SPRING_KAFKA_PRODUCER_*`, `SPRING_KAFKA_CONSUMER_*` и `SPRING_KAFKA_SSL_*`.
Адаптеры включаются только этими переменными; пока они не заданы, Kafka не используется вовсе.

| Режим | Настройки | Где хранится журнал |
| --- | --- | --- |
| база (по умолчанию) | `SINK=jdbc`, читатель выключен | таблица в базе platform |
| Kafka | `SINK=kafka` | топик; хранит отдельный сервис аудита |
| сервис аудита | читатель включён (`SINK=jdbc` в этом экземпляре) | экземпляр читает топик и складывает события в свою базу |

Читатель подтверждает смещение только после записи батча, а запись в базу идемпотентна:
повторная доставка сообщения не создаёт второй строки. Чужие и битые сообщения пропускаются.
Запись, которую база отвергает и по отдельности, после нескольких попыток тоже пропускается —
с отчётом о потере в журнале читателя ([Журнал действий](../operations/activity-journal.md#как-читать-события-вне-интерфейса)).

С Kafka доказательные события (вход, роли, секреты) пишутся уже после коммита операции:
транспорт не разделяет транзакцию.

### Доставка событий

Отказ хранилища не теряет события сразу. Батч, который хранилище не приняло, остаётся в очереди
повтора и повторяется с растущей паузой (от секунды до минуты), пока хранилище не примет его.
Когда всё накопленное записано, в журнал попадает отчёт о сбое — событие `AUDIT_DELIVERY_FAILED`
с действием `audit.delivery_recovered`; если часть событий потеряна — `audit.delivery_lost`
с неуспешным результатом и текстом ошибки. То же событие пишется после записи пакета,
выгруженного на диск перед прошлой остановкой.

| Переменная | По умолчанию | Что делает |
| --- | --- | --- |
| `AUDIT_USER_ACTIVITY_SPOOL_DIR` | пусто | локальный буфер на диске: события, не записанные к моменту остановки, выгружаются сюда и записываются при следующем старте |

В compose-развёртывании переменные политики журнала перечислены в `deploy/compose.prod.yml`
и попадают в контейнер из `.env.prod`; каталоги архива и буфера должны лежать на томе, который
переживает пересоздание контейнера. Каталог буфера задаётся отдельным для каждого экземпляра:
два экземпляра с общим каталогом запишут выгруженные события одного в базу другого. Пока переменная пуста, буфер выключен:
при остановке журнал сливается синхронно (до десяти секунд повторов), а что не успело —
теряется с ошибкой `user_activity_events_lost` в журнале приложения; число потерянных с момента
запуска показывает карточка «Потеряно» на странице журнала.
Остановка контейнера даёт backend 60 секунд (`stop_grace_period`): после SIGTERM писатель журнала
до 15 секунд дописывает накопленное и лишь затем выгружает остаток в локальный буфер.

### Что записывается

Журнал делится на десять категорий; у каждой свой включатель и срок хранения:

| Категория | Что попадает |
| --- | --- |
| `auth` | вход, неудачный вход, выход, истёкшая сессия и входы, принудительно прерванные платформой, отказ в доступе — на любом запросе, включая чтение |
| `user_mutation` | изменения через REST: проекты, расписания, профили запуска, серверы MCP, вебхуки, команды |
| `scheduler_mutation` | запуски по расписанию |
| `assistant` | запросы ассистенту и решения по его предложениям |
| `user_view` | пассивные операции: кто какой ресурс, список или журнал открыл — без содержимого, повторы слиты |
| `secret_view` | создание и показ ключей и токенов — без значения |
| `admin` | настройки платформы, роли и учётные записи, состав команд, настройки самого журнала |
| `export` | выгрузка журнала, доступ к его записям, очистка и архивирование строк, найденные нарушения целостности |
| `api_key_used` | использование API-ключей |
| `system` | события без пользователя: жизненный цикл запусков, гейты, вызовы агента, публикация, исходящие вызовы интеграций, отчёты о доставке, недоступность и возвращение компонентов платформы |

Все категории по умолчанию включены, в том числе `user_view` (просмотры записываются); срок хранения по умолчанию —
365 дней для каждой категории. В каждом событии есть идентификатор сессии и способ входа
(`session`, `oidc`, `api_key`), имя экземпляра, который записал событие, а у неуспешного
действия — код и полный текст ошибки после маскировки.

Изменение сущности несёт разницу её полей (`details.changes` — было и стало), создание —
состояние после, удаление — состояние до. В разницу попадают идентификаторы и параметры
настройки, а не содержимое: у правил проекта остаётся только размер, у вебхука — факт наличия
токена, у сервера MCP — конфигурация, в которой секреты заменены ссылками.

### Политика ведения журнала

Политика задаётся конфигурацией, а не интерфейсом: в рантайме её обойти нельзя. Без переменных действует политика по умолчанию: обязательны все категории, кроме `assistant` (её можно выключить, а срок менять — только от границы), просмотры записываются, срок хранения любой категории — не меньше 365 дней. Переменная с пустым значением снимает соответствующую часть политики.

| Переменная | По умолчанию | Что делает |
| --- | --- | --- |
| `AUDIT_USER_ACTIVITY_MANDATORY_CATEGORIES` | `auth,admin,export,user_mutation,scheduler_mutation,secret_view,api_key_used,system,user_view` | категории через запятую, которые нельзя выключить и которым нельзя изменить срок хранения; пусто — обязательных нет |
| `AUDIT_USER_ACTIVITY_MIN_RETENTION_DAYS` | `365` | нижняя граница срока хранения для любой категории; `0` — без границы |
| `AUDIT_USER_ACTIVITY_ARCHIVE_DIR` | пусто | каталог для архивных пакетов (формат контракта событий, файл с контрольной суммой); строки удаляются только после записи архива |
| `AUDIT_USER_ACTIVITY_STORAGE_MAX_ROWS` | `0` | квота журнала в строках; `0` — без квоты |
| `AUDIT_USER_ACTIVITY_CHAIN_KEY` | пусто | ключ хеша строк журнала и головы цепочки (HMAC-SHA256). Для цепочки с ключом обязателен и одинаков на всех экземплярах; без ключа хеш — SHA-256, который пересчитает всякий, у кого есть запись в базу, а экземпляр с профилем `prod` пишет при старте предупреждение `user_activity_chain_unkeyed`. Ключ держат вне базы; после смены прежний ключ вносят в следующую переменную. В Kubernetes манифестов ключ читается из необязательного `audit-chain-key` Secret (`hgsdlc-runtime` или `split-secret-store`) — см. README комплектов `deploy/k8s` и `deploy/k8s-split` |
| `AUDIT_USER_ACTIVITY_CHAIN_PREVIOUS_KEYS` | пусто | прежние ключи через запятую — ими сверяются строки, записанные до смены ключа |
| `AUDIT_USER_ACTIVITY_SOURCE_NODE` | `HOSTNAME`, иначе имя хоста | имя экземпляра в каждом событии |
| `AUDIT_USER_ACTIVITY_TRUSTED_PROXIES` | пусто | обратные прокси (IP или CIDR через запятую), которым доверяем `X-Forwarded-For` |

Попытка выключить обязательную категорию, изменить срок обязательной категории или задать срок
вне допустимого диапазона (1…3650 дней) отклоняется и записывается в журнал действием
`audit.category.rejected` — с кодом `policy_violation` или `invalid_value`; то же делает `enabled: false`
обязательной категории в переменных и YAML — категория остаётся включённой. Очистка идёт раз в сутки:
строки с истёкшим сроком удаляются порциями, и каждая партия отмечается событиями `JOURNAL_ARCHIVED`
и `JOURNAL_PURGED`. При заданной квоте действуют два порога: на 80 % (`storage-warn-percent`) в журнал
приложения пишется предупреждение, на 95 % (`storage-force-percent`) старейшие строки уходят в архив
и удаляются, пока в журнале не останется 80 % квоты. Принудительная очистка трогает только строки
старше границы — наибольшей из минимального срока хранения и сроков обязательных категорий:
моложе минимального срока не удаляется ничего, а срок необязательной категории она не гарантирует.
Если удалить нечего, в журнал приложения пишется предупреждение `user_activity_storage_overflow_blocked`.

Ужесточение прав на таблицу журнала работает только с отдельной ролью приложения
(`POSTGRES_APP_USER`, `POSTGRES_APP_PASSWORD` в `.env`): пока backend подключается владельцем базы,
скрипт прав ничего не меняет. Порядок перехода — в [Журнале действий](../operations/activity-journal.md#права-на-таблицу-журнала).

Перечень категорий и типов событий, контракт записи и полная таблица настроек — на странице
[«Журнал действий»](../operations/activity-journal.md).

Не добавляйте `.env.prod` в Git.

## Авторизация Qwen в контейнере

HG SDLC не выполняет интерактивный login внутри backend-контейнера. Подготовьте рабочий Qwen `settings.json` на доверенной машине согласно способу авторизации вашей поставки Qwen, проверьте его локальным Qwen CLI и перенесите на VM:

```bash
sudo install -o 10001 -g 10001 -m 600 /path/to/qwen-settings.json /opt/hgsdlc/secrets/qwen-settings.json
```

Compose монтирует файл read-only в `/home/app/.qwen/settings.json`. Контейнер запускается от пользователя `app`, поэтому файл должен быть доступен для чтения контейнеру. Если ваша конфигурация использует переменные окружения, добавьте их через защищённый механизм deployment, а не в Flow YAML или Git.

Проверяемая цепочка выглядит так:

```text
Qwen credentials на host
  → QWEN_SETTINGS_FILE в .env.prod
  → read-only mount /home/app/.qwen/settings.json
  → qwen --acp внутри backend
```

## Подготовить workspace и БД

Дайте пользователю контейнера с UID `10001` доступ на запись в `WORKSPACE_HOST_PATH`. При первом запуске `standalone` создаёт `.hgsdlc-volume-id` в этом каталоге. Для заранее подготовленного тома можно указать его UUID в `HGSDLC_WORKER_WORKSPACE_VOLUME_ID` в `.env.prod`. При обновлении сохраните прежние UUID, каталог и явно заданный `HGSDLC_WORKER_ID`. Для новой установки используется `worker_solo`.

Рабочие каталоги запусков на хосте находятся в `WORKSPACE_HOST_PATH/runs/<runId>/`. В контейнере путь начинается с корня смонтированного workspace.

Backend применяет миграции Liquibase при запуске. На чистой установке он создаёт схему в ходе `bootstrap.sh`. При переходе существующей установки он обновляет схему в ходе обычного запуска через `deploy.sh`. [Порядок перехода](../operations/upgrading.md#переход-на-кластерную-конфигурацию)

## Первый запуск

Создайте одноразовый пароль первого администратора без записи в history:

```bash
read -rsp "Initial admin password: " HGSDLC_INITIAL_ADMIN_PASSWORD
printf '\n'
sudo install -o 10001 -g 10001 -m 600 /dev/null /opt/hgsdlc/secrets/initial-admin-password
printf '%s' "$HGSDLC_INITIAL_ADMIN_PASSWORD" | sudo tee /opt/hgsdlc/secrets/initial-admin-password >/dev/null
unset HGSDLC_INITIAL_ADMIN_PASSWORD
```

Пароль должен содержать не менее 6 символов. Запустите bootstrap:

```bash
cd /opt/hgsdlc/compose
bash ./bootstrap.sh ./.env.prod
```

Bootstrap создаёт первого `ADMIN`, только если база новая и пользователей нет, затем пересоздаёт backend без bootstrap-secret. После успешного входа удалите secret:

```bash
sudo rm /opt/hgsdlc/secrets/initial-admin-password
```

Для последующих обновлений используйте `./deploy.sh ./.env.prod`. При переходе на кластерную конфигурацию остановите прежний frontend и backend, подтвердите выход писателей и сохраните согласованный снимок перед запуском. [Порядок перехода](../operations/upgrading.md#переход-на-кластерную-конфигурацию)

## Проверка

```bash
docker compose --env-file .env.prod -f compose.prod.yml ps
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
curl -fsS http://127.0.0.1/healthz
docker compose --env-file .env.prod -f compose.prod.yml logs --tail=200 backend
```

Если порты переопределены, используйте значения `BACKEND_PORT` и `FRONTEND_PORT` из `.env.prod`.

## Остановка

```bash
docker compose --env-file .env.prod -f compose.prod.yml down
```

Не добавляйте `-v`, если требуется сохранить базу. Обновление, rollback и backup описаны в [эксплуатационном руководстве](../operations/README.md).

## Раздельный запуск двух API и двух worker

В этом варианте отдельный frontend направляет запросы в сервис `backend` с двумя API. Два worker используют одну PostgreSQL и общий workspace с отдельными каталогами сессий Qwen. Для штатного drain нужен Docker Compose с поддержкой `pre_stop`. [Lifecycle hooks в Docker Compose](https://docs.docker.com/compose/how-tos/lifecycle/)

В чистом checkout скопируйте `deploy/.env.split.example` в отдельный файл вне репозитория и укажите абсолютный путь к нему в `compose_env_file`. В этом файле задайте `HGSDLC_BUILD_COMMIT` и `HGSDLC_IMAGE_TAG` равными результату `git rev-parse HEAD`. Заполните настройки PostgreSQL, постоянный ключ `HGSDLC_SECRET_STORE_ENCRYPTION_KEY`, постоянный UUID `HGSDLC_WORKER_WORKSPACE_VOLUME_ID` и `QWEN_SETTINGS_FILE`. Используйте служебный Qwen-профиль, читаемый UID `10001`.

В split и standalone интерфейс и preflight читают один каталог моделей из PostgreSQL. Воркеры, запускающие одного агента, должны получать одинаковый список моделей. После настройки команды в Runtime нажмите «Проверить агента». При обновлении существующей установки согласованно переключите API и воркеры на новую версию. Каталог заполнится при следующей проверке или запросе списка.

Из корня репозитория выполните проверку, затем соберите теги набора. Проверка образов извлекает фактические JAR, записывает их SHA-256 и сверяет версии сборки и Qwen.

```bash
bash deploy/tests/verify-backend-images.sh
docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml config --quiet
docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml build backend worker-1 frontend
```

Для первой установки подготовьте имя администратора и одноразовый файл пароля, как в [первом запуске](#первый-запуск), и укажите их в `INITIAL_ADMIN_USERNAME` и `INITIAL_ADMIN_PASSWORD_FILE`. На новой БД запустите PostgreSQL, один API с bootstrap-секретом и frontend.

```bash
docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml -f deploy/compose.bootstrap.yml \
  up -d --wait --no-build --scale backend=1 postgres backend frontend
```

Войдите через frontend на порту `FRONTEND_PORT` (по умолчанию `8080`). Затем примените штатный набор. Он снимает bootstrap-монтаж и запускает обе реплики API и оба worker.

```bash
docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml up -d --wait --no-build
docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml ps --filter status=running
```

Проверьте шесть работающих контейнеров и две записи `READY` с разными адресами в `run_workers`. После пересоздания API удалите файл одноразового пароля. Сессии Qwen сохраняются на workspace в `.qwen-runtime/worker-1` и `.qwen-runtime/worker-2`.

Профиль Compose задаёт `-Xmx2g` для JVM каждого worker. Для своего стенда укажите `HGSDLC_WORKER_JAVA_OPTS` в env-файле. Для пересборки только образа worker с той же ревизией приложения можно задать отдельный `HGSDLC_WORKER_IMAGE_TAG`. Лимиты ACP, Assistant и бенчмарков задаются в разделе «Лимиты на один воркер». JVM сборок и тестов используют память отдельно от heap приложения.

Перед переносом пары в Kubernetes запишите SHA-256 JAR из запущенных контейнеров и OCI revision обоих образов. В Kubernetes используйте эти же теги API и worker.

### Обновление раздельной установки

Сначала используйте Compose-файл и env-файл текущей установки. Для раздельной поставки остановите worker, затем API и frontend. Для прежней standalone-поставки остановите её backend и frontend. Подтвердите выход писателей и сохраните PostgreSQL, workspace, идентификаторы томов и воркеров и исходный ключ шифрования. [Порядок перехода](../operations/upgrading.md#переход-на-кластерную-конфигурацию)

Подготовьте целевой Compose-проект с существующей PostgreSQL и нужным workspace. Если меняете топологию, проверьте фактические тома и подключение к БД. Compose может создать отдельный том при смене имени проекта. Укажите новые теги согласованного комплекта и запустите PostgreSQL и одну реплику API без bootstrap-монтажа.

```bash
docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml \
  up -d --wait --no-build --scale backend=1 postgres backend
docker compose --env-file "$compose_env_file" -f deploy/compose.split.yaml \
  up -d --wait --no-build
```

Первая команда дожидается готовности API после миграций PostgreSQL. Вторая запускает полный набор. Проверьте готовность воркеров, пустую историю Run при первом переходе, проекты и приостановленные расписания. [Проверка результата и граница отката](../operations/upgrading.md)

[Назад: локальная установка](local-installation.md) · [Далее: первичная настройка](first-run.md)
