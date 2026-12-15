# Кластерная конфигурация в Kubernetes

## Манифесты текущей поставки

`kubectl kustomize` проверен для `deploy/k8s-bootstrap`, `deploy/k8s`, `deploy/k8s-split/smoke`, `deploy/k8s-split/workloads` и обоих вариантов обновления с `hgsdlc-worker: 0`. В обоих bootstrap-вариантах API получает Secret первоначального администратора. В вариантах обновления bootstrap-монтажа нет. В полном наборе две реплики worker, в раздельном стенде одна. У воркеров Liquibase выключен. [Руководство Kubernetes](../../deploy/k8s/README.md) · [Обновление существующей установки](../../deploy/k8s/README.md#обновление-существующей-установки) · [Текущая приёмка](backend-module-release-acceptance.md)

Дальше приведены исторические результаты работы на стенде от 9 декабря 2026 года. Контекст `docker-desktop`, один узел `desktop-control-plane`, Linux ARM64, containerd 2.3.4. Имена образов, namespace и этапов соответствуют стенду проверки.

## Исходный стенд D2

В namespace `hgsdlc` готовы по одной реплике backend, frontend и PostgreSQL. У всех трёх контейнеров счётчик рестартов равен нулю. EndpointSlice каждого сервиса содержит готовый endpoint.

| Компонент | Образ | Image ID |
|---|---|---|
| Backend | `hgsdlc-worker-v2/backend:1e368f9d50e5` | `sha256:0232c9f76381f8b809fd5033ab860a8287ee030c37d6d26e1b102a74042ad17f` |
| Frontend | `hgsdlc-worker-v2/frontend:964aea68041e` | `sha256:35930ed50bdec0af8412df036c6abd05ab099390848f073819edf413506de8e7` |
| PostgreSQL | `postgres:16-alpine` | `sha256:20edbde7749f822887a1a022ad526fde0a47d6b2be9a8364433605cf65099416` |

- Проверки backend `/actuator/health/liveness`, `/actuator/health/readiness`, frontend `/healthz` и проксированного `/api/auth/config` прошли. Запрос `/api/auth/me` без сессии потребовал аутентификацию.
- `qwen --version` вернул `0.20.1`. Backend работает под UID `10001`, PID 1 — `tini`. `test -w /tmp/workspace` прошёл.
- Транзакция PostgreSQL `READ ONLY` подтвердила базу `hgsdlc`, одну запись `137-drop-run-execution-columns`, отсутствие всех трёх удалённых колонок и наличие `run_repositories.base_head_sha`.
- Для полной D2 остаются пользовательский Run с реальным Qwen, права после входа, поток напрямую через API и через frontend, а также проверки рестартов с сохранением данных.

## Изолированный стенд

Namespace `hgsdlc-worker-v2-check` содержит собственные PostgreSQL `16.13` и RWO PVC `postgres-data` и `workspace`. Оба требования к томам удовлетворены. Job `workspace-check` подтвердил запись, переименование и чтение файла под UID 10001, профилем `RuntimeDefault` и без дополнительных capabilities.

Pod `pid-namespace-recycle-probe` запустил отделившийся процесс-писатель с `setsid`, завершил контейнер со статусом 42 и после одного автоматического рестарта сверил его исчезновение. Container ID и PID namespace сменились, Pod UID и PVC сохранились. Счётчик записей остался равен двум за три секунды наблюдения. Итоговый статус Pod — `Succeeded`. Первый вариант пробы как Job исчерпал лимит рестартов. Его журнал исчез при очистке Pod контроллером Job, поэтому точная причина первоначального отказа не установлена.

Это наблюдение относится к рестарту контейнера в том же Pod на одном узле. S5 ещё требует проверяемого механизма допуска новой JVM и отдельного отрицательного сценария без подтверждения. Замена Pod и потеря узла относятся к последующей приёмке.

## Подготовка D4. Доказательство завершения прежнего контейнера

Повторная проверка `pid-namespace-recycle-probe` в `hgsdlc-worker-v2-check` прочитала сохранённые данные пробы без её перезапуска. В Pod API доступны UID `000a5c16-3ccc-4b91-96c6-be650cfc689e`, узел `desktop-control-plane`, `hostPID=false`, `shareProcessNamespace=false` и `restartCount=1`. Pod подключал PVC `workspace` в `/workspace`. У claim UID `4a8eaf6b-e052-4be5-827f-41c8cbe31b40`, статус `Bound`, режим `ReadWriteOnce` и `spec.volumeName=pvc-4a8eaf6b-e052-4be5-827f-41c8cbe31b40`.

| Наблюдение | Данные |
|---|---|
| `lastState.terminated` контейнера `check` | `containerd://117f432bbad460350e5c4011404e22ffd47545dddc9fed5d742b6637a928ea8c`, код 42, выход `17:24:35Z` |
| `state.terminated` того же контейнера | `containerd://f93f32bc110b7ab5c6f9cf748bed3931451889279462e0f67ef9d94b58469f08`, старт `17:24:35Z`, выход `17:24:38Z`, код 0 |
| Лог пробы | Tini был PID 1. PID namespace сменился с `4026534769` на `4026534231`. Файл на том же PVC сохранился, число записей осталось равным двум за три секунды. |
| История | `get events` по Pod вернул пустой список. `logs --previous` сообщил, что прежний лог недоступен. Его окончание осталось в `lastState.terminated.message`. |

Для воспроизведения чтения использовать `kubectl --context docker-desktop -n hgsdlc-worker-v2-check` с `get pod pid-namespace-recycle-probe -o json`, `logs pod/pid-namespace-recycle-probe`, `logs pod/pid-namespace-recycle-probe --previous` и `get pvc workspace -o json`. Headlamp показывает Pod status/YAML, Events и Logs из Kubernetes API при соответствующих правах. Эти представления дают тот же источник наблюдения. [Headlamp](https://headlamp.dev/blog/2026/05/15/kubernetes-dashboard-migration/)

В Headlamp, запущенном из shell и открытом во встроенном браузере, у пробы видны один рестарт и текущий container ID. Карточка PVC `workspace` показывает `Bound` и `ReadWriteOnce`.

Для D4 доверенный издатель должен до допуска писателей сохранить связь `{workerId, incarnationId, volumeId}` с точным `containerID`, Pod UID, именем контейнера, узлом и реально подключённым томом. Downward API передаёт Pod UID и имя узла. Kubernetes status/CRI дают ID контейнера. UUID поколения JVM и идентификатор тома HGSDLC нужно связать с ними отдельно. `lastState` хранит последнее завершение, поэтому при повторных рестартах эту связь и подтверждение завершения следует сохранять вне worker до вытеснения истории или очистки CRI. [Downward API](https://kubernetes.io/docs/concepts/workloads/pods/downward-api/) · [CRI v1](https://github.com/kubernetes/cri-api/blob/master/pkg/apis/runtime/v1/api.proto)

`CONTAINER_TERMINATED` можно выдать после авторитетного подтверждения выхода именно связанного старого контейнера и проверки контракта приватного PID namespace с Tini как PID 1 на целевом runtime. CRI v1 даёт состояние и время выхода для точного ID и поток событий runtime. Завершение init приватного PID namespace приводит к завершению его процессов ядром. Доступ к CRI нужен только доверенной инфраструктуре. При потере узла, неизвестном состоянии runtime или отсутствии точной связи требуется подтверждённое завершение старого контейнера либо необратимая изоляция его доступа к тому. Файл S5 размещается по идентификатору старой incarnation в отдельном read-only mount. При отсутствии доказательства новый worker остаётся `STARTING`. [Linux PID namespaces](https://man7.org/linux/man-pages/man7/pid_namespaces.7.html) · [CRI v1](https://github.com/kubernetes/cri-api/blob/master/pkg/apis/runtime/v1/api.proto)

Эта проверка подтверждает смену контейнера и остановку тестового писателя в существующей пробе. Для D4 остаются привязка реального поколения JVM к containerID, независимое наблюдение через CRI, штатная выдача подтверждения и проверка обоих исходов допуска на реальном worker.

## Нативный supervisor, S0–S3

ARM64-бинарник `hgsdlc-process-supervisor 1.0.0` с SHA-256 `6135783d0cbeeef1d414e66240706897489231cc173568cef6e5a62ac515d556` прошёл `self-check` в Pod `native-supervisor-final`. Контейнер работал с Tini как PID 1, от UID 10001, под `RuntimeDefault`, без capabilities и с корневой файловой системой только для чтения. В контейнере подтверждены активный seccomp-фильтр и нулевой набор effective capabilities. Прошли четыре проверки управляющего сокета.

- `STOP` до `START` не запустил команду.
- После возобновления принудительно приостановленного helper команда `START`, пришедшая через 10,3 секунды после `READY`, была отклонена.
- При выходе корневой команды с кодом 37 supervisor подтвердил завершение отделившегося писателя, и файл перестал меняться.
- При отключении владельца управляющего сокета активный писатель остановился. Supervisor завершился без положительного подтверждения владельцу.

## Поставка worker, S6

Образ `hgsdlc-s6/worker-runtime:arm64-final` собран для Linux ARM64. Манифест образа имеет digest `sha256:eeee79552d3a8a8063797594a8a060afd11f160ce1f927bee8b7005138246194`. Docker подтвердил ARM64 ELF, наличие динамических библиотек и запуск JVM непосредственным потомком Tini через штатный entrypoint. Сборки worker, API и combined содержат JAR с одним SHA-256 `e479cde44b11cba5541db4fc672cac09049f0ae3b2863ce8619903f33bf38df8`. Бинарник supervisor и его лицензии входят в `worker-runtime`. Для owned standalone на Linux можно использовать этот же образ с `HGSDLC_APPLICATION_ROLE=standalone` и `HGSDLC_WORKER_ENABLED=true`.

Начальные пробы получили `ErrImageNeverPull` и `ImagePullBackOff`: новый образ отсутствовал в хранилище containerd узла. Импорт через `docker image save --platform linux/arm64` и `ctr --namespace k8s.io images import --platform linux/arm64 -` доставил локальный образ в `desktop-control-plane`. Pod `worker-image-s6-local` в `hgsdlc-worker-v2-check` использовал `imagePullPolicy: Never`. Headlamp подтвердил `Completed`, код выхода 0, отсутствие рестартов и imageID `sha256:5c3f9b484ebe4325c7aa3f4b160162c465a1944824f8273b08929c3613df9073`.

Проверка подтвердила UID 10001, Tini как PID 1, активный фильтр `RuntimeDefault`, нулевые effective capabilities и успешный `hgsdlc-process-supervisor self-check`. SHA-256 бинарника `07110d09d0a165797436704135c4ed64362b73ef37f38504a031772a0c190a3a` совпал со сборкой Docker. Pod использовал только `emptyDir` и запускал проверку бинарника. Полная приёмка приложения и аварийный сценарий реального worker остаются в S7/D4.

## Приёмка S7

10 декабря в изолированном namespace `hgsdlc-worker-v2-s7` запущен `worker-final` с отдельной PostgreSQL и одноразовыми Git-репозиториями. Включён только стендовый `test-worker-execution-v2-schema.yaml`. Штатная миграция и cutover относятся к отдельному этапу. Образ `hgsdlc-s7/worker-runtime:arm64-final` имеет digest `sha256:88b6e86d272abc1ea79615be804e3b3a9e96ef3d8904c92fbfddb83a3af2167c`. Headlamp подтвердил readiness, 0 рестартов и imageID `sha256:a12ffa611d648b4c4e740dc18e9b455743d75146da540591af38a93ce1cd0d47`.

| Поток | Результат |
|---|---|
| Rust | 30 тестов без пропусков. `cargo fmt --check`, строгий Clippy и release-сборка прошли на Linux ARM64. Проверены, в частности, вложенный subreaper, clone без SIGCHLD, повторный STOP, потеря helper и отказ read/wait/kill, бинарный stdio и FD fallback. PID reuse проверен синтетически. Пустой и ошибочный proc snapshot проверены отдельно. |
| Java и PostgreSQL | 229 тестов на хосте и 21 в изолированных Linux ARM64 контейнерах без пропусков. Новый J02 подтвердил завершение ACP, shell, Git и Java-задачи Run A через публичный Stop при сохранении билета Run B. J04 подтвердил остановку восстановления с неверным proof и переход в `READY` с подходящим proof от тестового издателя. |
| Git, shell и Qwen | На итоговом образе два Run получили разные Git-коммиты. Stop A вернул `202 STOPPING`, затем A стал `CANCELLED`, его писатель исчез, счётчик остался 23. B оставался `RUNNING` и увеличил счётчик с 27 до 37. Отдельный Run `a9160099-8e89-447f-a08e-7aced0c890dc` завершился `COMPLETED` с успешной AI-нодой и сохранённым ACP session ID. |
| CI | Добавлена обязательная Linux-задача со своим PostgreSQL и проверкой отчётов на пропуски. Те же команды Java локально выполнили 171 тест без пропусков. Удалённый GitVerse workflow остаётся непроверенным. |

Для живого Qwen на стенде использована указанная пользователем команда `NODE_TLS_REJECT_UNAUTHORIZED=0 qwen --acp --approval-mode=yolo` с временным профилем. Она применялась к одному тестовому процессу в одноразовом контейнере и к тестовому Run. OAuth-вход Qwen в тесте не требовался после явного выбора модели из ACP-каталога через поле `run_model`. Предыдущая попытка использовала неверное поле и выбрала недоступную в тесте OAuth-модель. Профиль рабочего приложения не менялся. Временный ключ из Pod удалён. Проверка TLS живого провайдера со штатной доверенной цепочкой остаётся открытой.

Потеря helper и блокировка допуска до получения proof проверены раздельно. Сквозной аварийный сценарий реального worker с подтверждением от CRI и автоматическим допуском новой JVM остаётся в D4.

## Подготовка S8 и D4

10 декабря отдельный namespace `hgsdlc-worker-v2-split-check` запущен через [Kustomize-набор](../../deploy/k8s-split/README.md). На чистой PostgreSQL API применил существующий тестовый wrapper схемы. Затем подняты один API и один worker с выключенным Liquibase. У API отсутствуют supervisor, Qwen и workspace worker. Headless DNS приводит к точному worker pod, а в PostgreSQL он зарегистрирован с этим адресом.

Smoke подтвердил публичный вход через API, `404` на том же login route worker и `401` при обращении к drain через pod DNS с поддельным forwarded header. Два loopback-запроса preStop вернули `204`, readiness перешла в `503`, реестр показал `DRAINING`, а журнал сохранил `CLEAN`. После штатного StatefulSet restart worker вернулся в `READY` с другим containerID и incarnation на том же PVC. Headlamp подтвердил готовность нового Pod.

Лабораторный издатель S8 сохранял привязку точного живого CRI-контейнера, пока доверенный оператор держал внешний барьер допуска. На отдельной пробе проверены отказ без привязки, отказ в `RUNNING` и выпуск proof после `CONTAINER_EXITED` с кодом 137. Счётчик отделившегося писателя перестал расти. Java прочитала proof через read-only mount, а proof для другого тома отклонила. Все 12 тестов издателя прошли.

На split-стенде worker с образом `hgsdlc-d4/worker-runtime:s8-binding` и отдельным `ReadOnly` PVC для доказательств зарегистрировался в `STARTING` с readiness `503`. Доверенный стендовый издатель проверил Pod UID, полный CRI container ID, действительный PVC и логический ID тома, запомнил привязку и опубликовал квитанцию. После этого worker перешёл в `READY`.

Во время локальной ACP-пробы каталога потеря её Rust helper вызвала аварийное завершение JVM с кодом `70`. Kubelet перезапустил контейнер внутри того же Pod на прежнем PVC. У новой JVM были другие container ID и incarnation. С новой квитанцией, но без proof предшественника readiness оставалась `503`. После публикации proof из `CONTAINER_EXITED` worker вернулся в `READY` и HTTP `200`. Счётчик прежнего тестового писателя перестал расти. Headlamp подтвердил `Ready=True`, один рестарт и код выхода `70`. Для полного D4 остаются матрица двух Run, SIGSTOP, окно initialize и раздельное восстановление API и worker. D5 и D6 остаются отдельными этапами.

## Проверка каталога F2

Opt-in F2 применён на том же split-стенде с отдельной тестовой таблицей и несекретным профилем. Два одновременных холодных GET вернули `503 CODING_AGENT_MODEL_CATALOG_UNAVAILABLE` и создали одну строку `PENDING`. Проба с пустой конфигурацией Qwen завершилась `DISCOVERY_FAILED`. С локальной ACP-фикстурой worker опубликовал `catalog_revision=1`, а API вернул `HTTP 200` с одной моделью из общего снимка. API и worker использовали один JAR. В тестовом namespace осталась локальная ACP-фикстура.

Отдельно 59 тестов F2 подтвердили холодный запрос, preflight и создание Run с сохранённой ревизией снимка, дедупликацию, отсечение устаревших lease и ревизии настроек, изоляцию credential scope и сохранение последнего успешного снимка после сбоя. Полный `./gradlew test -PskipFrontend=true` дал 3 799 проходов, 9 пропусков и 0 ошибок. Штатный Liquibase master и миграции DB1/DB2 остались за рамками этой работы.

Проба Qwen 0.20.1 на split worker с временным настроенным профилем вернула два холодных `503`, затем два одинаковых `200` с двумя моделями, включая настроенную. Профиль проверен через согласованную команду Qwen с `NODE_TLS_REJECT_UNAUTHORIZED=0` в отдельном тестовом процессе. После прогона временный ключ удалён и возвращена локальная ACP-фикстура.

Контракт подтверждения снимка проверен отдельно на двух независимых API-контекстах с общей временной PostgreSQL. Они создали одну заявку refresh, получили одинаковые результаты preflight и сохранили выбранную ревизию при создании Run. Устаревший снимок, в том числе заменённый между подготовкой и сохранением, вернул `409` без побочных записей. Счётчик ACP launcher у обоих API остался нулевым.

### Два API и один worker

В отдельном namespace `hgsdlc-worker-v2-db-d4` подняты две реплики API и один worker, со своими PostgreSQL и workspace PVC. Схему для этой пробы подготовил тестовый wrapper. В Headlamp у API видны `Ready 2/2`, у worker `Ready=True`. В API-контейнерах нет Qwen, бинарника supervisor и workspace.

Два адресных запроса preflight получили `503` и создали одну заявку refresh. Worker получил две модели через Qwen 0.20.1. Оба API прочитали одинаковый снимок. После смены ревизии запрос со старым снимком получил `409` без создания Run. Текущий снимок дал `201`. Повтор через другую реплику вернул прежний Run, и worker довёл его до `COMPLETED`. Временный ключ Qwen удалён после проверки.

Первый запуск обнаружил пропуск checksum в прямой публикации Flow. Исправление использует тот же расчёт, что при слиянии PR. После исправления прошли 46 целевых backend-тестов и повторная Kubernetes-проверка. Эта проба подтверждает F2. Для D4 применяется окончательный wrapper DB1/DB2 на отдельной PostgreSQL после `standalone` smoke.
