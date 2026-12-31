# Изолированный split-стенд D4

При смене имён на существующем стенде выполните [переход на Control Plane](../../docs/user-guide/operations/upgrading.md#смена-имён-в-раздельной-установке) перед применением манифестов.

Стенд рассчитан на контекст `docker-desktop` и namespace `hgsdlc-worker-v2-split-check`. PostgreSQL и workspace используют собственные claims класса `hgsdlc-local-retain`. Класс хранения уже должен существовать. Provisioner должен предоставлять пустой workspace, доступный на запись UID 10001, и PostgreSQL-том, доступный UID 70. `split-workspace` хранит логическую identity тома в `.hgsdlc-volume-id`. Значение для нового одноразового стенда задаёт `workspace-volume-id` в [workloads/kustomization.yaml](workloads/kustomization.yaml). Менять identity уже заполненного тома нельзя.

Каждая реплика worker хранит кэш Maven, npm и Gradle на `split-workspace`. [Кэш зависимостей сборок](../k8s/README.md#кэш-зависимостей-сборок)

`worker-id-prefix` в [workloads/kustomization.yaml](workloads/kustomization.yaml) вместе с порядковым номером StatefulSet задаёт `HGSDLC_WORKER_ID`. Штатная реплика сохраняет ID `docker-desktop/hgsdlc-worker-v2-split-check/hgsdlc-worker-0`. Для существующего стенда с изменённой конфигурацией подберите префикс по прежним ID. [Конфигурация ID воркера](../k8s/README.md)

## Образы и входные данные

Для запуска Codex и Claude Code с предустановленными мостами используйте [отдельный образ worker и Kustomize для двух вариантов](../k8s-agents/README.md).

Из чистого checkout собрать `control-plane-runtime` и `worker-runtime` с одной ревизией. Worker включает Qwen Code 0.33.1. Оба образа должны быть загружены на узел Docker Desktop. Манифесты используют `imagePullPolicy: Never`.

```sh
revision=$(git rev-parse HEAD)
bash deploy/tests/verify-backend-images.sh
docker build --target control-plane-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc/control-plane:d4-local .
docker build --target worker-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc-worker-v2/worker-runtime:d4-local .
```

Для приёмки подставить неизменяемые теги из одной ревизии через `images` в overlay. Сверить ID образов и SHA-256 JAR из Pod с проверенной парой перед повторным использованием в D5.

Укажите в `AGENT_DIR` отдельный закрытый каталог вне Git. Сохраните в нём два обычных файла на одном уровне. Для Codex достаточно `profile.yaml` и `codex-v1` с ключом, полученным из хранилища секретов. Содержимое `profile.yaml`

```yaml
codex:
  connection:
    baseUrl: https://gateway.example.org/openai/v1
    apiKeyFile: codex-v1
    defaultModel: GLM-5.2
```

Для Codex нужен Responses API. Для Claude, Qwen и GigaCode укажите в `baseUrl` префикс Anthropic Messages, например `https://gateway.example.org/anthropic`. Поля `baseUrl`, `apiKeyFile`, `defaultModel` обязательны. Для частного центра сертификации добавьте в каталог его доверенный PEM и укажите `caFile: gateway.pem` внутри `connection`. [Профиль для всех четырёх агентов](../../docs/user-guide/getting-started/coding-agents.md#пример-profileyaml)

Worker читает весь каталог Secret в режиме read-only по пути `/run/secrets/hgsdlc-agents` (`HGSDLC_AGENT_PROFILE_FILE=/run/secrets/hgsdlc-agents/profile.yaml`, `HGSDLC_AGENT_AUTH_MODE=profile`). Control Plane не получает доступ к каталогу. Для запуска нужен образ с установленным мостом выбранного агента. Если мастер открылся с Qwen, нажмите «Проверить агента», закройте сообщение об отсутствующей конфигурации, выберите Codex и повторите проверку. Сохраните модель из списка.

Подготовить новые файлы только для этого стенда. Использовать постоянный ключ шифрования длиной 32 байта в Base64 для его PostgreSQL. `split-agents-v1` читает только worker, а bootstrap-пароль монтируется только в Control Plane при отдельном применении `smoke/`.

| Secret | Ключи |
|---|---|
| `split-postgres` | `username`, `password` |
| `split-secret-store` | `encryption-key` |
| `split-agents-v1` | Каталог агента с `profile.yaml` и файлами авторизации |
| `split-bootstrap` | `username`, `password` первоначального администратора, только для `smoke/` |

## Одноразовая подготовка пустой PostgreSQL

Сначала поднимите PostgreSQL. В overlay `smoke/` Control Plane применяет миграции Liquibase при старте, затем создаёт первого администратора. Worker остаётся в нуле реплик.

```sh
ctx=docker-desktop
ns=hgsdlc-worker-v2-split-check
: "${D4_SECRETS_DIR:?Укажите каталог секретов стенда}"
kubectl --context "$ctx" apply -f deploy/k8s-split/namespace.yaml
kubectl --context "$ctx" -n "$ns" create secret generic split-postgres \
  --from-file=username="$D4_SECRETS_DIR/db-user" --from-file=password="$D4_SECRETS_DIR/db-password"
kubectl --context "$ctx" -n "$ns" create secret generic split-secret-store \
  --from-file=encryption-key="$D4_SECRETS_DIR/encryption-key"
kubectl --context "$ctx" -n "$ns" create secret generic split-agents-v1 --from-file="$AGENT_DIR" --dry-run=client -o json |
  jq '.immutable = true' | kubectl --context "$ctx" -n "$ns" create -f -
kubectl --context "$ctx" -n "$ns" create secret generic split-bootstrap \
  --from-file=username="$D4_SECRETS_DIR/admin-user" --from-file=password="$D4_SECRETS_DIR/admin-password"
kubectl --context "$ctx" -n "$ns" apply -k deploy/k8s-split/database
kubectl --context "$ctx" -n "$ns" rollout status sts/split-postgres --timeout=180s
kubectl --context "$ctx" -n "$ns" apply -k deploy/k8s-split/smoke
kubectl --context "$ctx" -n "$ns" rollout status deploy/hgsdlc-control-plane --timeout=240s
deploy/k8s-split/render-workloads.sh | kubectl --context "$ctx" -n "$ns" apply -f -
kubectl --context "$ctx" -n "$ns" rollout status deploy/hgsdlc-control-plane --timeout=240s
kubectl --context "$ctx" -n "$ns" rollout status sts/hgsdlc-worker --timeout=240s
```

Файлы `db-user`, `db-password` и `admin-user` передаются побайтно. Запишите их без завершающего перевода строки. Применение `workloads/` убирает bootstrap-монтирование из Control Plane и запускает worker на подготовленной схеме.

Для обновления существующего раздельного стенда используйте overlay на базе `workloads/` с прежними `split-postgres` и `split-workspace` и исходными секретами. Сначала остановите прежние роли и дождитесь выхода писателей. Примените вариант с нулём реплик `hgsdlc-worker`, дождитесь готовности `deployment/hgsdlc-control-plane`, затем примените целевой вариант с worker. [Команды обновления Kubernetes](../k8s/README.md#обновление-существующей-установки) · [Проверка результата перехода](../../docs/user-guide/operations/upgrading.md#проверка-перед-открытием-доступа)

При выпуске с новым `run-retention-purge` соблюдайте порядок остановки и запуска ролей из предыдущего абзаца. Сохранённый срок хранения завершённых Run (по умолчанию 120 дней) теперь определяет полное удаление истории и workspace. Миграция добавляет диагностику очереди и исторических записей. Первая автоматическая операция выполняется в плановом окне Scheduler в часовом поясе Control Plane. Проверьте срок и часовой пояс до обновления. Если окно наступит до готовности Worker, созданные задания сохранятся. После запуска Worker с прежними owner, PVC и идентификатором тома подберут свою очередь. Смешанные версии Control Plane и Worker в production вне штатного сценария. [Новые правила retention](../../docs/user-guide/operations/upgrading.md#переход-на-полное-удаление-run-по-сроку-хранения)

## Ротация профиля и ключа

1. Создайте новый закрытый каталог `AGENT_DIR_V2`. Поместите туда все файлы нового профиля. Назовите файл нового ключа `codex-v2` и укажите `apiKeyFile: codex-v2` в YAML. Сохраните прежний образ worker, Secret и действующий ключ для совместного отката.
2. Создайте неизменяемый Secret с новым именем. В [шаблоне worker](roles/worker.yaml) замените `volumes[].secret.secretName` для `agent-profile` с `split-agents-v1` на `split-agents-v2`. Примените изменённый манифест через свой overlay.

```bash
kubectl --context "$ctx" -n "$ns" create secret generic split-agents-v2 --from-file="$AGENT_DIR_V2" --dry-run=client -o json |
  jq '.immutable = true' | kubectl --context "$ctx" -n "$ns" create -f -
kubectl --context "$ctx" -n "$ns" apply -k "$overlay"
kubectl --context "$ctx" -n "$ns" rollout status statefulset/hgsdlc-worker
```

3. При замене профиля перезапустите все реплики worker. До обновления каждой реплики остановите назначение новых задач на неё. Дождитесь READY и нажмите «Проверить агента» в Runtime. Перед возвращением реплики в работу сверьте её список моделей с остальными репликами. Общий список моделей обновляется после проверки. Запустите новый Run и проверьте источник входа по журналу поставщика без значений ключей.
4. Если проверка не прошла, верните `split-agents-v1` и соответствующий ему образ worker в шаблон, примените overlay и дождитесь rollout. Если неготовый Pod блокирует откат StatefulSet, после возврата шаблона пересоздайте этот Pod. Проверьте агента повторно.
5. После успешной проверки новой версии отзовите прежний ключ у провайдера и удалите `split-agents-v1` из namespace.

## Git по SSH

При пустой или отсутствующей `HGSDLC_WORKER_GIT_SSH_DIR` скрипт собирает обычный `workloads/`. Для SSH на всех репликах задайте путь внутри worker перед сборкой. Каждый Run может скопировать общий ключ. [Подготовьте ключ без пароля и проверенный known_hosts](../../docs/user-guide/team-setup/scm-providers.md#git-по-ssh-на-worker). Для Merge Request сохраните API-токен.

После создания namespace укажите в `WORKER_GIT_SSH_SOURCE` локальный каталог файлов. Выполните эти команды до применения workloads.

```bash
export HGSDLC_WORKER_GIT_SSH_DIR=/home/app/.ssh
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-worker-git-ssh \
  --from-file=id_ed25519="$WORKER_GIT_SSH_SOURCE/id_ed25519" \
  --from-file=known_hosts="$WORKER_GIT_SSH_SOURCE/known_hosts" \
  --dry-run=client -o yaml | kubectl --context "$ctx" -n "$ns" apply -f -
```

При включённой настройке [компонент git-ssh](git-ssh/) требует оба файла Secret. Init-контейнер с UID 10001 копирует их с правами `0400` в отдельный `emptyDir` в памяти. Worker читает копии через том только для чтения. После замены файлов обновите Secret командой выше и выполните `kubectl --context "$ctx" -n "$ns" rollout restart statefulset/hgsdlc-worker`. Для отключения выполните `unset HGSDLC_WORKER_GIT_SSH_DIR` и повторно примените результат сборки.

## Публичный frontend

После запуска `workloads/` можно отдельно развернуть frontend. Собрать Kubernetes-образ из той же ревизии и загрузить его на узел Docker Desktop. Nginx запускается с UID 101, профилем `RuntimeDefault` и файловой системой только для чтения. PID и временные файлы хранятся в `emptyDir`. Сервис принимает запросы на порту 80, контейнер слушает 8080, а Nginx проксирует `/api/` на `control-plane:8080`.

```sh
frontend_platform=linux/$(kubectl --context "$ctx" get node desktop-control-plane \
  -o jsonpath='{.status.nodeInfo.architecture}')
docker build --platform "$frontend_platform" --target kubernetes -f deploy/frontend.Dockerfile \
  -t hgsdlc-worker-v2/frontend:d4-local .
docker image save --platform "$frontend_platform" hgsdlc-worker-v2/frontend:d4-local | \
  docker exec -i desktop-control-plane ctr --namespace k8s.io images import \
    --platform "$frontend_platform" -
kubectl kustomize deploy/k8s-split/frontend
kubectl --context "$ctx" -n "$ns" apply -k deploy/k8s-split/frontend
kubectl --context "$ctx" -n "$ns" rollout status deploy/frontend --timeout=120s
kubectl --context "$ctx" -n "$ns" port-forward svc/frontend 18081:80
```

С активным port-forward открыть `http://127.0.0.1:18081/` или проверить прокси командой `curl --fail http://127.0.0.1:18081/api/auth/config`.

## Журнал действий

Журнал действий (`docs/user-guide/operations/activity-journal.md`) настроен в манифесте Control Plane. Роль worker его не пишет: манифест воркера не получает ни одной переменной журнала и прав на схему `audit`. Таблица перечисляет все переменные журнала манифеста [roles/control-plane.yaml](roles/control-plane.yaml), и только их:

| Переменная | Где | Значение |
|---|---|---|
| `USER_AUDIT_ARCHIVE_DIR` | Control Plane, только с компонентом `audit-archive` | `/var/lib/hgsdlc/audit-archive` — архивные пакеты на PVC `audit-archive` (см. ниже); без компонента переменная не задана. Очистку ведёт только Control Plane |
| `USER_AUDIT_TRUSTED_PROXIES` | Control Plane | ключ `audit-trusted-proxies` configMap `split-runtime`, `optional: true` — адреса или CIDR обратных прокси (ingress-контроллера), чьему `X-Forwarded-For` доверяет журнал; без него в журнал идёт адрес самого прокси. Диапазон у каждого кластера свой, поэтому умолчания нет |
| `USER_AUDIT_PURGE_WITHOUT_ARCHIVE` | Control Plane | ключ `audit-purge-without-archive` configMap `split-runtime`, `optional: true` — `true` разрешает с профилем `prod` удалять истёкшие строки без архивной копии; без него строки остаются, а очистка пишет предупреждение `user_activity_purge_blocked` |
| `USER_AUDIT_ALLOW_EMPTY_MANDATORY_CATEGORIES` | Control Plane | ключ `audit-allow-empty-mandatory-categories` configMap `split-runtime`, `optional: true` — `true` принимает пустой список обязательных категорий; без него экземпляр с таким списком под `prod` не стартует |
| `USER_AUDIT_DB_URL` | Control Plane | ключ `audit-db-url` configMap `split-runtime`, `optional: true`; без него журнал живёт в базе платформы, в схеме `audit` |
| `USER_AUDIT_DB_USERNAME`, `USER_AUDIT_DB_PASSWORD` | Control Plane | ключи `username`, `password` Secret `hgsdlc-audit-postgres`, `optional: true`; пустые учётные данные берутся от базы платформы |
| `USER_AUDIT_DB_MAINTENANCE_URL` | Control Plane | ключ `audit-db-maintenance-url` configMap `split-runtime`, `optional: true` — адрес базы, к которой подключается роль очистки журнала |
| `USER_AUDIT_DB_MAINTENANCE_USERNAME`, `USER_AUDIT_DB_MAINTENANCE_PASSWORD` | Control Plane | ключи `maintenance-username`, `maintenance-password` Secret `hgsdlc-audit-postgres`, `optional: true` — учётная запись роли очистки, которой дано удалять строки журнала (у роли приложения права удалять нет) |
| `USER_AUDIT_STATE_DIR` | Control Plane | `/var/lib/hgsdlc/user-activity-state` — каталог состояния доставки журнала (метка потерянных после сбоя событий) на `emptyDir`, который переживает перезапуск контейнера внутри Pod, но не пересоздание Pod |

Пределы пула и запросов базы журнала (`USER_AUDIT_DB_POOL_MAX_SIZE`, `USER_AUDIT_DB_CONNECTION_TIMEOUT_MS`, `USER_AUDIT_DB_QUERY_TIMEOUT_MS`, `USER_AUDIT_DB_READ_TIMEOUT_MS`, `USER_AUDIT_DB_MAINTENANCE_TIMEOUT_MS`) и `USER_AUDIT_DB_DRIVER_CLASS_NAME` манифесты не передают: действуют значения приложения по умолчанию.

Роль очистки журнала — необязательная отдельная учётная запись: логин создаёт владелец базы, права ей выдаёт `deploy/sql/audit-schema-grants.sql` (запуск с `-v maintenance_user=<роль очистки>`). Три ключа `audit-db-maintenance-url`, `maintenance-username`, `maintenance-password` задаются вместе. Без них очистка идёт подключением приложения: от владельца базы удаление разрешено, а отдельной роли приложения база его отказывает, и строки остаются. При старте Control Plane проверяет права роли очистки и пишет недостающее в журнал приложения (`user_activity_purge_role_not_ready`).

Очистка строк — задача планировщика Control Plane: её выполняет только Control Plane, поэтому с профилем `prod` удаление без архива требует либо архива у Control Plane, либо явного `audit-purge-without-archive=true`. По умолчанию комплект архива у Control Plane не задаёт, и истёкшие строки остаются (в журнале приложения — `user_activity_purge_blocked` с `reason=no_archive`).

Архив у Control Plane подключается компонентом [audit-archive](audit-archive/): он создаёт PVC `audit-archive` (класс `hgsdlc-local-retain`, `ReadWriteOnce`, 8Gi — замените класс и размер под кластер в [pvc.yaml](audit-archive/pvc.yaml)), подключает его к Pod Control Plane в `/var/lib/hgsdlc/audit-archive`, задаёт `USER_AUDIT_ARCHIVE_DIR` и ставит `replicas: 1` у `hgsdlc-control-plane`: том `ReadWriteOnce` нельзя подключить к двум Pod одновременно. Чтобы включить архив, добавьте в `kustomization.yaml` комплекта строку `components: [audit-archive]` (для комплекта, собирающего роли из `deploy/k8s-split/roles`, — путь к этому каталогу) и примените комплект; без этой строки манифесты ролей не ссылаются на PVC `audit-archive`, и комплект без него стартует как прежде. Два Pod Control Plane с одним томом требуют класса хранения с `ReadWriteMany`: в этом случае уберите `replicas: 1` из [control-plane.yaml](audit-archive/control-plane.yaml).

Пакет архива — записи контракта событий; опись рядом (формат `sha256sum`) несёт сумму SHA-256 содержимого, и та же сумма названа в событии `journal.archived`. Каталог, который есть, но не принимает запись, архивом не считается: `audit.policy.applied` называет `archive_enabled: false` с `archive_unavailable_reason`, а очистка под `prod` блокируется с `reason=archive_unavailable`.

База журнала — своё подключение, отдельное от подключений платформы. С отдельной базой журнала права на неё выдаются отдельно: роли приложения — `deploy/sql/audit-schema-grants.sql` на этой базе, роли очистки — тот же запуск с `-v maintenance_user=<роль очистки>`. Задайте `audit-db-url` (и при необходимости секрет с учётными данными), чтобы вынести журнал в отдельную физическую базу; схему в ней ведёт changelog журнала (`db/changelog/audit/`) — на экземпляре с включённым Liquibase, от владельца этой базы (см. [База журнала](../../docs/user-guide/operations/activity-journal.md#база-журнала)).

## Наблюдение

```sh
kubectl kustomize deploy/k8s-split
kubectl --context "$ctx" -n "$ns" get deploy,sts,pod,svc,endpointslice,pvc
kubectl --context "$ctx" -n "$ns" port-forward svc/control-plane 18080:8080
```

Публичные маршруты можно проверить в другом терминале при активном port-forward.

```sh
curl --fail http://127.0.0.1:18080/actuator/health/readiness
curl --fail http://127.0.0.1:18080/api/auth/config
```

HTTP API доступен через `control-plane:8080`. Worker рекламирует `http://hgsdlc-worker-0.hgsdlc-workers.hgsdlc-worker-v2-split-check.svc.cluster.local:8080`. Headless Service публикует адрес и в `STARTING` или `DRAINING`. Готовность подтверждается worker readiness и записью текущего поколения в PostgreSQL. Публичный доступ к API для smoke получается через port-forward сервиса `control-plane`.

Перед выводом реплики платформенный оператор получает `worker_id` и `incarnation_id` из `GET /api/runtime/server-state/workers` и передаёт их в JSON запроса `POST /api/runtime/server-state/workers/drain`. Успешный запрос и его повтор возвращают 204 для того же поколения. Запрос устаревшего поколения отклоняется. В состоянии `DRAINING` worker продолжает heartbeat и обслуживание закреплённой работы, а новые назначения обходят эту реплику.

Кнопка «Остановить воркер» в разделе «Настройки → Воркеры» отправляет `POST /api/runtime/server-state/workers/shutdown` для выбранного поколения. Ответ 202 означает, что команда сохранена и новые назначения на реплику закрыты. Активные Run переходят через `STOPPING` в `CANCELLED` с причиной «Воркер остановлен оператором». Незавершённые кейсы этой реплики также отменяются. В мониторинге `STOPPED` появляется после подтверждения выхода процессов. После этого реплику можно убрать или перезапустить средствами развёртывания. Остановка закреплённого владельца зеркала приостанавливает публикацию и опрос PR каталога до его возвращения.

Штатное завершение worker начинает loopback `POST /internal/worker/control/drain` через `preStop`. Обработчик перекрывает новые тики и ждёт уже принятую работу. Из общего бюджета 120 секунд до 15 секунд резервируются на принудительную остановку и подтверждение выхода. После подтверждения остановки писателей прерванные RUNNING получают `CRASHED` с причиной `worker_shutdown`. При неподтверждённом завершении обработчик возвращает 503, и следующее поколение проходит проверку выхода предшественника. Общий grace period Pod составляет 180 секунд. Для запуска нужен образ с обработчиком `HGSDLC_WORKER_LOCAL_CONTROL_ENABLED`. Контейнер работает с личным PID namespace, Tini как PID 1, `RuntimeDefault` и без service account token.

Аварийный сценарий S8 требует отдельного доверенного источника доказательств, который привяжет `worker_id`, incarnation и том к точному контейнеру и подтвердит уход прежних писателей. Базовые манифесты не подключают источник. После аварии незакрытое поколение оставляет worker в `STARTING`. Реальный Qwen, F2, публикация подтверждений и приёмка S8 проверяются отдельно.


Control Plane передаёт системные поручения Scheduler нужной реплике Worker по приватному порту 8081 (имя порта `scheduler` в headless Service). NetworkPolicy допускает этот порт только для Pod Control Plane в том же namespace. Ingress и frontend/Nginx проксируют публичные API-маршруты; в split Compose порт 8081 доступен в сети контейнеров без публикации на хосте. Запрос дополнительно подписывается HMAC для версии протокола, invocation ID, пути и конкретного поколения Worker, используя ключ транспорта `hgsdlc.scheduler.transport-key` (Base64 32 байта), по умолчанию отдельный производный ключ от общей настройки шифрования HGSDLC. При задании отдельного ключа он должен совпадать у Control Plane и Worker. Публичный порт Worker 8080 запрещает все маршруты `/internal/scheduler/**`. В standalone действует локальный Java-адаптер.

## Файловая изоляция worker

Шаблон worker содержит `HGSDLC_WORKER_AGENT_SANDBOX=landlock`. Для установки
нужны Linux с Landlock ABI ≥ 3 и разрешённые вызовы Landlock и openat2.
Проверьте `hgsdlc-process-supervisor self-check landlock` с UID worker и
штатным seccomp. Отказ останавливает запуск. Используйте один образ Java и
Rust с протоколом v2 при обоих значениях параметра.

Подготовьте PVC `split-dependencies` отдельным доверенным процессом. Рабочие
Pod монтируют его только для чтения в `/var/cache/hgsdlc/dependencies`.
Для Gradle разместите в нём `modules-2` совместимой версии. Заполняйте кеш
проверенными публичными зависимостями без настроек, ключей и данных Run.
Для Maven и npm используйте доверенный прокси и приватные каталоги записи.
Проверьте чтение в двух Run и сохранность содержимого после сборок.
В Compose ту же роль выполняет том `dependencies`. Для Docker Desktop
используйте Linux-том, поскольку доступ к bind mount хоста может отличаться.

Доступ на запись распространяется на весь Run, включая `.hgsdlc/acp/process.json`.
Политику сети задавайте отдельно. Worker с `profile` пропускает login-профили
Bash. Локальный `bash -lc` загружает их. Режим по умолчанию для standalone
и делегированного cgroup — `off`.

До выпуска соберите один образ и проверьте его сначала в режиме `off`,
затем на отдельном тестовом worker с Landlock. Пройдите матрицу CLI,
остановите выдачу новой работы и дождитесь подтверждённой остановки всех
деревьев. Проверьте прежний workspace и продолжение сессии после перезапуска.
Включайте параметр на остальных worker только после приёмки. При ошибке
запишите этап, errno и ABI без содержимого профиля. Для отката явно задайте
`off` и пересоздайте worker с теми же образом и томом. Очистка ENV сохранится.
