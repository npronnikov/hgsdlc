# Kubernetes для разработки

Штатный набор `deploy/k8s` запускает frontend, API, один worker и PostgreSQL. Пример рассчитан на контекст `docker-desktop`, namespace `hgsdlc` и узел `desktop-control-plane`. `backend:8080` сохраняет адрес API для frontend. Worker использует headless Service `hgsdlc-workers` и стабильный ID StatefulSet. При переносе на другой узел адаптируйте `nodeSelector`, параметры кластера и provisioning томов в своём Kustomize overlay.

## Образы

Из одной ревизии соберите три образа. Для frontend используйте образ с непривилегированным Nginx.

```bash
docker build --target api-runtime -f deploy/backend.Dockerfile -t hgsdlc-worker-v2/api-runtime:dev .
docker build --target worker-runtime --build-arg QWEN_CLI_VERSION=0.20.1 \
  -f deploy/backend.Dockerfile -t hgsdlc-worker-v2/worker-runtime:dev .
docker build --target kubernetes -f deploy/frontend.Dockerfile -t hgsdlc-worker-v2/frontend:dev .
```

Загрузите образы в containerd узла. В манифестах установлен `imagePullPolicy: Never`. Для неизменяемых тегов подставьте конкретную сборку через `images` в overlay. Пример импорта на Docker Desktop есть в [описании D4](../k8s-split/README.md#публичный-frontend).

## PostgreSQL, workspace и Secret

Для свежего стенда подготовьте файлы имени пользователя и пароля PostgreSQL вне репозитория, без завершающего перевода строки. Создайте Secret перед запуском PostgreSQL.

```bash
ctx=docker-desktop
ns=hgsdlc
kubectl --context "$ctx" apply -f deploy/k8s/namespace.yaml
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-postgres \
  --from-file=username="$DB_USERNAME_FILE" --from-file=password="$DB_PASSWORD_FILE"
kubectl --context "$ctx" apply -f deploy/k8s/stand-storage.yaml -f deploy/k8s/stand-postgres.yaml
kubectl --context "$ctx" -n "$ns" rollout status statefulset/postgres --timeout=180s
```

Существующие `postgres-data` и `workspace` сохраняются. Worker монтирует `workspace` с прежним абсолютным путём `/tmp/workspace`. Остаточные поколения и внешние доказательства выхода хранятся на разных томах. Provisioner должен предоставить доступ на запись в workspace UID 10001. Том `hgsdlc-worker-evidence` подключается к worker только для чтения и доступен доверенному издателю подтверждений отдельно от pod приложения.

Для `hgsdlc-worker-volume` используйте UUID из существующего `.hgsdlc-volume-id`. Для впервые подключаемого тома выделите UUID один раз. Несовпадение ID запрещает запуск worker. Worker также сверяет независимую привязку из реестра с файлом в `.hgsdlc-workers/`. При обновлении сохраняйте этот каталог вместе с workspace. Для базы с уже применённой схемой v2 повторите команду `worker-v2-schema` перед запуском новой сборки.

При обновлении уже существующего worker с пустой `run_workers.workspace_binding_id` остановите worker и подтвердите исходный PVC по UID и PV. Создайте новый UUID и запишите его в `.hgsdlc-workers/<sha256-worker-id>/volume-binding` на подтверждённом томе. Убедитесь, что файл доступен UID 10001, сохраните его на диске и зафиксируйте тот же UUID в строке с точными `worker_id` и прежней `incarnation_id`, пока значение привязки пустое.

```bash
: "${WORKSPACE_VOLUME_ID:?Укажите UUID тома}"
kubectl --context "$ctx" -n "$ns" create configmap hgsdlc-worker-volume \
  --from-literal=workspace-volume-id="$WORKSPACE_VOLUME_ID"
```

Для приёмки аварийного восстановления задайте `startup-binding-required: "true"` в `hgsdlc-worker-volume` до первого запуска worker. Каждая incarnation дождётся подтверждённой привязки к живому CRI-контейнеру до `READY`. После аварии экземпляр на прежнем томе остаётся `STARTING`, пока доверенный издатель не подтвердит выход предыдущего писателя по этой привязке. При запуске без обязательной привязки лабораторный издатель не сможет восстановить привязку уже завершившегося контейнера. В этом случае для возобновления нужен другой доверенный источник подтверждения. Подробности проверки и публикации доказательств описаны в [инструкции CRI](../../tools/worker-recovery/README.md).

Подготовьте файлы секретов вне репозитория. Существующий ключ шифрования сохраните при обновлении PostgreSQL и приложения. `hgsdlc-qwen` монтируется только в worker, bootstrap-секрет — только в API при первом запуске.

| Secret | Ключи |
|---|---|
| `hgsdlc-postgres` | `username`, `password` |
| `hgsdlc-runtime` | `encryption-key`, 32 байта в Base64 |
| `hgsdlc-qwen` | `settings.json` служебного профиля |
| `hgsdlc-initial-admin` | `username`, `password` первичного администратора |

```bash
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-runtime \
  --from-file=encryption-key="$ENCRYPTION_KEY_FILE"
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-qwen \
  --from-file=settings.json="$QWEN_SETTINGS_FILE"
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-initial-admin \
  --from-file=username="$INITIAL_ADMIN_USERNAME_FILE" --from-file=password="$INITIAL_ADMIN_PASSWORD_FILE"
```

Файлы имён пользователей и паролей передаются побайтно. Подготовьте их без завершающего перевода строки. Укажите доступную модель и доверенный CA в служебном Qwen-профиле.

## Переход на схему v2

API и worker запускаются с отключённым Liquibase и проверяют маркеры DB1 и DB2. Переход выполняется отдельно, в порядке `worker-v2-cutover` → проверка маркера и сохранённых данных → `worker-v2-schema`. На заполненной БД DB1 очищает историю согласно [плану миграций](../../docs/superpowers/plans/2026-12-08-worker-execution-v2.md#db1-репетиция-и-отдельная-операция-перехода-данных). Для обновления сначала подтвердите сохранность данных на изолированной копии, остановите временный combined Deployment `backend` и проверьте выход прежних писателей. Обычный `kubectl apply` не удаляет старый Deployment.

Для отдельного применения схемы используйте JAR из той же ревизии и подключение к выбранной PostgreSQL. Локальный port-forward держите только на loopback.

```bash
kubectl --context "$ctx" -n "$ns" port-forward --address 127.0.0.1 svc/postgres 15432:5432
```

В другом терминале задайте `DB_URL=jdbc:postgresql://127.0.0.1:15432/hgsdlc`, `DB_USERNAME` и `DB_PASSWORD` через окружение. Запустите отдельные команды в согласованном порядке.

```bash
java -jar "$HGSDLC_JAR" --hgsdlc.schema-migrate-only=true --hgsdlc.schema-target=worker-v2-cutover
java -jar "$HGSDLC_JAR" --hgsdlc.schema-migrate-only=true --hgsdlc.schema-target=worker-v2-schema
```

До допуска приложения в `system_settings` записи `_internal.worker_execution_v2_cutover`, `_internal.worker_execution_v2_schema` и `_internal.worker_execution_v2_compatibility` должны иметь значение `1`.

## Развернуть роли

На пустой БД с подготовленной схемой примените `deploy/k8s-bootstrap`. Overlay временно запускает API с первоначальным администратором и нулём worker.

```bash
kubectl --context "$ctx" apply -k deploy/k8s-bootstrap
kubectl --context "$ctx" -n "$ns" rollout status deployment/hgsdlc-api --timeout=180s
kubectl --context "$ctx" -n "$ns" port-forward svc/frontend 18080:80
```

Откройте [frontend](http://127.0.0.1:18080/) и войдите с bootstrap-учётной записью. После первого входа, а также на уже инициализированной БД, примените обычный набор.

```bash
kubectl --context "$ctx" apply -k deploy/k8s
kubectl --context "$ctx" -n "$ns" rollout status deployment/hgsdlc-api --timeout=180s
kubectl --context "$ctx" -n "$ns" rollout status statefulset/hgsdlc-worker --timeout=180s
kubectl --context "$ctx" -n "$ns" rollout status deployment/frontend --timeout=120s
```

После удаления bootstrap-монтажа из API первоначальный Secret можно вывести из использования. В Headlamp доступны состояния `hgsdlc-api`, `hgsdlc-worker-0`, PVC и события readiness. При выводе worker из работы сначала используйте операторский drain. Подробности есть в [описании D4](../k8s-split/README.md#наблюдение).

Запуск на хосте описан в [локальной установке](../../docs/user-guide/getting-started/local-installation.md).
