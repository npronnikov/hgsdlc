---
version: "1.0"
status: implemented
last_updated: 2026-12-20
---

# Control Plane и Execution Plane

Платформа использует одну бизнес-БД. Control Plane принимает глобальные команды и управляет жизненным циклом доменных данных. Назначенный Worker исполняет автономный тик Run через локальные Java-контракты Orchestration и владеет физическим workspace. Standalone загружает те же модули в одной JVM.

## Состав backend

| Модуль Gradle | Ответственность |
| --- | --- |
| `:control-plane` | Публичный REST, авторизация команд, owner routing, глобальное управление. Включает Scheduling и Event Stream |
| `:worker` | Физические адаптеры ACP, Shell, Git, файловых операций и supervisor, приватный HTTP владельца и локальная диагностика |
| `:standalone` | Композиция обеих ролей с локальным owner transport и SPA |
| `:modules:identity`, `:modules:projects`, `:modules:integrations` | Хранение Identity/Projects/Integrations, чтение через публичные контракты, формирование параметров запуска |
| `:modules:catalog`, `:modules:catalog:authoring` | Состояние каталога и разрешение версий. Authoring и Git-публикация загружаются в API и Standalone |
| `:modules:orchestration-api`, `:modules:orchestration`, `:modules:orchestration:execution` | Проекции, публичные операции, Run/Gate/attempt state, fencing, очередь, транзакционные переходы и автономный тик |
| `:modules:evaluation`, `:modules:evaluation:workflow`, `:modules:evaluation:execution` | Benchmark, basket, definitions, report publication, Judge/evidence workflow и owner-local исполнение. Физические действия выполняются через порты Worker |
| `:modules:assistant` | Conversation/message/proposal состояния, история и контракты выполнения Assistant. ACP-адаптер размещён в Worker |
| `:modules:notifications-api`, `:modules:notifications` | Выбор уведомлений, транзакционный outbox и идемпотентная доставка |
| `:modules:analytics-api`, `:modules:analytics`, `:modules:analytics-metrics`, `:modules:analytics:observability` | Read model, выборки аналитики, локальные метрики и наблюдаемость владельцев |
| `:modules:scheduling`, `:modules:scheduling:receiver` | Control Plane engine db-scheduler и типизированный адресный receiver с журналом invocation. Worker содержит receiver |
| `:event-stream` | Авторизованная доставка Run и Assistant событий, bounded fan-out и snapshot/reconnect через SSE |
| `:modules:configuration`, `:modules:runtime-settings` | Техническое хранилище system_settings, типизированные настройки и адаптеры чтения/команд |
| `:shared-kernel`, `:modules:http-streaming` | Общие технические примитивы и транспорт SSE |
| `:modules:user-audit-api`, `:modules:user-audit` | Журнал действий: контракты и фабрики записей для точек подключения; реализация целиком, включая HTTP-адаптеры, сервлетную обвязку, запись и чтение через JDBC по собственному подключению и собственный changelog `db/changelog/audit/` в ресурсах модуля |
| `:database-schema`, `:runtime-composition` | Единый Liquibase master, общая ролевая Spring-конфигурация и междоменные адаптеры |

## Spring-композиция ролей

```mermaid
flowchart TD
    api[ApiApplication] --> public[ApiModuleConfiguration]
    api --> remote[ApiOwnerTransportConfiguration]
    worker[WorkerApplication] --> execution[WorkerModuleConfiguration]
    worker --> private[WorkerHttpConfiguration]
    standalone[HgdSdlcApplication] --> public
    standalone --> execution
    standalone --> local[StandaloneRunConfiguration и SPA]
    api & worker & standalone --> common[RuntimeCompositionConfiguration и RuntimeStartupConfiguration]
    public & execution & common --> owners[Конфигурации доменов-владельцев]
    common --> persistence[RuntimePersistenceConfiguration]
    persistence --> schema[database-schema]
```

Все три production entry points явно импортируют общую инфраструктуру и конфигурацию своей роли. `ApiModuleConfiguration` подключает публичные use cases, HTTP, Scheduling и Event Stream. `WorkerModuleConfiguration` подключает физическое исполнение и lifecycle владельца. Раздельные entry points добавляют внутренний HTTP-транспорт. Standalone импортирует обе функциональные конфигурации, связывает owner operations с локальными use cases и раздаёт SPA. Конфигурации функций используют явные `@Import` и `@Bean`.

Новый сервис домена регистрируется в функциональной конфигурации своего модуля. Репозитории и managed entities принадлежат доменам. `RuntimePersistenceConfiguration` подключает owner-конфигурации и единую persistence unit с узкими package scopes для сущностей, converters и Spring Data interfaces. Междоменные связи подключаются из `runtime-composition`, а публичный REST и приватный HTTP владельца — в соответствующей ролевой конфигурации. Для операции, которая нужна Standalone и split, общий use case подключается через один функциональный блок, а способ доставки определяется ролью. Проверки полного контекста и собственных classpaths подтверждают состав beans, маршрутов, lifecycle и jobs.

### Запуск и проверка

| Артефакт | Entry point | `HGSDLC_APPLICATION_ROLE` | Команда сборки из `backend/` |
| --- | --- | --- | --- |
| `hgsdlc-control-plane.jar` | `ApiApplication` | `api` | `./gradlew :control-plane:bootJar` |
| `hgsdlc-worker.jar` | `WorkerApplication` | `worker` | `./gradlew :worker:bootJar` |
| `human-guided-sdlc-*.jar` | `HgdSdlcApplication` | `standalone` | `./gradlew :standalone:bootJar` |

`RoleApplication` устанавливает defaults соответствующего entry point и канонизирует `hgsdlc.application.role` до инициализации beans. Несовместимая или неизвестная роль отклоняется до запуска lifecycle. Сохраняются default `spring.jpa.open-in-view=false` и `hgsdlc.scheduler.enabled=true`. Включённый Scheduler регистрирует все действующие типы `SchedulerJobName`, включая `scheduler-worker-sync`. Docker targets `control-plane-runtime`, `worker-runtime` и `runtime` используют соответствующие JAR и role properties. Kubernetes Deployment Control Plane называется `hgsdlc-control-plane`, Service — `control-plane`.

Полные role integration tests используют реальные production roots с явно заданными тестовыми свойствами. `StandaloneTestEnvironment.application(...)` выбирает role builder и профиль `test`. Частичные Spring tests импортируют нужные конфигурации и fixtures. Изолированный E2E runner запускает `:standalone:bootRunE2e` через `E2eApplication` из отдельного source set `standalone/src/e2e`, который добавляет stub-адаптеры и seeders к Standalone root. Локальный запуск production-композицией по-прежнему выполняется через `:standalone:bootRun`.

Разрешённые прямые зависимости по scope и фактические compile/runtime/test/E2E classpaths фиксируются в [Gradle-конфигурации](../../../backend/build.gradle.kts). Control Plane и Worker объявляют используемые домены явно через `implementation`. Standalone объявляет обе роли и домены, непосредственно используемые локальным транспортом, а тестовые и E2E зависимости имеют собственные scopes. В `runtime-composition` единственный project export через `api` — `:modules:analytics-api`, публичные типы расписаний и наблюдаемости. `:database-schema` подключается через `runtimeOnly`. [ArchUnit](../../../backend/standalone/src/test/java/ru/hgd/sdlc/ArchitectureTest.java) проверяет владельцев JPA-сущностей по фактическим артефактам и доступ к репозиториям через границы модулей. Локальные переходы Run/Gate/Node внутри Orchestration используют managed JPA state с единой транзакционной семантикой. Порты чтения, авторизации и команд для HTTP, Assistant и физического исполнения ACP передают detached records. Event Stream и Evaluation получают проекции и факты выполнения через публичные контракты владельца.

Публичный Java-контракт принадлежит модулю, который владеет операцией. Production-потребитель явно объявляет зависимости на фактически используемые артефакты, включая типы в общих Java packages, generic signatures и nested classes. Gradle `api` применяется для типов поддерживаемых публичных сигнатур и сознательно реэкспортируемых owner contracts. Внутренние зависимости имеют scope `implementation`. `verifyBackendModuleGraph` сверяет direct declarations и resolved classpaths и проверяет отсутствие циклов production-графа.

Единственная реализация `ProjectAccess` зарегистрирована в Projects. Orchestration использует этот контракт для внутренней проверки видимости проекта и сохраняет собственные Run/Gate/Schedule guards. `SecurityConfig` применяет `IdentityAuthorization` для доступа к Analytics. `analytics:observability` зависит от `orchestration-api`, где размещены `WorkerRoutingQueries`, `AcpRuntimeStatusSnapshot` и `DiskSpaceInfo`. Ранее зарегистрированный `WorkerRouteDirectory` реализует routing query на едином cache, сохраняя проверку Worker incarnation. Runtime Settings использует owner contracts `CodingAgentCheckQueries`, `CodingAgentModelQueries` и `CodingAgentModelCatalogCommands`. Инвалидация model catalog делегируется зарегистрированному транзакционному bean владельца в действующей транзакции настроек.

P1 — Module Boundary Cleanup принят на code SHA `b8882376a98abc7aa17ab1735233ae6cb1575a5c`. Результаты всех проверок, обоснование Gradle exports и остаточные архитектурные задачи приведены в [журнале приёмки P1](../../superpowers/plans/2026-12-19-domain-architecture-cleanup/execution-journal.md).

## Тик и события

1. Control Plane атомарно принимает Run/команду, привязывает владельца и сохраняет слепок запуска.
2. Worker принимает адресное уведомление либо подбирает сохранённую работу. Orchestration проверяет owner/incarnation, допустимый статус и активную попытку.
3. Физические адаптеры выполняют действия вне DB-транзакции. `RunStepService` выбирает ноду и попытку, делегирует исполнение специализированным сервисам и преобразует внутренний `StepResult` в исход шага диспетчера. Начало и результат попытки фиксируются локальными use cases, затем тик продолжает следующий допустимый шаг.
4. Выход тика подтверждает остановку процессов, принадлежащих задаче, прежде чем освобождать допуск.

AI и Command владеют жизненным циклом своих попыток и вызывают общий `OwnedStepTransitions` для подтверждённого завершения, обработки ошибки, retry, revisit и проверки RUNNING fence. Общий сервис использует действующие короткие транзакции переходов и физические порты, сохраняя независимость от исполнителей. `StepResult` передаёт исход и границу тика без ресурсов ACP, JPA-сущностей или отложенных действий. `WorkerNodeExecutionConfiguration` регистрирует общий сервис в Worker и через импорт Worker в Standalone. Classpath Control Plane не содержит `orchestration:execution`. [Координатор](../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java) · [Общие переходы](../../../backend/modules/orchestration/execution/src/main/java/ru/hgd/sdlc/application/execution/service/OwnedStepTransitions.java) · [Ролевая конфигурация](../../../backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerNodeExecutionConfiguration.java)

Наблюдаемые изменения имеют согласованные ревизии Run. Standalone использует Spring Events после commit, split PostgreSQL — транзакционный LISTEN/NOTIFY и независимый Event Stream каждой API-реплики. Клиент получает snapshot через `GET /api/events/runs`, затем актуализацию, включая resync при потере сигнала. Долговечные команды и уведомления хранятся в DB queues, scheduler receipts и notification outbox.

### Обновление Run Console

Orchestration хранит общую read revision и компактное состояние разделов в одной строке `run_read_revisions`. Миграция 157 добавляет `read_state_json TEXT DEFAULT '{}' NOT NULL`. Бизнес-переходы сохраняют свои версии и owner fencing.

В транзакции изменения writer фиксирует новую общую ревизию, соответствующие версии `gate`, `audit`, `externalGate`, `outboundHooks`, `pullRequests` и `trackedRevision`. Блокировка строки ревизии после бизнес-блокировок сохраняет изменения параллельных транзакций. Транспорт передаёт прежний компактный RunChangedEvent, а Control Plane читает актуальные секционные версии в согласованной транзакции проекции. Снимки `run.snapshot` и обновления `run.updated` включают необязательный объект `sectionRevisions`.

Исторический JSON `{}` интерпретируется с текущей общей ревизией для всех разделов. Разрыв покрытия `trackedRevision`, отсутствующая строка или некорректный формат делают секционные версии недоступными. Клиент восстанавливает чтение через REST. Следующее изменение новым writer закрывает разрыв покрытия, сбрасывая недостоверное PR-наблюдение.

Run Console и Flow Debugger используют общую авторизованную подписку Run. Открытые панели перечитывают свои REST-ресурсы при изменении соответствующего раздела, включая review, обсуждения и команды Gate, Audit, External Gate и поздние доставки webhook. Worker опрашивает SCM существующей задачей PR независимо от числа подписчиков, сохраняет изменившееся наблюдение после проверки owner fence и PR identities. Control Plane читает достоверное наблюдение даже при недоступном Worker.

Ключ `runtime.events.runs.enabled` применяется во всех ролях, значение по умолчанию — `false`. Выключенный поток отвечает HTTP 204. При недоступном соединении или неполном снимке интерфейс использует REST-polling, включая списки Run и отладочных Run. Поток восстанавливается с новым snapshot, а после отзыва доступа защищённые данные перечитываются с актуальной авторизацией. Логи продолжают опрашиваться по offset в видимом просмотрщике с отменой и паузой в фоне. Code Editor сохраняет owner-specific REST.

## Квитанции команд

Публичные DB-команды Catalog, Benchmark и Run creation используют `OperationGateway`. Авторизация проверяется перед lookup результата и повторно внутри транзакции после бизнес-блокировок и успешного резервирования ключа, до бизнес-изменения. Такой порядок учитывает отзыв доступа во время ожидания конкурирующей транзакции. При отказе незавершённое резервирование откатывается. Scoped reservation, бизнес-изменения, сериализованный DTO и HTTP-статус фиксируются одной транзакцией. Для Benchmark launch подготовка источников на Worker выполняется до транзакции. Повтор принятой команды использует сохранённый результат без новой подготовки.

Для пользовательских HTTP-квитанций `actor_user_id` хранит неизменяемый UUID аккаунта без внешнего ключа на `users`. Hash, scope и `Idempotency-Key` совместимы с предыдущими API. При replay проверяются UUID, hash и актуальный доступ. Историческая запись без UUID разрешается только при подтверждённом предшествовании времени создания текущего аккаунта времени квитанции. Это ограниченная совместимость, зависящая от синхронизации часов. Для трёх Catalog save сохраняется legacy-статус 200, для Benchmark create, copy и launch — 201 при допустимой завершённой квитанции без статуса. Квитанции API key, Gate и Scheduler сохраняют прежние правила идентификации и replay.

Глобальная задача Scheduler `system-data-prune` запускается ежедневно в 04:00 в зоне `hgsdlc.scheduler.zone`. Завершённые квитанции подлежат удалению после 24 часов с `completed_at` по 1000 записей за транзакцию, с общим cutoff по времени БД. При штатном ежедневном расписании они фактически могут храниться примерно 24–48 часов. Пока запись существует, применяются правила replay. После удаления ключ может быть принят как новая команда с текущими бизнес-проверками. Долговечное состояние принятых Gate и автоматических Scheduler операций хранится отдельно. Незавершённые квитанции не очищаются автоматически.

Исторический незавершённый ключ возвращает диагностируемый conflict. Для ручной сверки сопоставляют scope и ключ с журналами API, данным ресурса, версиями Catalog, заявками публикации, Benchmark Run и дочерними cases, при необходимости сопоставляют записи аудита. Изменять квитанцию допустимо только после подтверждения фактического бизнес-исхода и по согласованной эксплуатационной процедуре. Удаление или переназначение квитанции на основании возраста либо совпадения username не выполняется.

При переходе с версии без совместимого протокола квитанций используют режим обслуживания с отключённым Scheduler (`hgsdlc.scheduler.enabled=false`). Останавливают все старые API и дожидаются завершения обработчиков, применяют additive migration `155-idempotency-actor-user-id.sql`, обновляют все API на совместимую версию, затем включают Scheduler с полным набором действующих задач, включая `system-data-prune`. Перед переходом удаляют прежний allowlist `hgsdlc.scheduler.jobs` / `HGSDLC_SCHEDULER_JOBS` из deployment-конфигурации. Новая версия игнорирует этот параметр. Действующие расписания сохраняются, недостающие регистрируются через `ensureScheduled` и `reconcileWorkers`. Не запускают старые API с урезанным набором одновременно с новыми API с полным набором на одной БД: `db-scheduler` по умолчанию удаляет задачи, неразрешимые в течение 14 дней. Worker сохраняет существующие grants без DELETE для `idempotency_keys`.

Протокол P0 принят на code SHA `4288e4a0769022581e2d21f5953fb031bb514239`. Проверки PostgreSQL, процессного failover, retention, rolling compatibility и полной регрессии приведены в [журнале приёмки P0](../../superpowers/plans/2026-12-19-command-reliability/execution-journal.md).

## Локальные сессии

При локальном входе Identity возвращает случайный UUID-токен клиенту и хранит SHA-256 исходного значения в `sessions.token_hash` как 64 шестнадцатеричных символа в нижнем регистре. Аутентификация вычисляет хеш от UTF-8 входного bearer и выполняет индексированный поиск. В split Worker вычисляет такой же хеш и использует PostgreSQL-функцию `hgsdlc_worker_session_user(text)`, возвращающую UUID пользователя действующей сессии. Worker имеет ограниченный SELECT на `sessions.id` и `sessions.expires_at` для чатов ассистента, доступ к хешам и изменение сессий запрещены.

Перед обновлением схемы с токенами в открытом виде останавливают прежние API и Worker. Liquibase однократно удаляет прежние локальные сессии, меняет столбец и при наличии заменяет PostgreSQL-функцию с сохранением владельца и ACL. После миграции пользователи выполняют вход заново. Worker запускают после успешного обновления общей схемы. Контракты локального bearer, OIDC, паролей и API-ключей сохраняются.

## Эксплуатация

- API и Standalone выполняют Liquibase через `:database-schema`. Схему `audit` журнала действий ведёт отдельный changelog модуля `:modules:user-audit` (`db/changelog/audit/` в ресурсах этого модуля, не в `:database-schema`); его запускает `AuditStoreConfiguration`. Split Worker проверяет готовность схемы перед стартом. Контрольные суммы одной истории проверяются в JAR всех ролей.
- Worker применяет локальные DB-транзакции со своей PostgreSQL-ролью. [SQL grants](../../../deploy/k8s/worker-postgres.sql) ограничивают доступ к календарю, authoring, identity commands, отчётам, планированию и локальным DML. Обязательные row locks и fencing сохраняются.
- Перед обновлением до расширенного SSE отключите `run_events_enabled`. Примените миграцию через API, заново выдайте права Worker на `run_read_revisions.read_state_json` штатным скриптом и обновите все API, Worker и frontend. Включайте SSE после готовности всего комплекта. Если поток выключен, клиент повторно проверяет доступность примерно через 60 секунд.
- При обновлении разделённых ролей приостановить старые бизнес-таймеры, остановить прежних Worker, применить миграции через API, выдать новые grants и поднять новые Worker. После readiness включить Scheduler в Control Plane. Подробности перехода и отката зафиксированы в [плане Scheduling](../../superpowers/plans/2026-12-17-scheduler-module/plan.md).
- Для проверки используются `./gradlew test`, `./gradlew :verifyBackendModuleGraph`, `./gradlew :standalone:postgresMigrationTest`, проверка ролевых JAR и изолированный E2E runner. Результаты по этапам находятся в [журнале реализации композиции](../../superpowers/plans/2026-12-18-spring-runtime-composition/execution-journal.md).

### Параметры системных таймеров

Scheduler использует действующие первичные recurring-свойства и фиксированные начальные задержки. Worker читает `runtime.worker.heartbeat-interval` и `runtime.worker.queue-poll-interval` из общей БД с defaults 60 и 30 секунд. Устаревшие aliases удалены. Выбор кандидатов для автоматического полного удаления Run выполняет глобальное задание Control Plane `run-retention-purge`. Worker раз в 120 секунд опрашивает собственную очередь `workspace-cleanup-queue` для физического удаления каталогов.

Единое задание `system-data-prune` выполняет четыре операции очистки, принадлежащие соответствующим модулям. Оно фиксирует общее время БД, удаляет истёкшие сессии по 1000, метрики старше `runtime.server_metric_retention_days` по 5000, завершённые квитанции старше 24 часов по 1000 и завершённые продвинутые записи истории Scheduler старше `runtime.scheduler_history_retention_days` по 1000. Метрики и история используют собственные настройки хранения с defaults по 7 дней. Каждая порция фиксируется в отдельной fenced-транзакции. При сбое одной операции остальные продолжаются при действующем lease. В журнале сохраняется результат с числом удалённых строк и ошибочных операций. До очистки Scheduler сверяет маркеры advancement. Worker не выполняет глобальное задание очистки.

Liquibase выводит из эксплуатации только прежние расписания `worker-metric-prune`, `idempotency-prune` и `scheduler-history-prune`. Их незавершённые invocation переводятся в `DEFERRED` с кодом `JOB_RETIRED`, терминальные записи получают отсутствующие маркеры advancement. История сохраняет прежние имена и доступна до удаления по действующему сроку хранения. Свойство `hgsdlc.scheduler.history-prune-interval` и переменная `HGSDLC_SCHEDULER_HISTORY_PRUNE_INTERVAL` больше не читаются.

Задача `assistant-chat-expiry` удаляет переписку, снимки запросов и состояние агента по истечении `runtime.assistant_chat_retention_days` (по умолчанию 30 дней). Для активного чата срок отсчитывается от последнего обновления, для закрытого — от момента закрытия. Выход пользователя из системы сохраняет переписку. Политики хранения меняются в разделе «Обслуживание данных».
