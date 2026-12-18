# Контракты изолированных ролей на исходной ревизии `94c6fe0be`

Характеризация относится к отдельным classpaths `:control-plane:test` и `:worker:test`. Production-конфигурации исходной ревизии сохранены.

Предварительный запуск `compositionBaselineTest` на изолированных временных test classes и исходном role runtimeClasspath с PostgreSQL Docker прошёл без пропусков. Результаты из JUnit XML от 2026-12-19:

| Suite | Tests | Failures / errors | Skips | Длительность |
|---|---:|---:|---:|---:|
| `ApiModuleContextTest` | 2 | 0 / 0 | 0 | 14,317 с |
| `WorkerAssistantRoleContextTest` | 2 | 0 / 0 | 0 | 8,166 с |
| `WorkerRolePostgresTest` | 1 | 0 / 0 | 0 | 3,110 с |
| `WorkerModuleContextTest` | 11 | 0 / 0 | 0 | 0,043 с |
| Всего | 16 | 0 / 0 | 0 | 25,636 с |

Отчёты находятся в `backend/{control-plane,worker}/build/test-results/compositionBaselineTest`. В XML зафиксированы runtime inventories для пяти режимов: API PostgreSQL Scheduler enabled/disabled, Worker PostgreSQL enabled и Worker H2 enabled/disabled. Фактически подтверждены отличающиеся ответы на observability endpoint CP (404, без protocol version) и Worker (200 для действующей identity/token, 503 для устаревшей incarnation с protocol version 1, 401 для неизвестного token), а также обе локальные security chains в Worker H2. Полный suite и последний набор assertions из шага 1 проверяются командой из журнала реализации.

## Ролевые проверки и состав инфраструктуры

| Компонент | Control Plane / PostgreSQL | Worker / PostgreSQL (полный root с существующим process fixture) | Worker / H2 (контекстный fixture) |
|---|---|---|---|
| Entry point | `ApiApplication.main` через `SpringApplication.from`, default `api`; вторая загрузка с ` API ` | `WorkerApplication.main` через `SpringApplication.from`, default `worker` | `SpringApplicationBuilder(WorkerApplication.class)`, явная роль `worker` |
| `RuntimeStartupAdmission` | Один bean, ready после runners | Один bean, ready после runners | Один bean, ready после runners |
| `WorkerRegistrationSession`, `WorkerRuntimeLifecycle` | Классы физической регистрации/receiver отсутствуют на API classpath | По одной регистрации, состояние READY с acknowledged revision | По одной регистрации с проверенным mock workspace и восстановлением |
| `SchedulerEngine` | Один running engine при enabled, отсутствует при disabled | Класс отсутствует на Worker classpath | Класс отсутствует на Worker classpath |
| `WorkerSchedulerReceiver` | Класс отсутствует на API classpath | Один при enabled | Один при enabled, отсутствует при disabled |
| `ScheduledJobHandler` | Восемь глобальных имён при enabled, отсутствуют при disabled | Пять адресных имён при enabled | Пять адресных имён при enabled, отсутствуют при disabled |
| `JobRegistry` | Пустой | Семь локальных фоновых операций | Одинаковые семь операций при enabled/disabled |
| `ScheduledTaskHolder` | Без Spring `@Scheduled` задач | Локальные таймеры через `JobRegistry` | Локальные таймеры через `JobRegistry` |
| `RunEventPublisher`, `AssistantEventPublisher` | По одному, transactional PG writer | По одному, transactional PG writer | По одному, локальный writer fixture |
| `RunEventFeed`, `AssistantNotificationFeed`, `PostgresNotificationReceiver` | По одному при enabled/disabled | Event Stream artifact отсутствует на classpath | Event Stream artifact отсутствует на classpath |

Глобальные jobs API при включённом Scheduler: `RUN_SCHEDULE_DISPATCH`, `CATALOG_PR_QUEUE`, `ASSISTANT_CHAT_EXPIRY`, `WORKER_METRIC_PRUNE`, `BENCHMARK_REPORT`, `NOTIFICATION_DELIVERY`, `SCHEDULER_WORKER_SYNC`, `SCHEDULER_HISTORY_PRUNE`. Регистрация из `ApiSchedulerDomainConfiguration` и `SchedulerRuntimeConfiguration`.

Адресные jobs Worker при включённом Scheduler: `PR_QUEUE`, `BENCHMARK_DISPATCH`, `BENCHMARK_EVIDENCE`, `BENCHMARK_JUDGE`, `WORKER_EXTERNAL_GATE_POLL` из `WorkerSchedulerConfiguration`. Локальные jobs из `WorkerSystemJobs` и `WorkerRuntimeTimersConfiguration` работают в обоих режимах: `workspace-cleanup-queue`, `server-metric-sample`, `worker-heartbeat`, `worker-run-queue`, `acp-process-sweep`, `acp-deferred-cleanup`, `assistant-acp-session-sweep`.

Обе роли импортируют `SchedulerReceiverConfiguration` через `RuntimeCompositionConfiguration`. `SchedulerInvocationExecutor` и journal присутствуют в предусмотренных контекстах при enabled. Адресный `WorkerSchedulerReceiver` доступен только на Worker classpath. Writer publication формируется в `RunEventPublicationConfiguration` и `AssistantConversationConfiguration`. PostgreSQL выбирает transactional `PostgresTransactionalNotifications` через `EventPublicationTopology`; изолированный H2 Worker не содержит subscriber transport. Состав и условия Standalone фиксируются отдельным тестом.

## HTTP и безопасность

| Сценарий | Фактический контракт исходной конфигурации, закреплённый assertion |
|---|---|
| `GET /internal/worker/observability/disk` в настоящем Control Plane с действующей сессией, Worker protocol v1 и заголовками идентичности | HTTP 404, JSON `status=error`, `error.code=not_found`, `error.message` содержит путь отсутствующего ресурса, без response `X-HGSDLC-Worker-Protocol-Version`. `WorkerObservabilityController` отсутствует в API artifact. `GlobalExceptionHandler#handleNoResourceFound` формирует ошибку; `WorkerHttpProtocolConfiguration` выставляет version header только для настоящего controller/functional handler. |
| Тот же endpoint в Worker с ограниченными PostgreSQL grants, действующей opaque session и актуальной incarnation | HTTP 200, protocol version `1`, идентичность в `WorkerObservation<DiskSpaceInfo>` совпадает с зарегистрированным owner. `TokenAuthFilter` при `operator-recovery-enabled=true` использует `WorkerSessionQuery`, а та вызывает `public.hgsdlc_worker_session_user`. |
| Тот же endpoint Worker с действующей сессией, чужой incarnation | HTTP 503, protocol version `1`, `error.code=run_worker_unavailable`, owner fence в `WorkerObservabilityProbe`. |
| Тот же endpoint Worker с неизвестной opaque session | HTTP 401, `error.code=unauthorized`, без Worker version header, так как security применяется до MVC interceptor. |
| Worker wake/control с выключенными optional flags, вызов без bearer | Обычная security chain, HTTP 401. Drain RouterFunction отсутствует. |
| Worker c local wake и local control одновременно, loopback, `server.forward-headers-strategy=none` | Обе отдельные security chains присутствуют. Wake v1 с чужой incarnation возвращает HTTP 409 и protocol version `1` даже без bearer. Drain с неподдерживаемой версией возвращает HTTP 400, `UNSUPPORTED_WORKER_PROTOCOL_VERSION`, protocol version `1` до физического вызова drain. |
| Control Plane при включённых local wake/control/operator recovery flags | Отсутствуют `localWorkerWakeSecurity`, `workerDrainSecurity`, `schedulerPrivateSecurity` и внутренние Worker controllers. Публичный auth/visibility остаётся активным. |
| Main с несовместимой/неизвестной ролью | Отказ через `RoleApplication`/`ApplicationRole` до refresh. Изолированные role tests проверяют исключения без подключения БД; положительные запускают настоящие mains. |

Исторический `ApiRoleHttpTest#observabilityRespondsWithUnavailableWhenTheApiIsAddressedAsAnOwner` запускает `HgdSdlcApplication` с назначенной ролью API и регистрирует scanner-based endpoint, ожидая 503. В настоящем API артефакте этот маршрут отсутствует. На шаге 2 сценарий переводится на `ApiApplication`; ожидаемый 404 без Worker protocol header согласуется с исходным поведением API артефакта. Проверка 503 и заголовка остаётся в настоящем Worker context.

`WorkerDrainConfigurationTest` и `WorkerWakeEndpointTest` продолжают проверять детали loopback/forwarded headers и вызовы dispatcher/lifecycle. Полный PostgreSQL Worker дополнительно проверяет правильный доступ к session authentication без grants на чтение токенов. Нативный predecessor fence, внешний трафик реальных pod interfaces и совместная проверка private Scheduler HTTP на всех deployed топологиях остаются применимыми integration/native проверками, включая шаг 10.

## Execution settings bindings

| Контракт | Исходный Control Plane | Исходный Worker | Цель шага 3 |
|---|---|---|---|
| `ExecutionSettingsRevisions` / `ExecutionSettingsSnapshotReader` | Bean отсутствует | `WorkerModuleConfiguration.executionSettingsRevisions` из `WorkerSettingQueries`, `AcpCapacityLimits.fromSettings` | Единый Worker/Standalone snapshot; API по фактическим потребителям |
| `AcpProcessSettings` | `SettingsService`; потребители физического исполнения отсутствуют | Именованный bean `acpProcessSettings` из `WorkerSettingQueries`, `WorkerExecutionSettings`, `AgentWorkspaceSettings` | Физический binding общий Worker/Standalone |
| `AiNodeExecutionSettings` | `SettingsService`; `AiNodeExecutionService` отсутствует | `aiNodeExecutionSettings` через `AcpProcessSettings`, `AgentWorkspaceSettings`, используется `AiNodeExecutionService` | Физический binding общий Worker/Standalone |
| `RunGitIdentitySettings` | `SettingsService`; потребитель `GateCommitIdentityResolver` из `ApiGateCommandConfiguration` | `runGitIdentitySettings`, `WorkerSettingQueries` и `SettingsNormalizer`; потребители `GateCommitIdentityResolver`, `CheckpointService`, `RunBranchSyncService`, `FailureSnapshotGitService`, `GateApproveCommitService` | Одинаковая техническая identity во всех требуемых ролях |
| `WorkspaceRootProvider` | `SettingsService` читает settings, API composition физический `RunRepositoryWorkspaceService` не регистрирует | `workspaceRootProvider` читает `WorkerRegistrationSession.workspaceRoot()`; потребители `RunWorkspacePaths`, `RunRepositoryWorkspaceService`, разрешение fallback в `RunWorkspaceRoot` | Физический binding следует регистрации owner с прежними required path/fencing checks |

В `WorkerAssistantRoleContextTest` запись `runtime.workspace_root` в H2 явно отличается от зарегистрированного корня, затем проверяется значение `WorkspaceRootProvider`. Проверка текущих CP bindings в `ApiModuleContextTest` характеризует исходный `SettingsService`, её обновление требуется в том же срезе шага 3, в котором изменится этот явно согласованный контракт. Сквозной сценарий с сохранённым Run path и проверка revision/snapshot errors проводятся в соответствующих Standalone/Worker settings suites.

## Воспроизводимый инвентарь

При запуске тестов с `HGSDLC_TEST_COMPOSITION_INVENTORY=true` изолированные контексты выводят в JUnit XML строки `COMPOSITION <mode> BEANS` и `COMPOSITION <mode> ROUTES` в JSON. Используются `BeansEndpoint` (типы, aliases, ресурсы, scope, зависимости bean) и `DispatcherServletsMappingDescriptionProvider` (method/path predicates, MVC и functional route handlers). Выгрузка не регистрирует дополнительные HTTP endpoints и не выводит значения bean, конфигурационные параметры, токены или содержимое Run. Технические beans Boot присутствуют в исходной выгрузке для диагностики; при сравнении фиксируются обязательные application-компоненты.

Целевые тесты: `ApiModuleContextTest`, `ApiRolePostgresTest`, `WorkerAssistantRoleContextTest`, `WorkerRolePostgresTest`, `WorkerModuleContextTest`; затем suites обоих ролевых модулей. `ApiModuleContextTest` и `WorkerRolePostgresTest` требуют доступного Docker/PostgreSQL. Worker H2 с process fixture не подменяет PostgreSQL с grants и нативный Worker с supervisor.
