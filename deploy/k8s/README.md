# Kubernetes для разработки

Штатный набор `deploy/k8s` запускает frontend, две реплики API, два worker и PostgreSQL. Пример рассчитан на контекст `docker-desktop`, namespace `hgsdlc` и узел `desktop-control-plane`. `backend:8080` сохраняет адрес API для frontend. Worker использует headless Service `hgsdlc-workers` и стабильный ID StatefulSet. При переносе на другой узел адаптируйте `nodeSelector`, параметры кластера и provisioning томов в своём Kustomize overlay.

## Образы

Из чистого checkout соберите API и worker с одной ревизией. Для frontend используйте образ с непривилегированным Nginx из того же checkout. Тег `dev` соответствует штатным манифестам для разработки.

```bash
revision=$(git rev-parse HEAD)
bash deploy/tests/verify-backend-images.sh
docker build --target api-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc-worker-v2/api-runtime:dev .
docker build --target worker-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc-worker-v2/worker-runtime:dev .
docker build --target kubernetes -f deploy/frontend.Dockerfile -t hgsdlc-worker-v2/frontend:dev .
```

Для приёмки или выпуска используйте неизменяемые теги и подставьте их через `images` в overlay для `deploy/k8s-bootstrap` и `deploy/k8s`. Можно использовать ту же проверенную пару API и worker, что в [раздельном Compose](../../docs/user-guide/getting-started/docker-installation.md#раздельный-запуск-двух-api-и-двух-worker). Frontend для Kubernetes соберите с отдельным тегом. Загрузите образы в containerd узла. В манифестах установлен `imagePullPolicy: Never`. После запуска сравните `imageID` Pod с импортированным образом его роли. Пример импорта на Docker Desktop есть в [описании D4](../k8s-split/README.md#публичный-frontend).

Образ API содержит `hgsdlc-api.jar`. Образ worker содержит `hgsdlc-worker.jar`, Qwen Code 0.20.1, нативный supervisor и инструменты сборки JDK 21, Maven 3.9.11, Gradle 8.8, Node.js, npm и npx. Для выбора другого агента подготовьте свой образ worker из той же ревизии. [Установка и авторизация агентов](../../docs/user-guide/getting-started/coding-agents.md)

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

Для `hgsdlc-worker-volume` используйте UUID из существующего `.hgsdlc-volume-id`. Для впервые подключаемого тома выделите UUID один раз. Несовпадение ID запрещает запуск worker. Worker также сверяет независимую привязку из реестра с файлом в `.hgsdlc-workers/`. При обновлении сохраняйте этот каталог вместе с workspace.

При обновлении уже существующего worker с пустой `run_workers.workspace_binding_id` остановите worker и подтвердите исходный PVC по UID и PV. Создайте новый UUID и запишите его в `.hgsdlc-workers/<sha256-worker-id>/volume-binding` на подтверждённом томе. Убедитесь, что файл доступен UID 10001, сохраните его на диске и зафиксируйте тот же UUID в строке с точными `worker_id` и прежней `incarnation_id`, пока значение привязки пустое.

```bash
: "${WORKSPACE_VOLUME_ID:?Укажите UUID тома}"
kubectl --context "$ctx" -n "$ns" create configmap hgsdlc-worker-volume \
  --from-literal=workspace-volume-id="$WORKSPACE_VOLUME_ID"
```

Для приёмки аварийного восстановления задайте `startup-binding-required: "true"` в `hgsdlc-worker-volume` до первого запуска worker. Каждая incarnation дождётся подтверждённой привязки к живому CRI-контейнеру до `READY`. После аварии экземпляр на прежнем томе остаётся `STARTING`, пока доверенный издатель не подтвердит выход предыдущего писателя по этой привязке. При запуске без обязательной привязки лабораторный издатель не сможет восстановить привязку уже завершившегося контейнера. В этом случае для возобновления нужен другой доверенный источник подтверждения. Подробности проверки и публикации доказательств описаны в [инструкции CRI](../worker-recovery/README.md).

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

В `split-runtime` параметр `execution-model-profiles` задаёт начальные метаданные каталога для новой БД. Штатный набор задаёт Qwen, профиль `default`, область учётных данных `default` и обе ревизии `1`. Для своей конфигурации измените параметры в overlay до первого bootstrap и согласуйте их с worker. API читает метаданные из `HGSDLC_WORKER_MODEL_CATALOG_PROFILES_JSON`. Учётные данные остаются в `hgsdlc-qwen` у worker. При повторном запуске API сохраняет имеющиеся в БД профили и ревизии.

## Переход на схему v2

API и worker применяют миграции Liquibase при старте. На общей PostgreSQL блокировка Liquibase пропускает по одному процессу. При переходе со старой версии остановите прежний Deployment `backend` и дождитесь завершения его писателей до запуска новых ролей. Прежний Deployment нужно остановить отдельно от применения новых манифестов. [Порядок перехода существующей базы](../../docs/user-guide/operations/upgrading.md#обновление)

## Развернуть роли

На пустой БД примените `deploy/k8s-bootstrap`. Его единственный API создаёт схему, затем первоначального администратора. Overlay держит worker в нуле реплик. В командах ниже используйте свой overlay вместо штатного пути, если вы подставили теги выпуска.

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

После удаления bootstrap-монтажа из API первоначальный Secret можно вывести из использования. Проверьте готовность двух API и двух Pod worker и две записи `READY` с разными адресами в `run_workers`. В Headlamp доступны состояния `hgsdlc-api`, `hgsdlc-worker-0`, `hgsdlc-worker-1`, PVC и события readiness. При выводе worker из работы сначала используйте операторский drain. Подробности есть в [описании D4](../k8s-split/README.md#наблюдение).

Qwen пишет сессии в `/tmp/workspace/.qwen-runtime/<pod-name>` на постоянном workspace PVC. При замене Pod с тем же именем используйте прежний том, каталог и абсолютный cwd. Для других агентов путь задаётся отдельно. [Файлы сессий агентов](../../docs/user-guide/getting-started/coding-agents.md#файлы-сессий-агента)

Локальный профиль задаёт `-Xmx2g` для JVM каждого worker. При запуске через `deploy/install-local.sh kubernetes` установщик записывает лимиты ACP, Assistant и бенчмарков `8 / 3 / 2`. При ручном запуске задайте их в разделе «Лимиты на один воркер». Все Pod на одном узле Docker Desktop делят его ресурсы. Учитывайте память для процессов агентов, сборок и тестов отдельно от heap приложения.

## Откат

После drain и остановки текущих писателей примените overlay с предыдущей согласованной парой образов, совместимой с текущей схемой PostgreSQL. Для базы v2 нужна версия с поддержкой v2. Сохраните claims, PostgreSQL, workspace и записи владельцев. [Порядок обновления и отката](../../docs/user-guide/operations/upgrading.md)

[Запуск на хосте](../../docs/user-guide/getting-started/local-installation.md) · [Docker Compose](../../docs/user-guide/getting-started/docker-installation.md)
