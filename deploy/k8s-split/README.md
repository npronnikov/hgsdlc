# Изолированный split-стенд D4

Стенд рассчитан на контекст `docker-desktop` и namespace `hgsdlc-worker-v2-split-check`. PostgreSQL и workspace используют собственные claims класса `hgsdlc-local-retain`. Класс хранения уже должен существовать. Provisioner должен предоставлять пустой workspace, доступный на запись UID 10001, и PostgreSQL-том, доступный UID 70. `split-workspace` хранит логическую identity тома в `.hgsdlc-volume-id`. Значение для нового одноразового стенда задаёт `workspace-volume-id` в [workloads/kustomization.yaml](workloads/kustomization.yaml). Менять identity уже заполненного тома нельзя.

Каждая реплика worker хранит кэш Maven, npm и Gradle на `split-workspace`. [Кэш зависимостей сборок](../k8s/README.md#кэш-зависимостей-сборок)

`worker-id-prefix` в [workloads/kustomization.yaml](workloads/kustomization.yaml) вместе с порядковым номером StatefulSet задаёт `HGSDLC_WORKER_ID`. Штатная реплика сохраняет ID `docker-desktop/hgsdlc-worker-v2-split-check/hgsdlc-worker-0`. Для существующего стенда с изменённой конфигурацией подберите префикс по прежним ID. [Конфигурация ID воркера](../k8s/README.md)

## Образы и входные данные

Из чистого checkout собрать `control-plane-runtime` и `worker-runtime` с одной ревизией. Worker включает Qwen Code 0.20.1. Оба образа должны быть загружены на узел Docker Desktop. Манифесты используют `imagePullPolicy: Never`.

```sh
revision=$(git rev-parse HEAD)
bash deploy/tests/verify-backend-images.sh
docker build --target control-plane-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc/control-plane:d4-local .
docker build --target worker-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc-worker-v2/worker-runtime:d4-local .
```

Для приёмки подставить неизменяемые теги из одной ревизии через `images` в overlay. Сверить ID образов и SHA-256 JAR из Pod с проверенной парой перед повторным использованием в D5.

Подготовить новые файлы только для этого стенда. Использовать постоянный ключ шифрования длиной 32 байта в Base64 для его PostgreSQL. `split-qwen` читает только worker, а bootstrap-пароль монтируется только в API при отдельном применении `smoke/`.

| Secret | Ключи |
|---|---|
| `split-postgres` | `username`, `password` |
| `split-secret-store` | `encryption-key`; необязательно `audit-chain-key` — ключ хеша строк журнала действий (см. [Журнал действий](#журнал-действий)) |
| `split-qwen` | `settings.json` для стендовой учётной записи Qwen |
| `split-bootstrap` | `username`, `password` первоначального администратора, только для `smoke/` |

## Одноразовая подготовка пустой PostgreSQL

Сначала поднимите PostgreSQL. В overlay `smoke/` API применяет миграции Liquibase при старте, затем создаёт первого администратора. Worker остаётся в нуле реплик.

```sh
ctx=docker-desktop
ns=hgsdlc-worker-v2-split-check
: "${D4_SECRETS_DIR:?Укажите каталог секретов стенда}"
kubectl --context "$ctx" apply -f deploy/k8s-split/namespace.yaml
kubectl --context "$ctx" -n "$ns" create secret generic split-postgres \
  --from-file=username="$D4_SECRETS_DIR/db-user" --from-file=password="$D4_SECRETS_DIR/db-password"
kubectl --context "$ctx" -n "$ns" create secret generic split-secret-store \
  --from-file=encryption-key="$D4_SECRETS_DIR/encryption-key"
kubectl --context "$ctx" -n "$ns" create secret generic split-qwen \
  --from-file=settings.json="$D4_SECRETS_DIR/qwen-settings.json"
kubectl --context "$ctx" -n "$ns" create secret generic split-bootstrap \
  --from-file=username="$D4_SECRETS_DIR/admin-user" --from-file=password="$D4_SECRETS_DIR/admin-password"
kubectl --context "$ctx" -n "$ns" apply -k deploy/k8s-split/database
kubectl --context "$ctx" -n "$ns" rollout status sts/split-postgres --timeout=180s
kubectl --context "$ctx" -n "$ns" apply -k deploy/k8s-split/smoke
kubectl --context "$ctx" -n "$ns" rollout status deploy/hgsdlc-api --timeout=240s
kubectl --context "$ctx" -n "$ns" apply -k deploy/k8s-split/workloads
kubectl --context "$ctx" -n "$ns" rollout status deploy/hgsdlc-api --timeout=240s
kubectl --context "$ctx" -n "$ns" rollout status sts/hgsdlc-worker --timeout=240s
```

Файлы `db-user`, `db-password` и `admin-user` передаются побайтно. Запишите их без завершающего перевода строки. Применение `workloads/` убирает bootstrap-монтирование из API и запускает worker на подготовленной схеме.

Для обновления существующего раздельного стенда используйте overlay на базе `workloads/` с прежними `split-postgres` и `split-workspace` и исходными секретами. Сначала остановите прежние роли и дождитесь выхода писателей. Примените вариант с нулём реплик `hgsdlc-worker`, дождитесь готовности `deployment/hgsdlc-api`, затем примените целевой вариант с worker. [Команды обновления Kubernetes](../k8s/README.md#обновление-существующей-установки) · [Проверка результата перехода](../../docs/user-guide/operations/upgrading.md#проверка-перед-открытием-доступа)

При выпуске с новым `run-retention-purge` соблюдайте порядок остановки и запуска ролей из предыдущего абзаца. Сохранённый срок хранения завершённых Run (по умолчанию 120 дней) теперь определяет полное удаление истории и workspace. Миграция добавляет диагностику очереди и исторических записей. Первая автоматическая операция выполняется в плановом окне Scheduler в часовом поясе Control Plane. Проверьте срок и часовой пояс до обновления. Если окно наступит до готовности Worker, созданные задания сохранятся. После запуска Worker с прежними owner, PVC и идентификатором тома подберут свою очередь. Смешанные версии API/Worker в production вне штатного сценария. [Новые правила retention](../../docs/user-guide/operations/upgrading.md#переход-на-полное-удаление-run-по-сроку-хранения)

## Публичный frontend

После запуска `workloads/` можно отдельно развернуть frontend. Собрать Kubernetes-образ из той же ревизии и загрузить его на узел Docker Desktop. Nginx запускается с UID 101, профилем `RuntimeDefault` и файловой системой только для чтения. PID и временные файлы хранятся в `emptyDir`. Сервис принимает запросы на порту 80, контейнер слушает 8080, а Nginx проксирует `/api/` на `backend:8080`.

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

Журнал действий (`docs/user-guide/operations/activity-journal.md`) настроен в манифестах ролей:

| Переменная | Где | Значение |
|---|---|---|
| `AUDIT_USER_ACTIVITY_SPOOL_DIR` | API | `/tmp/hgsdlc-user-activity/spool` — pod-локальный `emptyDir` `/tmp`: переживает перезапуск контейнера, теряется при пересоздании Pod |
| `AUDIT_USER_ACTIVITY_SPOOL_DIR` | worker | `/tmp/workspace/.user-activity/spool/$(POD_NAME)` — свой подкаталог на общем PVC `split-workspace`, как `.qwen-runtime`: переживает пересоздание Pod StatefulSet |
| `AUDIT_USER_ACTIVITY_ARCHIVE_DIR` | worker | `/tmp/workspace/.user-activity/archive` — общий каталог архивных пакетов на том же PVC |
| `AUDIT_USER_ACTIVITY_CHAIN_KEY` | API, worker | ключ `audit-chain-key` Secret `split-secret-store`, `optional: true` |

Файл буфера при старте читается, но удаляется только после того, как хранилище приняло его события; в подкаталоге `quarantine` лежат события, отбракованные базой по содержимому. Очистка и проверка цепочки идут в роли worker, поэтому архив задан только ей.

Ключ хеша строк — один и тот же на всех ролях: строки, подписанные разными ключами, не сверяются. Без ключа строки хешируются простым SHA-256, который пересчитает любой, у кого есть запись в базу; с профилем `prod` экземпляр при этом стартует и пишет предупреждение `user_activity_chain_unkeyed`. Ключ задают на всех экземплярах за один приём. Создайте его как отдельный файл без завершающего перевода строки и добавьте в Secret до запуска:

```bash
umask 077
printf '%s' "$(openssl rand -base64 32)" > "$D4_SECRETS_DIR/audit-chain-key"
kubectl --context "$ctx" -n "$ns" create secret generic split-secret-store \
  --from-file=encryption-key="$D4_SECRETS_DIR/encryption-key" \
  --from-file=audit-chain-key="$D4_SECRETS_DIR/audit-chain-key" --dry-run=client -o yaml | kubectl apply -f -
```

## Наблюдение

```sh
kubectl kustomize deploy/k8s-split
kubectl --context "$ctx" -n "$ns" get deploy,sts,pod,svc,endpointslice,pvc
kubectl --context "$ctx" -n "$ns" port-forward svc/backend 18080:8080
```

Публичные маршруты можно проверить в другом терминале при активном port-forward.

```sh
curl --fail http://127.0.0.1:18080/actuator/health/readiness
curl --fail http://127.0.0.1:18080/api/auth/config
```

API доступен через `backend:8080`. Worker рекламирует `http://hgsdlc-worker-0.hgsdlc-workers.hgsdlc-worker-v2-split-check.svc.cluster.local:8080`. Headless Service публикует адрес и в `STARTING` или `DRAINING`. Готовность подтверждается worker readiness и записью текущего поколения в PostgreSQL. Публичный доступ к API для smoke получается через port-forward сервиса `backend`.

Перед выводом реплики платформенный оператор получает `worker_id` и `incarnation_id` из `GET /api/runtime/server-state/workers` и передаёт их в JSON запроса `POST /api/runtime/server-state/workers/drain`. Успешный запрос и его повтор возвращают 204 для того же поколения. Запрос устаревшего поколения отклоняется. В состоянии `DRAINING` worker продолжает heartbeat и обслуживание закреплённой работы, а новые назначения обходят эту реплику.

Кнопка «Остановить воркер» в разделе «Настройки → Воркеры» отправляет `POST /api/runtime/server-state/workers/shutdown` для выбранного поколения. Ответ 202 означает, что команда сохранена и новые назначения на реплику закрыты. Активные Run переходят через `STOPPING` в `CANCELLED` с причиной «Воркер остановлен оператором». Незавершённые кейсы этой реплики также отменяются. В мониторинге `STOPPED` появляется после подтверждения выхода процессов. После этого реплику можно убрать или перезапустить средствами развёртывания. Остановка закреплённого владельца зеркала приостанавливает публикацию и опрос PR каталога до его возвращения.

Штатное завершение worker начинает loopback `POST /internal/worker/control/drain` через `preStop`. Обработчик перекрывает новые тики и ждёт уже принятую работу. Из общего бюджета 120 секунд до 15 секунд резервируются на принудительную остановку и подтверждение выхода. После подтверждения остановки писателей прерванные RUNNING получают `CRASHED` с причиной `worker_shutdown`. При неподтверждённом завершении обработчик возвращает 503, и следующее поколение проходит проверку выхода предшественника. Общий grace period Pod составляет 180 секунд. Для запуска нужен образ с обработчиком `HGSDLC_WORKER_LOCAL_CONTROL_ENABLED`. Контейнер работает с личным PID namespace, Tini как PID 1, `RuntimeDefault` и без service account token.

Аварийный сценарий S8 требует отдельного доверенного источника доказательств, который привяжет `worker_id`, incarnation и том к точному контейнеру и подтвердит уход прежних писателей. Базовые манифесты не подключают источник. После аварии незакрытое поколение оставляет worker в `STARTING`. Реальный Qwen, F2, публикация подтверждений и приёмка S8 проверяются отдельно.


Системные поручения Scheduler передаются API в адресную реплику Worker по приватному порту 8081 (имя порта `scheduler` в headless Service). NetworkPolicy допускает этот порт только для Pod API в том же namespace. Ingress и frontend/Nginx проксируют публичные API-маршруты; в split Compose порт 8081 доступен в сети контейнеров без публикации на хосте. Запрос дополнительно подписывается HMAC для версии протокола, invocation ID, пути и конкретного поколения Worker, используя ключ транспорта `hgsdlc.scheduler.transport-key` (Base64 32 байта), по умолчанию отдельный производный ключ от общей настройки шифрования HGSDLC. При задании отдельного ключа он должен совпадать у API и Worker. Публичный порт Worker 8080 запрещает все маршруты `/internal/scheduler/**`. В standalone действует локальный Java-адаптер.
