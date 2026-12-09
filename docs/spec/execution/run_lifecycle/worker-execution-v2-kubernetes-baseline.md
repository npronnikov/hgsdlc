# Worker Execution v2 в Kubernetes

Проверка от 9 декабря 2026 года. Контекст `docker-desktop`, один узел `desktop-control-plane`, Linux ARM64, containerd 2.3.4.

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

## Нативный supervisor, S0–S3

ARM64-бинарник `hgsdlc-process-supervisor 1.0.0` с SHA-256 `6135783d0cbeeef1d414e66240706897489231cc173568cef6e5a62ac515d556` прошёл `self-check` в Pod `native-supervisor-final`. Контейнер работал с Tini как PID 1, от UID 10001, под `RuntimeDefault`, без capabilities и с корневой файловой системой только для чтения. В контейнере подтверждены активный seccomp-фильтр и нулевой набор effective capabilities. Прошли четыре проверки управляющего сокета.

- `STOP` до `START` не запустил команду.
- После возобновления принудительно приостановленного helper команда `START`, пришедшая через 10,3 секунды после `READY`, была отклонена.
- При выходе корневой команды с кодом 37 supervisor подтвердил завершение отделившегося писателя, и файл перестал меняться.
- При отключении владельца управляющего сокета активный писатель остановился. Supervisor завершился без положительного подтверждения владельцу.
