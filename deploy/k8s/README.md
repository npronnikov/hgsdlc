# Kubernetes для разработки

При смене имён на существующем стенде выполните [переход на Control Plane](../../docs/user-guide/operations/upgrading.md#смена-имён-в-раздельной-установке) перед применением манифестов.

Штатный набор `deploy/k8s` запускает frontend, две реплики Control Plane, две реплики worker и PostgreSQL 16. Пример рассчитан на контекст `docker-desktop`, namespace `hgsdlc` и узел `desktop-control-plane`. Frontend обращается к Service `control-plane` по адресу `http://control-plane:8080`. Deployment `hgsdlc-control-plane` запускает контейнер `control-plane` с ролью `api`. Адрес воркера формируется из имени Pod, headless Service `hgsdlc-workers`, namespace и `cluster-domain`. При переносе на другой узел адаптируйте `nodeSelector`, параметры кластера и provisioning томов в своём Kustomize overlay.

StatefulSet задаёт `HGSDLC_WORKER_ID` из `worker-id-prefix` в ConfigMap `split-runtime` и порядкового номера реплики. Номер берётся из метки `apps.kubernetes.io/pod-index`, стабильной с Kubernetes 1.32. Префикс по умолчанию сохраняет ID `docker-desktop/hgsdlc/hgsdlc-worker-0` и `docker-desktop/hgsdlc/hgsdlc-worker-1`.

При обновлении с пользовательским overlay или переносе существующей базы задайте префикс, который даёт прежние ID для тех же порядковых номеров. Для манифестов со старой формулой он равен `<прежний cluster-id>/<прежний namespace>/<прежнее имя StatefulSet>-`. Сохраните этот префикс при смене namespace, имени StatefulSet или DNS-домена. [Восстановление PostgreSQL и workspace](../../docs/user-guide/operations/backup-and-restore.md#восстановление)

## Образы

Для запуска Codex и Claude Code с предустановленными мостами используйте [отдельный образ worker и Kustomize для двух вариантов](../k8s-agents/README.md).

Из чистого checkout соберите Control Plane и worker с одной ревизией. Для frontend используйте образ с непривилегированным Nginx из того же checkout. Тег `dev` соответствует штатным манифестам для разработки.

```bash
revision=$(git rev-parse HEAD)
bash deploy/tests/verify-backend-images.sh
docker build --target control-plane-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc/control-plane:dev .
docker build --target worker-runtime -f deploy/backend.Dockerfile \
  --build-arg "HGSDLC_BUILD_COMMIT=$revision" -t hgsdlc-worker-v2/worker-runtime:dev .
docker build --target kubernetes -f deploy/frontend.Dockerfile -t hgsdlc-worker-v2/frontend:dev .
```

Для приёмки или выпуска используйте неизменяемые теги и подставьте их через `images` в overlay для `deploy/k8s-bootstrap` и `deploy/k8s`. Можно использовать ту же проверенную пару Control Plane и worker, что в [раздельном Compose](../../docs/user-guide/getting-started/docker-installation.md#раздельный-запуск-двух-реплик-control-plane-и-двух-worker). Frontend для Kubernetes соберите с отдельным тегом. Загрузите образы в containerd узла. В манифестах установлен `imagePullPolicy: Never`. После запуска сравните `imageID` Pod с импортированным образом его роли. Пример импорта на Docker Desktop приведён в [описании раздельного стенда](../k8s-split/README.md#публичный-frontend).

Образ Control Plane содержит `hgsdlc-control-plane.jar`. Образ worker содержит `hgsdlc-worker.jar`, Qwen Code 0.33.1, нативный supervisor и инструменты сборки JDK 21, Maven 3.9.11, Gradle 8.8, Node.js, npm и npx. Для выбора другого агента подготовьте свой образ worker из той же ревизии. [Установка и авторизация агентов](../../docs/user-guide/getting-started/coding-agents.md)

## Чистый локальный kind на macOS

Для одноразового стенда `hgsdlc-local` на Docker Desktop из корня репозитория выполните:

```bash
export HGSDLC_AGENT_PROFILE_FILE=/path/to/private-agents/profile.yaml
bash deploy/reset-local-kind.sh --reset
```

**При повторном запуске команда удаляет кластер целиком**, включая PostgreSQL, рабочие каталоги Run,
кэш зависимостей, Secret и каталог `~/local/hgsdlc-kubernetes` со старыми паролями.
Скрипт проверяет метку `.local-kind` и имя единственного узла. Для обычного обновления
используйте `deploy/install-local.sh` с существующим каталогом состояния.

Для проверки профиля установите Ruby с YAML и OpenSSL. Нужны Docker Desktop (контекст `desktop-linux`), kind в PATH или в `bin/kind` стенда,
kubectl, jq, Git, openssl и uuidgen. Скрипт создаёт кластер, собирает образы с Codex ACP,
запускает тестовые сервисы и открывает frontend на [127.0.0.1:18082](http://127.0.0.1:18082).
Логин — `test_admin`, пароль хранится в `~/local/hgsdlc-kubernetes/test_admin.password`.
Для Codex укажите в мастере команду `codex-acp`. Перед запуском задайте
`HGSDLC_AGENT_PROFILE_FILE` с путём к [профилю](../k8s-agents/README.md).
Храните исходные файлы профиля вне удаляемого каталога. Скрипт проверяет их до удаления кластера.

В `kind.yaml` нет `extraMounts` для данных. Provisioner kind создаёт каталоги
`postgres-data`, `workspace` и `split-dependencies` под `/var/local-path-provisioner`
в Linux-томе Docker. Скрипт проверяет ext4 до установки и повторно для каждого PV.
Политика `Retain` сохраняет данные при удалении PVC, пока существует узел kind.
Причина выбора Linux-тома и проверка Git на PVC описаны в разделе [Файловая изоляция worker](#файловая-изоляция-worker).

```bash
export KUBECONFIG="$HOME/local/hgsdlc-kubernetes/kubeconfig"
kubectl -n hgsdlc get pvc
kubectl get pv -o custom-columns=PVC:.spec.claimRef.name,PATH:.spec.hostPath.path
kubectl -n hgsdlc exec hgsdlc-worker-0 -c worker -- grep ' /tmp/workspace ' /proc/self/mountinfo
```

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

PostgreSQL использует PVC `postgres-data`. Обе реплики worker монтируют общий PVC `workspace` по пути `/tmp/workspace`. На нём лежат рабочие каталоги `/tmp/workspace/runs/<runId>/` и журнал поколений `.hgsdlc-workers/`. Provisioner должен предоставить доступ на запись в workspace UID 10001.

Для нового тома выделите UUID один раз. Init-контейнер сохранит его в `.hgsdlc-volume-id`. При рестартах worker сверяет этот UUID и привязку регистрации с файлом в `.hgsdlc-workers/` на томе.

```bash
: "${WORKSPACE_VOLUME_ID:?Укажите UUID тома}"
kubectl --context "$ctx" -n "$ns" create configmap hgsdlc-worker-volume \
  --from-literal=workspace-volume-id="$WORKSPACE_VOLUME_ID"
```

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

Подготовьте файлы секретов вне репозитория. Сохраните ключ шифрования вместе с базой PostgreSQL. `hgsdlc-agents-v1` монтируется в worker, а bootstrap-секрет — в Control Plane при первом запуске.

| Secret | Ключи |
|---|---|
| `hgsdlc-postgres` | `username`, `password` владельца БД для PostgreSQL и Control Plane |
| `hgsdlc-worker-postgres` | `username`, `password` отдельной роли worker |
| `hgsdlc-runtime` | `encryption-key`, 32 байта в Base64 |
| `hgsdlc-agents-v1` | Каталог агента с `profile.yaml` и файлами авторизации |
| `hgsdlc-initial-admin` | `username`, `password` первичного администратора |

```bash
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-runtime \
  --from-file=encryption-key="$ENCRYPTION_KEY_FILE"
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-agents-v1 --from-file="$AGENT_DIR" --dry-run=client -o json |
  jq '.immutable = true' | kubectl --context "$ctx" -n "$ns" create -f -
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-initial-admin \
  --from-file=username="$INITIAL_ADMIN_USERNAME_FILE" --from-file=password="$INITIAL_ADMIN_PASSWORD_FILE"
```

Файлы имён пользователей и паролей передаются побайтно. Подготовьте их без завершающего перевода строки.

Сохраните команду агента в Runtime и нажмите «Проверить агента», чтобы получить список моделей из среды worker. При переходе на общий каталог обновите Control Plane и воркеры согласованно.

Для `deploy/install-local.sh` на Docker Desktop установите Ruby с поддержкой YAML и OpenSSL. Перед первой установкой укажите `HGSDLC_AGENT_PROFILE_FILE="$AGENT_DIR/profile.yaml"` и сохраните каталог состояния для повторной установки. Скрипт проверяет YAML, ключи и сертификаты до установки. При повторном запуске без входного файла скрипт использует сохранённую версию. Для новой версии задайте `AGENT_SECRET_NAME=hgsdlc-agents-v2` и новый каталог профиля. При работе с отдельным одноузловым kind задайте `KIND_CLUSTER`, `KUBE_CONTEXT=kind-$KIND_CLUSTER`, `KUBE_NODE=$KIND_CLUSTER-control-plane`. Убедитесь, что на узле доступны containerd и provisioner local-path, а рабочий контекст Docker Desktop видит контейнер узла. Скрипт проверяет соответствие контекста имени кластера. Для port-forward указывайте тот же контекст.

## Ротация профиля и ключа

1. Создайте новый закрытый каталог `AGENT_DIR_V2`. Поместите туда все файлы нового профиля. Назовите файл нового ключа `codex-v2` и укажите `apiKeyFile: codex-v2` в YAML. Сохраните прежний образ worker, Secret и действующий ключ для совместного отката.
2. Создайте неизменяемый Secret с новым именем. В [шаблоне worker](stand-worker.yaml) замените `volumes[].secret.secretName` для `agent-profile` с `hgsdlc-agents-v1` на `hgsdlc-agents-v2`. Примените изменённый манифест через свой overlay.

```bash
kubectl --context "$ctx" -n "$ns" create secret generic hgsdlc-agents-v2 --from-file="$AGENT_DIR_V2" --dry-run=client -o json |
  jq '.immutable = true' | kubectl --context "$ctx" -n "$ns" create -f -
kubectl --context "$ctx" -n "$ns" apply -k "$overlay"
kubectl --context "$ctx" -n "$ns" rollout status statefulset/hgsdlc-worker
```

3. При замене профиля перезапустите все реплики worker. До обновления каждой реплики остановите назначение новых задач на неё. Дождитесь READY и нажмите «Проверить агента» в Runtime. Перед возвращением реплики в работу сверьте её список моделей с остальными репликами. Общий список моделей обновляется после проверки. Запустите новый Run и проверьте источник входа по журналу поставщика без значений ключей.
4. Если проверка не прошла, верните `hgsdlc-agents-v1` и соответствующий ему образ worker в шаблон, примените overlay и дождитесь rollout. Если неготовый Pod блокирует откат StatefulSet, после возврата шаблона пересоздайте этот Pod. Проверьте агента повторно.
5. После успешной проверки новой версии отзовите прежний ключ у провайдера и удалите `hgsdlc-agents-v1` из namespace.

## Журнал действий

Control Plane получает настройки журнала действий (`docs/user-guide/operations/activity-journal.md`) из базового манифеста `deploy/k8s-split/roles/control-plane.yaml`; патч [stand-control-plane.yaml](stand-control-plane.yaml) повторяет все его необязательные переменные журнала теми же ключами. Манифест воркера (`stand-worker.yaml`) не получает ни одной переменной журнала и прав на схему `audit`. Переменную `USER_AUDIT_ARCHIVE_DIR` не получает ни одна роль, поэтому с профилем `prod` истёкшие строки не удаляются, пока архив не подключён (см. ниже). Необязательные ключи configMap `split-runtime` задают доверенные обратные прокси (`audit-trusted-proxies` — адреса или CIDR ingress-контроллера, чьему `X-Forwarded-For` доверяет журнал; без него в журнал идёт адрес прокси) и явные разрешения политики профиля `prod`: `audit-purge-without-archive` (удалять истёкшие строки без архивной копии; без него с `prod` строки остаются) и `audit-allow-empty-mandatory-categories` (принять пустой список обязательных категорий; без него экземпляр с таким списком не стартует). Отдельная роль очистки журнала задаётся тремя необязательными ключами — `audit-db-maintenance-url` configMap `split-runtime` и `maintenance-username`, `maintenance-password` Secret `hgsdlc-audit-postgres`: без них очистка идёт подключением приложения (логин роли создаёт владелец базы, подробности — в README комплекта). Очистка строк идёт в Control Plane, поэтому и архив, если он нужен, должен быть доступен на записи ей; полный перечень переменных — в [README комплекта `deploy/k8s-split`](../k8s-split/README.md#журнал-действий).

Архив подключается компонентом [`deploy/k8s-split/audit-archive`](../k8s-split/audit-archive/): PVC `audit-archive` класса `hgsdlc-local-retain` (`ReadWriteOnce`, 8Gi), смонтированный у Pod Control Plane в `/var/lib/hgsdlc/audit-archive`, и `USER_AUDIT_ARCHIVE_DIR` на нём. Чтобы включить, добавьте `components: [../k8s-split/audit-archive]` в `deploy/k8s/kustomization.yaml` и примените комплект. Том `ReadWriteOnce` держит один Pod: патч [stand-control-plane.yaml](stand-control-plane.yaml) задаёт две реплики Control Plane, поэтому вместе с компонентом поставьте в нём `replicas: 1` (компонент задаёт одну реплику, но порядок наложения патчей не гарантирует, что его значение окажется последним); две реплики с общим архивом требуют класса хранения с `ReadWriteMany`. Без строки `components` комплект стартует как прежде, без архива.

Состояние доставки журнала (`USER_AUDIT_STATE_DIR`) Control Plane лежит на `emptyDir` внутри Pod: переживает перезапуск контейнера, но не пересоздание Pod.
База журнала — своё подключение. Без дополнительных настроек журнал живёт в базе платформы в схеме `audit`; её ведёт отдельный changelog журнала. С отдельной базой журнала права на неё выдаются отдельно: роли приложения — `deploy/sql/audit-schema-grants.sql` на этой базе. Чтобы вынести журнал в отдельную базу, добавьте ключ `audit-db-url` в configMap `split-runtime` и создайте Secret `hgsdlc-audit-postgres` с ключами `username` и `password`. Обе ссылки в `stand-control-plane.yaml` необязательны: пока их нет, переменные `USER_AUDIT_DB_URL`, `USER_AUDIT_DB_USERNAME` и `USER_AUDIT_DB_PASSWORD` не заданы и журнал остаётся в базе платформы. Схему отдельной базы создаст экземпляр, стартовавший с включённым Liquibase от владельца этой базы (см. [База журнала](../../docs/user-guide/operations/activity-journal.md#база-журнала)).

## Развернуть роли

На пустой БД примените `deploy/k8s-bootstrap`. Одна реплика Control Plane применит миграции Liquibase и создаст первоначального администратора. Overlay держит worker в нуле реплик. Если образы используют теги выпуска, применяйте свой overlay.

```bash
kubectl --context "$ctx" apply -k deploy/k8s-bootstrap
kubectl --context "$ctx" -n "$ns" rollout status deployment/hgsdlc-control-plane --timeout=180s
```

После запуска Control Plane создайте отдельную роль PostgreSQL и Secret для worker. Подготовьте новый файл пароля с текущим `umask 077`. Скрипт выдаёт runtime-права и разрешает роли worker читать подтверждения восстановления. Запись подтверждений доступна Control Plane. Worker запускается с `SPRING_LIQUIBASE_ENABLED=false`.

```bash
umask 077
printf '%s' "$(openssl rand -hex 24)" > "$WORKER_DB_PASSWORD_FILE"
bash deploy/k8s/provision-worker-postgres.sh "$ctx" "$ns" "$WORKER_DB_PASSWORD_FILE"
kubectl --context "$ctx" -n "$ns" port-forward svc/frontend 18080:80
```

При обновлении действующего стенда до встроенного Scheduler сначала завершите текущую работу и остановите worker, обновите Control Plane и дождитесь завершения миграций Liquibase. Затем повторно выполните `provision-worker-postgres.sh` и запустите worker из той же ревизии, что и Control Plane. Для существующего Secret используйте тот же файл пароля либо обновите Secret и worker согласованно.

Скрипт повторно выдаёт права PostgreSQL: worker обновляет собственные исполнения, ревизии Run, локальный benchmark и очередь доставки уведомлений. Календарь, глобальная история Scheduler, публикация отчётов benchmark, удаление метрик, управление каталогом и пользователями принадлежат Control Plane. Для журнала Scheduler действует политика RLS: Control Plane подключается от владельца таблиц, worker может обновлять только адресованные исполнения. При откате к версии до перехода на Scheduler необходимо также применить файл выдачи прав той ревизии до старта worker; новая роль лишена права выбора лидера расписания и прежних глобальных записей.

Для Git по SSH на обеих репликах задайте `HGSDLC_WORKER_GIT_SSH_DIR=/home/app/.ssh` через `export` и [создайте Secret в namespace стенда](../k8s-split/README.md#git-по-ssh). Используйте ключ без парольной фразы и проверенный `known_hosts`. Каждый Run на worker может скопировать ключ. Для Merge Request сохраните API-токен. При смене ключа обновите Secret и перезапустите StatefulSet worker. При пустой настройке скрипт собирает базовый комплект `deploy/k8s`.

Откройте [frontend](http://127.0.0.1:18080/), войдите с bootstrap-учётной записью и в другом терминале примените обычный набор.

```bash
deploy/k8s-split/render-workloads.sh main | kubectl --context "$ctx" apply -f -
kubectl --context "$ctx" -n "$ns" rollout status deployment/hgsdlc-control-plane --timeout=180s
kubectl --context "$ctx" -n "$ns" rollout status statefulset/hgsdlc-worker --timeout=180s
kubectl --context "$ctx" -n "$ns" rollout status deployment/frontend --timeout=120s
```

После удаления bootstrap-монтажа из Control Plane первоначальный Secret можно вывести из использования. Проверьте готовность двух реплик Control Plane и двух Pod worker и две записи `READY` с разными адресами в `run_workers`. В Headlamp доступны состояния `hgsdlc-control-plane`, `hgsdlc-worker-0`, `hgsdlc-worker-1`, PVC и события readiness. При выводе worker из работы сначала используйте операторский drain.

После запуска воркеров завершите [первичную настройку](../../docs/user-guide/getting-started/first-run.md) в веб-интерфейсе.

Для функциональной проверки MCP-тикетов и внешних гейтов можно установить тестовые интеграции вместе со стендом:

```bash
HGSDLC_AGENT_PROFILE_FILE="$AGENT_DIR/profile.yaml" bash deploy/install-local.sh kubernetes /path/to/private-state --with-test-tools
```

Флаг включает callback URL у Control Plane и worker, запускает MCP-сервер и Jenkins-эмуляторы polling и callback. Для подключения интеграций к проектам, повторного запуска и остановки используйте [инструкцию тестовых сервисов](../k8s-tools/README.md).

Для каждого Run воркер задаёт Qwen каталог `.qwen/runtime` внутри рабочего каталога запуска. При замене контейнера сохраните том и абсолютный путь к рабочему каталогу. [Файлы сессий агентов](../../docs/user-guide/getting-started/coding-agents.md#файлы-сессий-агента)

Локальный профиль задаёт `-Xmx2g` для JVM каждого worker. Лимиты ACP, Assistant и бенчмарков задаются в разделе «Лимиты на один воркер». Все Pod на одном узле Docker Desktop делят его ресурсы. Учитывайте память для процессов агентов, сборок и тестов отдельно от heap приложения.

## Обновление существующей установки

Закройте приём новых запусков, выведите прежних воркеров из назначения и подтвердите выход писателей. Остановите прежний backend согласно его топологии. Сохраните PostgreSQL, workspace, идентификаторы воркеров и томов и ключ шифрования. [Порядок перехода](../../docs/user-guide/operations/upgrading.md#переход-на-кластерную-конфигурацию)

При обновлении с версии, где Git-каталог принадлежал worker, сохраните инвентарь владельцев и ожидающих заданий очистки до наката миграций (выборка `run_workers` с `catalog_owner = true`, а также `workspace_cleanup_jobs` с `target_kind = 'CATALOG_MIRROR'`). Подтвердите остановку старых каталожных Git-процессов и проверьте наличие полных версий ресурсов в БД. Сохранённые PR продолжают отслеживаться Control Plane. Каталоговые checkout теперь временные и требуют доступного `/tmp`, доверенных CA, DNS и исходящего доступа Control Plane к Git и SCM. Ранее созданные `.catalog-repo/<key>` на worker PVC можно удалить отдельно после сохранения инвентаря, проверки БД и остановки старых писателей. Для legacy Run слепок дополняется из сохранённых версий БД, в том числе перед первым полным восстановлением каталога. Если зависимость отсутствует, полное восстановление заканчивается ошибкой и сохраняет старый каталог.

Подготовьте два варианта обычного overlay с новыми образами и теми же Secret, PVC и namespace. В `api_only_overlay` установите `replicas` для `hgsdlc-worker` в `0`, в `target_overlay` оставьте требуемое число воркеров. Используйте конфигурацию без bootstrap-монтажа. Убедитесь, что настройка `SPRING_LIQUIBASE_ENABLED=false` применена к воркерам, а Control Plane использует роль владельца БД.

```yaml
replicas:
  - name: hgsdlc-worker
    count: 0
```

Примените первый вариант и дождитесь готовности Control Plane после миграций. Обновите права роли PostgreSQL для worker штатным [скриптом выдачи прав](#развернуть-роли) перед применением второго варианта. Это необходимо и для ранее заведённой роли при переносе Git-каталога на Control Plane.

Для выпуска с миграцией 157 до начала обновления выключите `run_events_enabled` в Runtime Settings. После миграции повторно примените `provision-worker-postgres.sh` для права записи новой колонки `run_read_revisions.read_state_json`. Включайте SSE после готовности всех реплик Control Plane и Worker и обновления frontend.

```bash
kubectl --context "$ctx" apply -k "$api_only_overlay"
kubectl --context "$ctx" -n "$ns" rollout status deployment/hgsdlc-control-plane --timeout=240s
kubectl --context "$ctx" apply -k "$target_overlay"
kubectl --context "$ctx" -n "$ns" rollout status statefulset/hgsdlc-worker --timeout=240s
```

Проверьте `READY` у воркеров. При первом переходе также проверьте пустую историю Run, доступность проектов и паузу в расписаниях до пробного запуска. [Проверка результата](../../docs/user-guide/operations/upgrading.md#проверка-перед-открытием-доступа)

Для выпуска с миграциями 161–164 сохраните действующий ключ Secret Store. После обновления Control Plane повторно примените `provision-worker-postgres.sh` до запуска Worker: скрипт выдаёт право чтения `secret_store_entries` и обновления полей паузы webhook-доставок. Повторно введите SCM, MCP и webhook credentials и проверьте работу интеграций. [Порядок обновления](../../docs/user-guide/operations/upgrading.md#переход-на-единый-secret-store-интеграций)

Для выпуска с миграциями 168–169 повторно примените `provision-worker-postgres.sh` после обновления Control Plane и до запуска Worker. Скрипт выдаёт Worker права на хранение сессий ассистента и снимков запросов. [Переход на личные чаты](../../docs/user-guide/operations/upgrading.md#личные-чаты-ассистента)

## Кэш зависимостей сборок

Кэш каждой реплики находится в `/tmp/workspace/.build-cache/<pod-name>/` на PVC `workspace`. Init-контейнер `workspace-identity` создаёт каталоги на томе, а контейнер worker передаёт их пути инструментам сборки.

| Инструмент | Подкаталог кэша | Переменная окружения |
|---|---|---|
| Maven | `maven` | `MAVEN_OPTS` с `-Dmaven.repo.local` |
| npm | `npm` | `NPM_CONFIG_CACHE` |
| Gradle | `gradle` | `GRADLE_USER_HOME` |

Первая сборка на каждой реплике заполняет её кэш. После замены Pod с тем же именем и PVC сборки снова используют эти файлы. Новые зависимости по-прежнему скачиваются из настроенных репозиториев. Кэш занимает место на PVC вместе с рабочими каталогами запусков.

## Аварийное восстановление

При штатной остановке worker дожидается выхода писателей и сохраняет локальный `CLEAN`. После аварии новое поколение на исходном томе остаётся в `STARTING`, пока ждёт подтверждения для прежних поколений. Причина ожидания видна в разделе «Настройки → Воркеры».

Проверьте по доступным инфраструктурным данным, что старые процессы остановились или гарантированно потеряли доступ к workspace. Для каждого ожидающего поколения укажите результат проверки в комментарии и подтвердите остановку. Если остановку нельзя установить, оставьте worker в `STARTING`. После сохранения подтверждений worker закроет билеты, запишет `CLEAN` и продолжит обычный допуск.

[Запуск на хосте](../../docs/user-guide/getting-started/local-installation.md) · [Docker Compose](../../docs/user-guide/getting-started/docker-installation.md)

## Файловая изоляция worker

Шаблон worker содержит `HGSDLC_WORKER_AGENT_SANDBOX=landlock`. Для установки
нужны Linux с Landlock ABI ≥ 3 и разрешённые вызовы Landlock и openat2.
Проверьте `hgsdlc-process-supervisor self-check landlock` с UID worker и
штатным seccomp. Отказ останавливает запуск. Используйте один образ Java и
Rust с протоколом v2 при обоих значениях параметра.

До выдачи заданий проверьте запись на самом PVC workspace. На локальном
стенде с Docker Desktop проверка в `/tmp` проходила, а на общем томе с macOS
команда `git init` под Landlock получала `Permission denied` при копировании
шаблона в `.git/hooks`. После этого повторный запуск мог завершиться ошибкой
`Cannot read launch pin` из-за неполного каталога `.git`. Проверьте первый
лог `*.init.stderr.log` и наличие `.git/HEAD`.

Для проверки создайте временный проект на PVC и через супервизор с
`landlock` выполните `git init`, создайте локальный коммит, выполните
`git update-ref refs/hgsdlc/launch-base HEAD` и сравните результат
`git rev-parse refs/hgsdlc/launch-base` с `git rev-parse HEAD`.
На этом стенде помог переход на том локальной файловой системы Linux
внутри узла. Перед переносом остановите worker, скопируйте workspace
вместе с `.hgsdlc-volume-id` и сверьте копию. Сохраните исходный PVC для отката.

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
