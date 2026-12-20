# План реализации — событийное обновление Run Console

## Краткое резюме

Расширить действующее обновление Run через SSE на Human Gate, обсуждения и ответы, Audit, статусы команд Gate, External Gate, доставки webhook и наблюдаемое состояние PR. Все эти ресурсы использовать через одну подписку Run с переключением на REST-polling при недоступности SSE. Для сохранения состояния чтения добавить единственную JSON-колонку в существующую таблицу `run_read_revisions`.

План состоит из шести последовательных шагов. Главные риски — потеря изменений при объединении уведомлений, конкурентное обновление JSON разных разделов и переходы физического исполнения PR на Worker.

Исходный контракт доставки описан в [плане сервисной декомпозиции](../2026-12-17-service-decomposition/plan.md) и [архитектурной спецификации ролей](../../../spec/architecture/control-plane-execution-plane.md). Переключатель Runtime уже реализован в `5184bcb63`, ограничение polling логов видимой панелью — в `1c7324ee8`. Настоящий план относится к последующему расширению SSE.

## Архитектурные решения

### Единое состояние чтения Run

Добавить одну колонку в `run_read_revisions` новой additive migration Liquibase. Сохранить существующий первичный ключ `run_id`, `project_id` и монотонную общую `revision`. Использовать `TEXT` с типизированным JSON и значением по умолчанию `{}`, совместимым с PostgreSQL и H2.

```sql
ALTER TABLE run_read_revisions
    ADD COLUMN read_state_json TEXT DEFAULT '{}' NOT NULL;
```

Новая колонка имеет следующую структуру JSON.

```json
{
  "schemaVersion": 1,
  "revisions": {
    "gate": 42,
    "audit": 45,
    "externalGate": 38,
    "outboundHooks": 40,
    "pullRequests": 43
  },
  "pullRequests": [
    {
      "alias": "backend",
      "prUrl": "https://scm.example.org/project/repository/pulls/123",
      "prNumber": 123,
      "merged": false,
      "closed": false,
      "mergeCommitSha": null,
      "unavailable": false
    }
  ]
}
```

Принцип хранения — одна строка на Run, одна новая колонка, ноль новых таблиц. Набор ключей `revisions` можно расширять через версионируемый типизированный контракт. Значение раздела равно общей ревизии Run на момент последнего зафиксированного изменения этого раздела. Отсутствие раздела в историческом `{}` означает отсутствие зафиксированной версии, поэтому первый снимок должен приводить к начальной загрузке открытого ресурса.

Каноническими данными остаются существующие бизнес-таблицы. JSON содержит компактные версии разделов и последнее наблюдение внешнего SCM. Полные тела комментариев, Audit, HTTP-exchanges, webhook-записи, логи и файлы продолжают обслуживаться действующими read endpoints. При purge Run удаляется его существующая строка `run_read_revisions` вместе с JSON.

### Карта изменений

| Раздел | Источник данных | Что фиксирует изменение |
| --- | --- | --- |
| Human Gate, review, clarification, комментарии и ответы, команды | Gate instance, review cycles, slots, comments, replies и сохранённые command receipts | `GATE_CHANGED`, включая native SQL и статус команды в `worker_commands` |
| Audit и зависимые представления, например prompt | `audit_events` | `AUDIT_CHANGED` |
| External Gate | Existing execution и exchange journal | Изменение execution или exchange, включая обновление, dedupe и retention |
| Webhook Hooks | Outbound delivery records и связанные читаемые метаданные | Фиксация доставки в Notifications и изменение данных, возвращаемых списком доставок |
| PR | Последнее наблюдение SCM в `read_state_json.pullRequests` | Изменение результата существующей адресной задачи опроса PR |

Статусы Run, текущая нода, попытки и публикация продолжают приходить в действующей компактной `RunProjection`. Для нового набора панелей версий достаточно, чтобы адресно читать соответствующий REST-ресурс.

### Транзакция, транспорт, подписка

1. Транзакция API или Worker меняет канонические данные и регистрирует затронутые разделы в `TransactionalRunChanges`. Для PR она регистрирует новое наблюдение от текущего владельца.
2. Перед commit существующий writer tracker блокирует строку `run_read_revisions`, читает актуальный JSON, увеличивает общую revision и присваивает её затронутым разделам. Сохраняет объединённый JSON с версиями и, при необходимости, новым наблюдением PR. Сохранить порядок блокировок, при котором бизнес-строки блокируются перед revision в детерминированном порядке Run ID. SCM и другое внешнее I/O выполняются до транзакции.
3. В той же транзакции публикуется `RunChangedEvent` через существующий PostgreSQL канал `hgsdlc_run_events_v1`. Уведомление остаётся компактным (`runId`, `projectId`, `revision`, `changes` и служебные поля). Standalone сохраняет доставку локальных событий после commit. Сериализация JSON и уведомление участвуют в общей фиксации, rollback не оставляет новую ревизию или наблюдение.
4. Control Plane читает актуальную авторизованную проекцию и версии разделов из согласованного снимка БД. Добавляет необязательное поле `sectionRevisions` в `run.snapshot` и `run.updated` существующего `/api/events/runs`.
5. Фронтенд сравнивает версии разделов с последней загруженной версией открытой панели и читает её существующий REST endpoint только при необходимости. При смене Run/узла/Gate, reconnect или resync берёт версии из нового snapshot. Несколько изменений, объединённых в одно уведомление, сохраняются в версии каждого затронутого раздела. Параллельное чтение более новой проекции и более старого уведомления также безопасно за счёт версий из БД.

```mermaid
flowchart LR
  W[Worker или API writer] -->|Изменение данных и revision в одной транзакции| DB[(PostgreSQL)]
  DB -->|PG NOTIFY после commit| CP[Control Plane]
  CP -->|Чтение актуальной проекции| DB
  CP -->|SSE snapshot или update| UI[Run Console]
  UI -->|REST при изменении версии нужного раздела| CP
```

Версии читаются в том же согласованном JDBC snapshot, что и текущая Run projection. Control Plane сохраняет группировку чтений и fan-out. При отсутствии подписчиков чтения ради SSE не выполняются. Фронтенд использует одну общую авторизованную подписку на выбранный Run, включая Gate в Run Console и Flow Debugger.

### Переключатель и режим восстановления

Переиспользовать существующий ключ `runtime.events.runs.enabled`, уже представленный полем `run_events_enabled` в Runtime Settings. Серверное состояние SSE определяется `RunStreamAccess` и полнотой начального снимка `useRunEventFeed`. Существующий `/api/events/runs` возвращает HTTP 204 при выключенной настройке. При отключении активные подписки прекращают доставку, повторное подключение восстанавливается существующим механизмом reconnect.

| Состояние | Режим обновления |
| --- | --- |
| Флаг включён, получен полный snapshot с версиями разделов | SSE и адресные REST-чтения при изменении версий |
| Флаг отключён, сокет потерян, snapshot неполный или сервер ещё не передаёт версии разделов | Существующий REST-polling затронутых активных панелей и новый регулярный fallback списка Run Console |
| Логи исполнения | Существующий REST-polling только в видимом просмотрщике с отменой запроса и паузой в фоне |
| Файлы Code Editor | Существующее owner-specific чтение и видимый polling |

В обоих режимах бизнес-сервисы продолжают записывать версии и PR-наблюдения. Существующая задача опроса SCM на Worker продолжает работать независимо от переключателя. При обновлении в смешанном кластере отключить SSE до миграции и обновления всех writer и reader ролей. Дополнительные runtime flags не требуются.

---

## Шаги реализации

### Шаг 1 — Схема и транзакционные версии разделов (medium)

**Цель** — добавить единое состояние чтения с корректной конкурентной записью, сохранив текущие версии и fencing.

**Файлы**

- `backend/database-schema/src/main/resources/db/changelog/156-run-read-state.sql` (следующий свободный номер на исходной ревизии) и `db.changelog-master.yaml` — единственная additive migration.
- `deploy/k8s/worker-postgres.sql` — дополнить существующий столбцовый `UPDATE` grant на `run_read_revisions` для новой колонки. Сохранить действующие ограничения доступа владельца и проверить сценарии выдачи grants после migration.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/events/RunReadRevisions.java` — чтение, блокировка, объединение и атомарная запись `read_state_json` вместе с `revision`. Добавить типизированную модель состояния чтения в модуль-владелец.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/events/TransactionalRunChanges.java`, `HibernateRunChanges.java`, порт `RunChangeRecorder`, `RunChangePersistenceConfiguration.java` — расширить накопление изменений в рамках транзакции и отображение действующих `RunChangeKind` на разделы.
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/persistence/execution/events/RunEventWriterTest.java`, соответствующие PostgreSQL-варианты и migration inventory tests — транзакционная семантика, схема и совместимость.

**Детали реализации**

1. Добавить колонку `read_state_json TEXT DEFAULT '{}' NOT NULL` к `run_read_revisions`, обновить master и строгие проверки схемы. Существующим строкам сохранить `run_id`, `project_id` и `revision`. Rollout допускает старых читателей с прежним SELECT и старых писателей с data defaults при выключенном SSE.
2. Расширить существующий механизм накопления изменений. Внутренний тип раздела и данные PR наблюдения передаются владельцу в текущей транзакции. Не расширять PostgreSQL wire payload. Сохранять совместимые базовые `RunChangeKind` для уведомлений и группировать разделы независимо от этих транспортных типов. В частности, отдельный раздел `externalGate` может иметь существующий `GATE_CHANGED`, а изменения PR и hooks — семантически соответствующий существующий сигнал Run.
3. При создании строки использовать безопасный upsert/merge, затем блокировать её и объединять JSON на основе актуальной версии. Конкурентные обновления разных разделов обязаны сохранять оба набора ключей. Повтор без изменения данных версии не увеличивает. Удаление Run сохраняет действующий tombstone-сигнал и удаляет JSON вместе со строкой. H2 и PostgreSQL проходят одинаковые контрактные проверки.

**Зависит от** — нет.

**Проверка** — migration tests на установленной схеме и свежей H2/PostgreSQL, `RunEventWriterTest` (включая rollback, REQUIRES_NEW, конкурентную запись двух разделов одного Run, удаление, старую строку `{}`), проверка `worker-postgres.sql` на настоящей роли Worker. Скомпилировать backend и проверить `ArchitectureTest`, `RuntimeArchitectureTest`, `verifyBackendModuleGraph`.

### Шаг 2 — Полнота регистрации DB-изменений (medium)

**Цель** — обеспечить уведомление от всех указанных источников, используя существующие транзакции владельцев.

**Файлы**

- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/events/HibernateRunChanges.java`, `TransactionalRunChanges.java`, `RunReadRevisions.java` и native repositories Gate/Attempt/Audit — сопоставить все переходы нужным разделам.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/externalgate/ExternalGateExchangeRepositoryImpl.java` и `ExternalGateDispatchRecoveryRepositoryImpl.java` — обработать exchange insert/update/delete и native изменения.
- `backend/modules/notifications/src/main/java/ru/hgd/sdlc/adapters/persistence/webhook/WebhookRepositoryImpl.java`, `NotificationOutbox.java`, публичные контракты `notifications-api` и composition bridges — передавать сведения об изменении записей доставки владельцу общей Run revision в одной транзакции.
- Существующие writer, Gate, External Gate и Notifications integration tests — проверка каждого committed источника и rollback.

**Детали реализации**

1. Для Human Gate существующие `GATE_CHANGED` уже покрывают Hibernate-изменения gate, review cycles, slots, comments/replies и сохранённые статусы принятых команд. Проверить native SQL accept/apply/reject/invalid/conflict и существующие маркеры. Для command receipt обновление версии должно происходить и когда Run/Gate status не поменялся. Все перечисленные виды изменений помечают `gate`. При чтении обсуждения сохранить актуальное имя автора и правила обновления атрибуции из OpenSpec `gate-review-comments`, включая повторное открытие и явное обновление закрытой истории. Проверить, какие изменения метаданных активного обсуждения требуют отдельного сигнала через междоменный контракт.
2. Для Audit использовать существующий `AUDIT_CHANGED`, включая события, появившиеся до/после terminal status и закрытия Gate. Аудит и зависящие от него prompt/публикация получают один раздел `audit`.
3. Связать существующий execution marker External Gate с `externalGate`. Дополнить регистрацию изменений exchange по `executionId → runId`, в том числе при обновлении duplicate count, результата и ограничении истории. Сохранить прежнее отображение текущего Gate и транзакционные барьеры owner.
4. Факт завершения webhook delivery записывается отдельной короткой транзакцией Notifications. Через публичный контракт и междоменную композицию передать сигнал с `runId` существующему writer tracker в этой же транзакции. Проверить также изменение отображаемого имени hook и cascade/delete записей, если они меняют результат `/outbound-records`. Использовать существующую дедупликацию по Run/разделу. Поздняя доставка после terminal status инициирует обновление при успешном commit. Сохранить автономность Notifications и durable outbox.

**Зависит от** — шаг 1.

**Проверка** — целевые writer tests на Gate comment/reply, принятые и завершённые команды, audit insert, exchange insert/update/delete и позднюю запись outbound. Для Notifications проверить независимую транзакцию, rollback, авторизацию просмотра и module context без зависимости от внутренних persistence-классов Orchestration.

### Шаг 3 — Наблюдаемое состояние PR в общей строке (high)

**Цель** — получать изменения PR из уже существующего опроса SCM на Worker и доставлять их через общий Run event.

**Файлы**

- `backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/RunPrStateService.java`, `application/execution/port/out/RunPrMergeTransitions.java`, `application/execution/PublishPipelineTxService.java` — сохранять наблюдения через действующий fenced переход владельца.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/events/TransactionalRunChanges.java`, `RunReadRevisions.java` — сохранение `pullRequests` в общем JSON и версии `pullRequests`.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/service/RunOwnerDataQueryService.java`, `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunOwnerDataController.java`, действующие read-порты и role composition — чтение сохранённого наблюдения через существующий GET `/api/runs/{runId}/pr-states`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/execution/service/RunPrStateServiceTest.java`, `WorkerOwnerReadRoutingTest` и PostgreSQL owner/merge tests — состояние multi-repo PR и гонки смены владельца.

**Детали реализации**

1. Переиспользовать `pollAwaitingMergeRuns` и результат `fetchPrStates`. Физический запрос к SCM остаётся на владельце и выполняется вне DB-транзакции. Запись результата выполняется внутри существующего fenced owner transition с проверкой Run, owner/incarnation, допустимого статуса и актуальных PR identities.
2. Сохранять компактный список наблюдений в одном `read_state_json.pullRequests`. Сравнивать смысловые данные по alias, PR URL/number, merged, closed, merge commit SHA и unavailable. При неизменном наборе дополнительная revision и `pg_notify` не нужны. При retry/re-publish проверять актуальность observation по identity. Недоступное SCM наблюдение отражается в JSON с сохранением правил существующего бизнес-перехода. Сохранение наблюдения о частичном или полном merge и соответствующих событий терминального перехода производится согласованно.
3. Сохранённое наблюдение читается Control Plane с прежней авторизацией. В штатной обновлённой версии endpoint отдаёт одну и ту же проекцию и при SSE-driven чтении, и при fallback-polling. При отсутствии данных до первого опроса сохранять семантику `unavailable`/неизвестного результата. Для rollout с выключенным SSE допускается существующий owner-specific read до появления наблюдения. При включённом SSE запросы UI используют сохранённый результат SCM. Сохранять корректность дожидания всех PR и `PR_CLOSED_WITHOUT_MERGE`. Scheduler выполняется независимо от видимости панели подписчика.

**Зависит от** — шаг 1, независим от доработки Gate/Audit/Notifications на шаге 2.

**Проверка** — partial merge, closed без merge, unavailable и recovery, повтор с неизменными данными, повторная публикация с новым PR, stale fence, cancel во время SCM вызова, несколько одновременных читателей. Зафиксировать отсутствие SCM-вызовов на каждый UI GET в режиме SSE и корректность одного адресного опроса Worker для группы PR.

### Шаг 4 — Проекция SSE и общий клиентский переход (medium)

**Цель** — раздавать версии разделов через существующий поток Run с безопасным восстановлением после coalescing/reconnect.

**Файлы**

- `backend/modules/orchestration-api/src/main/java/ru/hgd/sdlc/application/execution/event/RunProjection.java` — необязательное версионируемое поле `sectionRevisions`, безопасный DTO.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunEventProjectionQueryImpl.java` — одно чтение актуальных секционных ревизий вместе с общей projection.
- `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/events/RunEventSubscriptions.java`, `RunEventStreamController.java`, `RunStreamAccess.java` — доставка версий с использованием существующего flag contract, bounded fan-out и scope authorization.
- `frontend/src/shared/lib/runEventFeed.ts`, `runEventProjection.ts`, `useRunEventFeed.ts`, `useRunPolling.ts` и общий хук обновления Run-ресурса — сравнение версий, единая подписка, fallback и отмена запросов. Новый hook создавать для общего повторно используемого механизма, сохраняя контракты остальных пользователей polling.
- `RunEventProjectionQueryTest`, `RunEventSubscriptionsTest`, `PostgresNotificationReceiverTest`, `runEventFeed.test.ts`, `useRunEventIntegration.test.tsx` и целевые frontend regression tests.

**Детали реализации**

1. Расширить `RunProjection` полем со значениями версий разделов, полученными из `read_state_json` в той же read-транзакции. Snapshot и update содержат актуальные версии. Локальный `changes` из NOTIFY может описывать более раннее изменение. При решении, какой REST-ресурс актуализировать, фронтенд использует сохранённые секционные версии. Проверить `runDetailChanged` и целевые загрузки `useRunDetail` при новых событиях, чтобы инвалидация отдельной панели сохраняла основной поток компактным и не порождала лишние GET Run/nodes.
2. При успешном полном snapshot с новым полем выполнить начальный GET открытого ресурса, затем обновлять только при изменении его версии. При отсутствующем/старом поле, HTTP 204, transport error или resync включать текущий polling до следующего полного snapshot. При переходе между режимами отменять таймеры и устаревшие запросы. При серии событий объединять одинаковые refresh-запросы и запускать один следующий после завершения in-flight чтения. Защищать состояние по авторизационной области, Run/Gate/attempt и версии запроса, сохраняя ручной refresh.
3. Сохранить исходную частоту и авторизацию Run snapshots/reconnect. Проектные фильтры, список, overview и IDE продолжают использовать действующую wire schema и игнорировать необязательное новое поле при старой версии клиента. Состояние PR передаётся существующим REST, объём `run.snapshot` и `run.updated` остаётся ограниченным.

**Зависит от** — шаги 1–3.

**Проверка** — уведомление revision N с чтением уже N+1, полученные out-of-order/coalesced уведомления разных разделов, новое подключение без history, принудительный resync и revocation, старый snapshot без секций, HTTP 204, восстановление, отсутствие второго одинакового SSE соединения для открытых панелей, отсутствие polling GET при стабильном здоровом потоке, отсутствие потерянного обновления при медленном REST ответе.

### Шаг 5 — Переход панелей и fallback Run Console (medium)

**Цель** — перевести конкретные поверхности UI на общий механизм, сохранив REST API, формы, черновики и применимость текущих действий.

**Файлы**

- `frontend/src/domains/runtime/run-console/hooks/useRunList.ts`, `useRunDetail.ts`, `api/runConsoleApi.ts` — добавить регулярный fallback списка и счётчиков и сохранить текущий fallback detail Run/nodes при недоступности общего потока.
- `frontend/src/domains/runtime/gate/hooks/useGate.ts`, `useGateRun.ts`, `useGateReview.ts`, `useGateReviewComments.ts`, `useGateClarification.ts`, `useGateCommandStatus.ts` и их Run Console/Flow Debugger callsites — использовать версии `gate`, сохранить получение Run ID из действующих данных и поведение самостоятельных Gate страниц.
- `frontend/src/domains/runtime/run-detail/hooks/useAuditEvents.ts`, `usePrStates.ts`, `useNodeDetail.ts`, `ui/ExternalGatePanel.tsx`, `ui/PublishPipeline.tsx`, `ui/NodeDetailPanel.tsx`, `frontend/src/shared/lib/useRunHooksPolling.ts` — адресное обновление по соответствующему разделу.
- `runConsoleHooks.test.tsx`, `gateHooks.test.tsx`, `runDetailHooks.test.tsx`, `runDetailUi.test.tsx`, `useRunHooksPolling.test.ts`, тесты Flow Debugger/Run Console и ранее добавленный `useNodeExecutionLog.test.ts`.

**Детали реализации**

| Панель | Обновление при SSE | Fallback |
| --- | --- | --- |
| Список Run Console и счётчики | Существующий list snapshot/feed | Добавить polling списка и счётчиков, ориентир 5 секунд, с текущей фильтрацией и пагинацией |
| Run detail, граф, таймлайн | Существующая проекция Run и attempts | Существующий 2-секундный polling активного Run |
| Human Gate, review, clarification, команды и обсуждения | Версия `gate`, адресный GET. Workspace diff обновлять при изменении относящихся к нему метаданных Gate | Существующий polling активных Gate/commands, ручной refresh и чтение после mutation |
| Audit, publish audit и ожидание prompt | Версия `audit` | Существующий polling активной панели или ожидания события prompt |
| External Gate execution/exchanges | Версия `externalGate` | Существующий polling активного execution |
| Hooks | Версия `outboundHooks`, в том числе после завершения Run | Опрос открытой вкладки, включая поздние outbound deliveries после terminal status |
| Публикация PR | Версия `pullRequests` и existing PR endpoint | Polling существующего endpoint при видимой применимой панели, включая получение итогового состояния |

Список сохраняет сортировку, фильтры, страницу и сводку. Gate сохраняет actor/context guards, черновики, локальные подтверждённые комментарии, авторизацию, ручной refresh, проверки idempotency и обработки conflict. При закрытии Gate должен быть дочитан итоговый статус. Audit сохраняет cursor/filter и корректно обрабатывает инвалидацию текущей выборки. Поздний ответ старого Run/фильтра отбрасывается. Поллинг прекращается на скрытой вкладке/панели там, где это не мешает управлению принятой командой. Запрос при открытии или ручном refresh остаётся обычным REST-чтением во всех режимах.

Логи Run и Flow Debugger продолжают работать по действующему REST-polling с offset и отменой в скрытом просмотрщике. Code Editor использует текущий owner-specific REST.

**Зависит от** — шаг 4.

**Проверка** — компонентные и hook tests для каждой строки таблицы с HTTP 204/неготовым feed и здоровым feed. Проверить смену выбранного Run/Gate/attempt, сохранение draft при событиях, повторное открытие и terminal status, отсутствие периодического GET нужного ресурса после snapshot при отсутствии событий, адресное refresh при нужной версии, смену `false → true → false` без перезагрузки. Сравнить отсутствие скрытого polling логов до и после изменения.

### Шаг 6 — Регрессия и приёмка split-кластера (medium)

**Цель** — подтвердить эквивалентное поведение при обоих значениях Runtime flag и корректность межрепличного SSE при реальном PostgreSQL.

**Файлы**

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/WorkerSplitOwnerHttpPostgresTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/events/RunEventSubscriptionsTest.java`, `backend/event-stream/src/test/java/ru/hgd/sdlc/eventstream/PostgresNotificationReceiverTest.java` — целевые cross-replica сценарии и транспортные сбои.
- Существующие изолированные `testing/e2e/` сценарии Run Console, Flow Debugger, Gate, External Gate, Audit и webhook/PR — точечные проверки, необходимые для обоих режимов.
- `docs/spec/architecture/control-plane-execution-plane.md` и затронутые эксплуатационные документы — зафиксировать принятый контракт после реализации и фактическую процедуру переключения.

**Детали реализации**

1. Проверить migration на данных до расширения SSE, сохранность исторического `revision`, работоспособность H2 Standalone, PostgreSQL и ролевых classpaths. Применить migration и обновить выданные column grants перед включением новых writers. Смешанный rollout выполняется с выключенным flag, актуальная подписка доступна после обновления всех API и Worker.
2. В изолированном PostgreSQL-кластере с двумя API и двумя Worker открыть один Run через обе API. Изменить review/comment/reply через одну API, исполнить Gate и External Gate на Worker, создать audit, получить webhook доставку после terminal и частичный PR merge, проверить актуальность обоих UI после commit. Повторить при разрыве listener, API failover и reconnect. Проверить чтение без workspace для DB-данных и актуальный RBAC.
3. При включённом флаге измерить количество запросов детальных панелей в покое и на изменение одной версии. При отключённом проверить наличие и прекращение fallback-polling, корректность данных и списка. Проверить, что PG NOTIFY payload остаётся малым, чтения projection сгруппированы, очереди не растут бесконтрольно, скрытые логи не опрашиваются. Внешний PR SCM опрашивается scheduler независимо от числа браузеров.

**Зависит от** — шаги 1–5.

**Проверка**

- `cd backend && ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest` с Java 21 и имеющимся PostgreSQL test environment. Отдельно проверить выбранный 2×2 split-сценарий и grants.
- `cd frontend && npm test`, `npm run typecheck`, `npm run lint`, `npm run build`.
- `testing/e2e/scripts/run-local.sh` с изолированной БД и обоими значениями `HGSDLC_E2E_RUN_EVENTS` для затронутых сценариев. Зафиксировать результаты и причины возможных skips/failures согласно `AGENTS.md`.

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
| --- | --- | --- | --- |
| Lost update при конкурентной записи JSON | medium | high | Блокировка существующей revision-row после бизнес-блокировок, merge актуального JSON, одна атомарная запись и детерминированный порядок |
| Пропуск вида изменения при объединении NOTIFY или reconnect | high | high | Версии разделов, сохранённые в БД и включённые в каждый свежий снимок, сверка при первом snapshot и resync |
| Старый writer не обновляет section revisions | medium | high | Additive migration, выключенный flag в смешанном кластере, предыдущий REST fallback и проверка версии wire поля |
| Неполные native SQL/notifications markers | medium | high | Инвентарь реальных write paths, writer tests на commit/rollback и вызовы через публичную междоменную композицию |
| Сохранение PR наблюдения от старого owner или PR identity | medium | high | Existing fenced transition, актуальная PR identity, сравнение результата в короткой транзакции |
| Избыточные SCM-запросы или fan-out REST | medium | medium | Один существующий адресный опрос PR, фиксирование только изменившихся наблюдений, чтение состояния Control Plane, одна подписка Run, адресное чтение нужного раздела |
| Потеря пользовательского draft или late response | medium | high | Существующие контекстные guards, отмена/версия запроса, адресное обновление read state, сохранение поведения mutation/conflict |
| Выключенный SSE оставляет список Run Console без обновления | high | medium | Явный регулярный fallback списка по текущим фильтрам, stop/resume по готовности потока |

## Критические точки

- Сохранить общую строку `run_read_revisions` единственным местом чтения и записи секционных ревизий и PR-наблюдений. Любое расширение разделов реализуется в типизированной JSON-модели.
- Доказать корректную фиксацию JSON и глобальной revision конкурирующими транзакциями до переключения фронтенда на секционные версии.
- Принимать только готовый snapshot с версиями разделов для SSE-обновлений панелей. При старом контракте сохранять polling.
- Сохранить owner fencing для PR и External Gate, доменную авторизацию, действующие outbox guarantees, права Worker на ровно одну добавленную колонку и текущие limits SSE fan-out.

## Итоговые критерии готовности

- [ ] Единственное изменение схемы данных — новая колонка `run_read_revisions.read_state_json`. Fencing-версия `runs.resource_version` сохраняет действующий контракт.
- [ ] Все согласованные источники данных корректно меняют версии своих разделов в общей транзакции. JSON после конкурентных обновлений содержит изменения обоих разделов. Rollback, purge и retry проверены.
- [ ] PR наблюдается владельцем через единый существующий scheduler, результаты частичного и итогового merge читаются из общей проекции. SCM обращения выполняются независимо от числа SSE-клиентов.
- [ ] При `runtime.events.runs.enabled=true` данные обновляются через одну общую подписку Run и адресное чтение нужного REST-ресурса. При `false` или недоступном потоке используется polling, включая Run Console list/detail.
- [ ] Reconnect/resync восстанавливает все секции из snapshot, Gate draft и command lifecycle сохранены, данные чужого scope не выдаются, поздние terminal deliveries читаются корректно.
- [ ] Для логов сохраняется REST-polling видимого viewer с отменой и паузой. Code Editor сохраняет действующий маршрут.
- [ ] Полный backend suite, migration tests, module graph и architecture checks прошли. Frontend tests, typecheck, lint без новых ошибок и production build прошли. Изолированные E2E и split PostgreSQL проверки подтвердили оба режима.
