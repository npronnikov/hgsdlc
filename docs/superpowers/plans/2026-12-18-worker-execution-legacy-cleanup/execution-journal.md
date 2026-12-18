# Журнал реализации очистки режимов исполнения

План — [plan.md](plan.md). Исходная ревизия `3ff8daebb`, ветка `feature/81-cluster-configuration`.

## Состояние этапов

| Шаг | Статус | Коммит |
|---|---|---|
| 1. Исходное покрытие и инвентаризация | Завершён локально, native Linux gate ожидается в итоговой приёмке | `8fec3c641` |
| 2. Общие fixtures | Завершён | `672f5431f` |
| 3. FOUNDATION и частичные схемы | В работе | — |
| 4. Run, workspace, External Gate | Ожидается | — |
| 5. Assistant, Benchmark, Scheduler и общие функции | Ожидается | — |
| 6. Единый runtime тестов | Ожидается | — |
| 7. Production business logic | Ожидается | — |
| 8. Spring composition и архитектура | Ожидается | — |
| 9. Итоговая регрессия | Ожидается | — |

## Шаг 1 — Исходное покрытие

### Условия и проверка

18.12.2026, macOS 15 (Darwin 24.4.0, arm64), Temurin Java 21.0.10. Docker socket недоступен из обычного sandbox, поэтому исходный прогон запущен с разрешённым доступом к Docker и Gradle. Перед прогоном исходный код соответствует `3ff8daebb`. В рабочей копии уже присутствовали согласованный план, изменения исходного плана оптимизации и исправления CI.

Команда исходного прогона (из `backend/`):

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest --rerun-tasks
```

Результаты и skips зафиксированы ниже. Исходный профиль использует общую H2 `hgsdlc_test`, а тесты V2, включая отдельные PostgreSQL Testcontainers, имеют собственные настройки подключения. Общая H2 и глобальный кэш сессий относятся к проблемам, предусмотренным шагом 2. Native Linux проверки требуют отдельного runner.

### Прямые и косвенные потребители

- [Production-потребители и точки выбора режима](production-inventory.md).
- 36 тестовых реализаций с прямой зависимостью от enum перечислены в шаге 1 плана. Дополнительные альтернативные исполнители `NodeExecutorPort`, `AiNodeExecutor`, `CommandNodeExecutor`, `TerminalNodeExecutor`, `HumanApprovalNodeExecutor`, `HumanInputNodeExecutor`, `ExternalGateTxService` обслуживают тот же исторический runtime. Удаление выполняется после переноса необходимого покрытия.
- Поиск выполнен по enum, marker, профилям и историческим портам, включая Java-аннотации, прямые конструкторы, Spring context builders, параметры дочерних JVM, mocks и цепочки наследования тестов. Реестр по тестовым методам дополнен результатами исходного прогона.
- `application-test.yml` переключает schema через `!test-v2`: `test-legacy-runtime-schema.yaml` включает `test-legacy-schema.yaml`. Оба marker находятся в `control-plane/src/test/resources` и `standalone/src/test/resources`.
- Полные runtime contexts с сокращённой схемой: `ApiCatalogClusterPostgresTest`, `OwnedLinuxWorkerFencePostgresTest`, `WorkerSettingsPostgresTest`, `OwnedRunCreationPostgresTest`, `OwnedRunStopPostgresTest`, `RunCreationPostgresTest`. `OwnedRunQueuePostgresTest` применяет сокращённую схему напрямую для repository fixture. `test-worker-model-catalog-schema.yaml` не имеет найденного Java-потребителя, включает сокращённую схему и SQL. `test-worker-preserved-history-schema.yaml` используется `ClusterConfigurationMigrationPostgresTest` для preview-схемы. `test-legacy-schema.yaml` также используется целевыми migration tests.
- Поиск обнаружил `ExternalGateContextSmokeTest` и `LocalSeedProfileIntegrationTest`, задающие старый changelog самостоятельно. Их следует включить в этапы 3–5.
- `WorkerRegistryRepositoryImpl` в прямых конструкторах без `Environment` включает legacy leadership (`true`). Это распространяется на действующие repository tests и требует ревизии вместе с шагом 5. `RunWorkerQueueRepositoryImpl`, `WorkerGateConversationClient`, `GateAskService`, `AssistantAcpSessionStore`, `OwnedBenchmark*` и остальные consumers флагов также требуют проверки прямых конструкторов/конфигурации.

### Scheduler — перенос регистраций

Требования — [Control Plane и Execution Plane](../../../spec/architecture/control-plane-execution-plane.md), [план Scheduler](../2026-12-17-scheduler-module/plan.md), [Run Schedule](../../../spec/execution/run_schedule/spec.md).

| Прежняя регистрация | Действующий обработчик | Проверка |
|---|---|---|
| `SystemJobConfiguration` / `assistant-chat-expiry` | `ApiSchedulerDomainConfiguration#scheduledChatExpiry` / `AssistantChats#sweepExpiredConversations` | Scheduler context, Assistant cleanup |
| `WorkerSystemJobs` / `run-schedule-dispatch` | `ApiSchedulerDomainConfiguration#scheduledRunDispatch` / `RunScheduleDispatchJob#dispatchScheduled` | `RunScheduleSchedulerPostgresTest`, receipt и overlap |
| `WorkerSystemJobs` / `pr-queue` | `WorkerSchedulerConfiguration` / `RunPrStateService#pollAwaitingMergeRuns` | `WorkerSplitOwnerHttpPostgresTest#privateSchedulerTransportAcceptsOnePrScanOnTheRealWorkerRole` |
| `ApiCatalogConfiguration` / `catalog-pr-queue` | `ApiSchedulerDomainConfiguration#scheduledCatalogPr` | Catalog publication lease и Scheduler handler |
| `WorkerSystemJobs` / `benchmark-dispatch` | `WorkerSchedulerConfiguration` / `OwnedBenchmarkDispatcher#tick` и `OwnedBenchmarkGateDispatch#tick` | `WorkerBenchmarkPostgresTest` |
| `WorkerSystemJobs` / `benchmark-evidence` | `WorkerSchedulerConfiguration` / `OwnedBenchmarkEvidenceService#collectPending` | Benchmark evidence и recovery |
| `WorkerSystemJobs` / `benchmark-judge` | `WorkerSchedulerConfiguration` / `OwnedBenchmarkJudge#tick` | Benchmark retry и fence |
| `WorkerBenchmarkReportTimer` / `benchmark-judge` (публикация отчёта) | `ApiSchedulerDomainConfiguration#scheduledBenchmarkReport` / `BenchmarkReportPublication#publishFenced` | Benchmark report, Scheduler lease |
| `WorkerRuntimeTimersConfiguration#externalGatePollTimer` | `WorkerSchedulerConfiguration` / `OwnedExternalGatePolling#pollScheduled` | External Gate journal, receiver |
| `WorkerMetricSamplingConfiguration` / `worker-metric-prune` | `ApiSchedulerDomainConfiguration#scheduledMetricPrune` | Worker observability и restricted grants |
| `WorkerRuntimeSchedule` / `worker-heartbeat`, `worker-run-queue` | Локальные задачи `WorkerRuntimeSchedule#createTasks`, включая settings refresh, Stop и discovery | Worker readiness, owner admission, wake и polling |
| `WorkerSystemJobs` / `acp-process-sweep`, `acp-deferred-cleanup`, `assistant-acp-session-sweep` | Современные локальные регистрации с теми же физическими обработчиками | ACP sweep и Stop |
| `workspace-cleanup-queue`, `server-metric-sample` | Локальные Worker cleanup и sampling | Owner cleanup, observability |

Миграция тестов лидерства и регистраций происходит на шаге 5 (`WorkerRuntimeH2PersistenceTest`, `WorkerRegistryPostgresTest`, `RunScheduleLeadershipPostgresTest`, `WorkerBenchmarkReportConfigurationTest`, `WorkerBenchmarkReportPostgresTest`, `WorkerSystemJobsTest`, `WorkerObservabilityPostgresTest`, `OwnedStandaloneRuntimePostgresTest`, `WorkerRolePostgresTest`). На шаге 8 удаляются ставшие ненужными legacy conditions, registration helpers, свойства и grants-зависимые DML. `RunScheduleDispatchJob#dispatchScheduled` и `RuntimeStartupAdmission` сохраняются. `schedule_leader` в актуальной схеме остаётся полем со значением `false`.

Режим enabled покрыт `SchedulerStandaloneTransportContextTest`, `RunScheduleSchedulerPostgresTest`, `WorkerSplitOwnerHttpPostgresTest#privateSchedulerTransportAcceptsOnePrScanOnTheRealWorkerRole` и `#restrictedWorkerRunsGateResumeAndStopWithoutAdministrativeWritePrivileges`. В исходном `application-test.yml` disabled включает legacy timers. Проверка disabled без исторических регистраций и с работающими локальными таймерами предусмотрена шагами 2, 5 и 8. Дополнительная конфигурация `bench.scheduler.legacy-timers` также присутствует в тестовом YAML, её актуальных consumers пока не обнаружено.

### Приёмочная матрица — сопоставление

| Конфигурация | Исходные тесты и защищаемое поведение | Требуется дополнить |
|---|---|---|
| Standalone H2 | `ApiSmokeTest` — health/auth/version; `WorkerRuntimeH2PersistenceTest` — registration, owner fencing, UTC и receipt; `WorkerSchemaBootstrapTest` — schema admission и миграция | Шаг 2 — focused HTTP V2 fixture с настоящим Run/ACP/command/Gate/continuation/Stop, REST/SSE и локальным owner. |
| Standalone PostgreSQL | `OwnedStandaloneRuntimePostgresTest#publicLaunchAndStopUseTheEmbeddedOwnerAndManagedProcess` — единственный worker_solo, settings, process tickets и Stop; `ClusterConfigurationMigrationPostgresTest#normalBootClearsMasterHistoryAndPreservesNewRunsOnRestart` и `#normalBootPreparesFreshDatabaseAndProtectsRunsCreatedAfterCutover` — однократный cutover, чистый старт и сохранность новых данных | macOS Docker replay в финальном прогоне. |
| Split PostgreSQL | `ApiRolePostgresTest`, `WorkerRolePostgresTest` — самостоятельные роли; `WorkerSplitOwnerHttpPostgresTest#restrictedWorkerRunsGateResumeAndStopWithoutAdministrativeWritePrivileges` — restricted DML, callback/receipt и Stop, `#apiWakesNetworkWorkerForLaunchAndStopWithoutPolling` — wake, `#privateSchedulerTransportAcceptsOnePrScanOnTheRealWorkerRole` — fenced delivery; `RunScheduleSchedulerPostgresTest`, `OwnedExternalGateCallbackPostgresTest`, `WorkerBenchmarkPostgresTest`, `WorkerOwnerIoPostgresTest` — актуальные домены и owner I/O | Добавлен `#workerCompletesAnAcceptedRunAfterControlPlaneStops` — HTTP launch, блокирование команды до полного закрытия API context, завершение в Worker, committed `COMPLETED` и ровно одна execution attempt. |
| Cluster 2×2 PostgreSQL | `WorkerSplitOwnerHttpPostgresTest#authenticatedApiRoutesToTwoOwnersAndRejectsRevokedAndUnavailableAccess` — две API/два Worker, авторизация, fencing, owner I/O; `#apiAndWorkerReplacementPreserveCreatedRunAndOpenGate` — замена и сохранение CREATED/WAITING_GATE; `PostgresNotificationReceiverTest#bothApiReplicasReceiveOnlyCommittedSignalsAndRecoverAfterListenerTermination` — транзакционные события реплик; `SchedulerJournalPostgresTest`, `SchedulerRecoveryPostgresTest` — journal и recovery; `OwnedExternalGateCallbackPostgresTest#replacementAppliesTheAcceptedCallbackExactlyOnceAfterItsDeadline` — exactly once callback | Сценарии concurrent admission, SSE и Scheduler на едином изолированном стенде 2×2 с кандидатной ревизией предстоит подтвердить фактической приёмкой. |
| Native Linux | `OwnedLinuxSupervisorStopPostgresTest#publicStopReapsTheDetachedTreeAndWaitsForAnAdmittedJavaWriter`, `#acpInitializesAndStopsThroughTheLinuxSupervisor`, `#publicStopReapsSameRunAcpShellAndGitAndLeavesNeighborWriting`, `#operatorShutdownReapsTheDetachedTreeAndRetiresTheEmbeddedWorker`; `OwnedLinuxWorkerFencePostgresTest#replacementRemainsStartingUntilAnOperatorConfirmsTheExactPredecessor` | Два раздельных disposable native Linux PostgreSQL suite по уже согласованному CI. |

### Реестр сценариев

[Реестр тестовых методов (TSV)](test-scenario-registry.tsv) содержит исходный метод, путь/строку, защищаемый контракт, источник требования, назначение актуальной проверки, решение и поля для исходного и целевого результата. Сбор исходных методов выполнен через Java Compiler Tree API (включая nested test classes, `@ParameterizedTest`, `@RepeatedTest` и inherited suites). Первичная консервативная классификация охватывает 1 959 строк, в том числе 1 347 к переносу, 594 к сохранению, 18 кандидатов на удаление по снятому контракту. Ссылка на целевую suite в строках «Перенести» задаёт место переноса; эквивалентность установится при сверке конкретных assertions и исполнении целевого теста на соответствующем шаге. Дубликаты пока не удаляются, поскольку для решения «Объединить» нужно подтвердить конкретный актуальный метод и assertions.

### Обнаруженные расхождения с исходной ревизией

- `RunStatusClassificationTest#runStatusGroupsAreNotRedefinedOutsideRunStatus`: source-root `api/src/main/java/ru/hgd/sdlc` остался после переименования модуля в `control-plane`. Исходный прогон зафиксировал `NoSuchFileException` на строке 91. `AssistantStreamHandlerTest#thrownAcpCodesFromSources` также сканирует старый root и пропускает отсутствующий каталог. Минимальное решение — поправить source-root на `control-plane` у обеих проверок, сохранив assertions.
- `WorkerSplitOwnerHttpPostgresTest#restrictedWorkerRunsGateResumeAndStopWithoutAdministrativeWritePrivileges`: исходный прогон зафиксировал `AssertionFailedError` в ожидании `WAITING_GATE` после запуска Run (строка 288). Причина уточняется по XML и целевому воспроизведению.

### Фактический результат исходного прогона

Первый запуск завершился `BUILD FAILED` за 12m 51s на `:standalone:test`. Gradle остановил дальнейшие задачи. Первичные Standalone XML сохранены до целевого повтора. Для оставшихся модулей, графа и миграций выполнен отдельный прогон без Standalone test task (исходные production sources и тестовые классы миграций те же):

```bash
./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest -x :standalone:test --rerun-tasks --continue
```

Второй запуск — `BUILD SUCCESSFUL` за 2m 48s, 168 задач выполнены. Все migration tests — 21/21, без skips. `verifyBackendModuleGraph` — выполнен. Всего по 20 test tasks, включая `:standalone:postgresMigrationTest`, результаты представлены в [таблице по JUnit suites](baseline-suite-results.tsv). NO-SOURCE tasks учитываются отдельно ниже.

| Gradle task | Suites | Методы | Параметризованные/repeated вызовы | XML | Успешно | Failures | Skips |
|---|---:|---:|---:|---:|---:|---:|---:|
| `:control-plane:test` | 10 | 32 | 9 | 38 | 38 | 0 | 0 |
| `:event-stream:test` | 6 | 13 | 0 | 13 | 13 | 0 | 0 |
| `:modules:analytics:observability:test` | 1 | 15 | 0 | 15 | 15 | 0 | 0 |
| `:modules:analytics:test` | 5 | 21 | 5 | 24 | 24 | 0 | 0 |
| `:modules:assistant:test` | 3 | 45 | 0 | 45 | 45 | 0 | 0 |
| `:modules:catalog:test` | 1 | 2 | 0 | 2 | 2 | 0 | 0 |
| `:modules:evaluation:test` | 1 | 1 | 0 | 1 | 1 | 0 | 0 |
| `:modules:identity:test` | 7 | 36 | 16 | 51 | 51 | 0 | 0 |
| `:modules:integrations:test` | 1 | 2 | 0 | 2 | 2 | 0 | 0 |
| `:modules:notifications:test` | 3 | 14 | 28 | 40 | 40 | 0 | 0 |
| `:modules:orchestration:execution:test` | 11 | 41 | 0 | 41 | 41 | 0 | 0 |
| `:modules:orchestration:test` | 12 | 26 | 7 | 31 | 31 | 0 | 0 |
| `:modules:projects:test` | 3 | 7 | 0 | 7 | 7 | 0 | 0 |
| `:modules:runtime-settings:test` | 1 | 2 | 0 | 2 | 2 | 0 | 0 |
| `:modules:scheduling:test` | 5 | 31 | 0 | 31 | 31 | 0 | 0 |
| `:runtime-composition:test` | 7 | 38 | 0 | 38 | 38 | 0 | 0 |
| `:shared-kernel:test` | 4 | 12 | 0 | 12 | 12 | 0 | 0 |
| `:standalone:postgresMigrationTest` | 4 | 21 | 0 | 21 | 21 | 0 | 0 |
| `:standalone:test` | 429 | 3206 | 880 | 3855 | 3830 | 2 | 23 |
| `:worker:test` | 37 | 160 | 13 | 168 | 168 | 0 | 0 |
| **Всего** | **551** | **3725** | **958** | **4437** | **4412** | **2** | **23** |

JUnit XML сверены со свежими Gradle `results.bin` через `TestResultSerializer`. Число XML cases, failures и skips совпадает в каждой suite. Gradle console показал для Standalone 3854 tests / 22 skips; дополнительная XML/Gradle binary запись — disabled parameterized container `WorkerWorkspaceCleanupPostgresTest#eachExecutorAcknowledgesOnlyItsOwnFourKindsAndKeepsUnqueuedSibling(boolean)`. Параметры обозначены точными method descriptors и индексами вызовов из binary results (XML использует display names). Число методов — уникальные `class#method` по task; число параметризованных/repeated вызовов включает каждый запущенный индекс, а не только добавочные строки.

NO-SOURCE — `:database-schema`, `:modules:analytics-api`, `:modules:analytics-metrics`, `:modules:configuration`, `:modules:http-streaming`, `:modules:notifications-api`, `:modules:orchestration-api`, `:modules:catalog:authoring`, `:modules:evaluation:execution`, `:modules:evaluation:workflow`, `:modules:scheduling:receiver`.

Причины skips (все у Standalone; Docker tests с доступом на macOS запустились):

| Suite | Число XML skips | Причина |
|---|---:|---|
| `LinuxSubreaperProcessLauncherTest` | 1 | Linux native |
| `WorkerWorkspaceCleanupPostgresTest` | 1 | `@EnabledOnOs(OS.LINUX)` parameterized container |
| `OwnedLinuxSupervisorStopPostgresTest` | 4 | Linux native |
| `OwnedLinuxWorkerFencePostgresTest` | 1 | Linux native |
| `LinuxCgroupProcessGroupsTest` | 1 | Linux native |
| `WorkerWorkspaceCleanupExecutorTest` | 6 | Linux native |
| `WorkerPartialRetentionPostgresTest` | 6 | Linux native |
| `GitVersePrLifecycleLiveTest` | 2 | Внешний GitVerse live fixture требует `GITVERSE_E2E_TOKEN` |
| `AcpRealQwenCompletionTest` | 1 | Реальный Qwen repro требует `HGSDLC_QWEN_REPRO_SOURCE` |

Отказ split test совпал с паузой системного времени/исполнения: `HikariPool-30`, `HikariPool-31` и другие pools сообщили `Thread starvation or clock leap detected` с delta 3m4s между 12:36 и 12:38. Продолжительность проблемного метода 158 с при ожидании Gate 15 с. Ожидался `WAITING_GATE`, фактический статус `CREATED`. Классификация пока — подозрение на environment/timing. Исходная ошибка остаётся в журнале; целевой повтор полного класса проверяет, воспроизводится ли она при стабильном времени. На время повтора `caffeinate -i` предотвращает idle sleep.

Зафиксировано также, что прежние кэшированные PG Spring contexts продолжают фоновые задачи после завершения Testcontainers (`SQLState=08001`, `Connection refused`). Контекстный lifecycle и cleanup относятся к шагу 2. Исходные compiler warnings (unknown enum constant `When.MAYBE`, deprecated/unchecked operations) фиксируются как существующие, а новые предупреждения не допускаются итоговой приёмкой.

После сверки с фактически исполненными методами реестр развёрнут по индексам параметризованных сценариев. Исходные 2 282 строки — 1 619 к переносу, 642 к сохранению, 21 к удалению (с учётом отдельных параметризаций). Все 1 959 исходных method descriptors сопоставлены с результатами. Дополнительно внесены три транзитивных Scheduler methods (`RunScheduleDispatchJobLoggingTest`, `RuntimeStartupAdmissionTest`) и новая проверка приёмочной матрицы: итоговый реестр шага 1 содержит 2 286 строк (1 622 перенос, 643 сохранение, 21 удаление).

### Целевые проверки и исправления исходной ревизии

- Исправлены source roots `RunStatusClassificationTest` и ACP error-code scan `AssistantStreamHandlerTest` (включая `runtime-composition` и вложенные domain modules). Условия assertions сохранены. `./gradlew :standalone:test --rerun --tests '*.RunStatusClassificationTest' --tests '*.AssistantStreamHandlerTest' --tests '*.WorkerSplitOwnerHttpPostgresTest'` — 37 XML cases, из них 36 успешно. Обе source-root suites прошли (2 и 24 теста соответственно). Исходный split failure на этом повторе также не воспроизвёлся.
- Добавлен `WorkerSplitOwnerHttpPostgresTest#workerCompletesAnAcceptedRunAfterControlPlaneStops` с использованием существующего API/Worker fixture, HTTP launch, управляемого настоящего shell command и независимого JDBC-чтения после остановки API. Первый прогон подтвердил выполнение assertions, но Spring test listener отказался публиковать событие в закрытый вручную cached context. Исправлен lifecycle через `TestContextManager.markApplicationContextDirty` (удаление и закрытие API context из Spring cache до продолжения команды). Повтор `./gradlew :standalone:test --rerun --tests '*.WorkerSplitOwnerHttpPostgresTest'` — `BUILD SUCCESSFUL`, 1m 50s, 11/11, 0 skips, 0 failures. `#restrictedWorkerRunsGateResumeAndStopWithoutAdministrativeWritePrivileges` прошёл за 7.934 с. Исходный отказ классифицируется как прерывание/задержка исполнения окружения, подтверждённая Hikari и двумя зелёными повторами; первоначальный результат остаётся в baseline. Новый метод прошёл за 5.076 с.

### PostgreSQL CI gate и подготовка commit

На macOS выполнен обновлённый набор PostgreSQL gate (Java 21, Docker):

```bash
./gradlew :standalone:postgresMigrationTest --rerun \
  :standalone:test --rerun --tests '*.WorkerSplitOwnerHttpPostgresTest' \
  --tests '*.OwnedExternalGateCallbackPostgresTest' --tests '*.RunScheduleSchedulerPostgresTest' \
  :control-plane:test --rerun --tests '*.ApiRolePostgresTest' \
  :worker:test --rerun --tests '*.WorkerRolePostgresTest' \
  :modules:scheduling:test --rerun --tests '*.SchedulerJournalPostgresTest' \
  --tests '*.SchedulerRecoveryPostgresTest' \
  :event-stream:test --rerun --tests '*.PostgresNotificationReceiverTest'
```

`BUILD SUCCESSFUL` за 3m 20s, 6 tasks выполнены. Затем выполнен непосредственно Python XML gate из `.gitverse/workflows/ci.yml` (из `backend/`), с результатом `PostgreSQL gate: 79 tests, 0 skipped`. Дополнительно сверены failures/errors в каждом отчёте — 0. Состав 79: 21 миграционный, 39 Standalone, 1 Control Plane, 1 Worker, 16 Scheduler, 1 Event Stream. Добавленный split сценарий входит в этот результат. YAML CI разобран, shell blocks обоих gates прошли `bash -n`. Это локальное подтверждение списка и XML gate. Фактический CI на Linux runner, включая predecessor fence, остаётся обязательной приёмкой шага 9.

Итог шага 1 — baseline с фактическими отказами и skips сохранён, прямой/косвенный инвентарь и реестр подготовлены, исходные ошибки рассмотрены, отсутствующий split сценарий добавлен и исполнен. Production изменения отсутствуют. Коммит охватывает согласованные изменения CI и плана, инвентарь и необходимые test corrections.

## Шаг 2 — Fixtures текущего runtime

Начат после `8fec3c641`.

- `test-v2` получает master Liquibase и `hgsdlc.scheduler.enabled=false`, `hgsdlc.scheduler.legacy-timers=false`; общая legacy H2 URL перенесена в исторический документ. H2 `StandaloneTestEnvironment` использует уникальные БД и volume на Spring context, применяет master, задаёт реальный интервал резервной локальной очереди, закрывает БД и filesystem после контекста. Контекст Worker для проверки композиции использует существующий физический resource stub из `CalendarWorkerFixture`.
- `RuntimeIntegrationTestBase` оставляет переходный reset для предыдущей схемы и отдельную FK-safe очистку текущей схемы (durable cleanup, callbacks, revisions, scheduler journal, outbox, sessions). Локальные активные Run проходят текущий Stop и ожидание release; metadata schema markers, Worker registration, internal settings и интервал локальной очереди сохраняются. Общий кэш токенов снят в пользу `loginFresh`. `configureRuntime` для действующего встроенного владельца использует его реальный workspace и ожидает applied revision. `wakeOwnedRun` вызывает существующий dispatcher после commit.
- `RuntimeIntegrationTestConfig` сохраняет физические ACP stubs и stub model probe; исторический `ControllableTaskExecutor` доступен только в переходных legacy contexts. V2 исполняет актуальный асинхронный tick.
- Обнаруженное расхождение шага 2 с составом исходных `ApiRoleContextTest`, `WorkerRoleContextTest`, `OwnedStandaloneRuntimePostgresTest` — эти проверки требовали старые scheduler registrations. Минимальное решение в рамках шага 2: сменить их ожидания на текущие role contexts, enabled Scheduler у API/Standalone и disabled у Worker; сохранить реальные assertions о локальных физических задачах и отсутствии недопустимых beans. Старый `RunScheduleLeadershipPostgresTest` и единственный его fixture `CalendarWorkerFixture` явно выбирают legacy timers до переноса на шаге 5.
- Добавлены `OwnedRuntimeH2IntegrationTest` (реальный HTTP launch, ACP stub, command, Gate/rework/approval, REST/SSE, Stop и reset) и `StandaloneTestEnvironmentIntegrationTest` (две изолированные H2 базы/сессии с одинаковыми пользователями и restart той же БД/volume, отдельный legacy/V2 сценарий).

Первый focused запуск `:standalone:test --rerun` с фильтрами `ApiSmokeTest`, `ApiRoleContextTest`, `WorkerRoleContextTest`, `WorkerRuntimeH2PersistenceTest`, `OwnedStandaloneRuntimePostgresTest`, `OwnedRuntimeH2IntegrationTest` — 18/19, 0 skips, 1 failure у нового H2 теста. Все пять существующих suites прошли. Actual SSE `204` при выключенном persisted feature flag (ожидался `200`); fixture адаптирована через существующий `SettingsCommands` и `RunStreamAccess.ENABLED_KEY`, как в E2E seed. На следующем запуске SSE вернул правильный `run.snapshot` с Run и `WAITING_GATE` uppercase (публичный Run REST использует lowercase). Новая проверка исправлена согласно действующему SSE contract, с разбором JSON и точными assertions. `StandaloneTestEnvironmentIntegrationTest` прошёл исходный сценарий изоляции и restart. Остальные части нового focused теста ещё проверяются.

После расширения `StandaloneTestEnvironment` исходный `WorkerSchemaTestDatabase#setQueuePollInterval` использовал PostgreSQL-specific `ON CONFLICT DO UPDATE`, которое H2 отвергает. Заменено на существующие JDBC update/insert для изолированной подготовки БД перед стартом, без изменения production SQL. Целевой H2 повтор прошёл 9/9 (39 с, 0 skips). Проверены HTTP запуск, реальный tick с ACP stub и командой, SSE snapshot, rework/approval, Stop, остановка перед reset, два reset, независимые сессии, clean boot/restart одной H2 БД и volume, отдельные последовательные legacy/V2 базы.

Добавлен изолированный повторный старт актуального Standalone PostgreSQL в отдельной БД существующего disposable Testcontainers PostgreSQL, с тем же volume и маркерами, новым incarnation и `worker_solo`. У действующих PostgreSQL Spring fixtures, которые оставляли работающий cached context после Testcontainers, закреплено закрытие через `@DirtiesContext`. Сохранены current role/scheduler assertions и реальная ограниченная Worker DB роль.

Команда полной проверки шага 2 (из `backend/`):

```bash
./gradlew :standalone:test --rerun \
  --tests '*.ApiSmokeTest' --tests '*.ApiRoleContextTest' --tests '*.WorkerRoleContextTest' \
  --tests '*.WorkerRuntimeH2PersistenceTest' --tests '*.OwnedStandaloneRuntimePostgresTest' \
  --tests '*.OwnedRuntimeH2IntegrationTest' --tests '*.StandaloneTestEnvironmentIntegrationTest' \
  --tests '*.RunScheduleControllerTest' --tests '*.RunScheduleLeadershipPostgresTest' \
  --tests '*.RunScheduleSchedulerPostgresTest' --tests '*.WorkerSplitOwnerHttpPostgresTest' \
  --tests '*.OwnedExternalGateCallbackPostgresTest' --tests '*.OwnedCleanupAdmissionPostgresTest' \
  --tests '*.AssistantCleanupProducerPostgresTest' --tests '*.CatalogPublicationGuardPostgresTest' \
  --tests '*.AuditReadSelectionPostgresTest' --tests '*.RunListReadPostgresTest' \
  --tests '*.GateChatBindingPostgresTest' --tests '*.RuntimeRegressionFlowTest' \
  --tests '*.WorkerSchemaBootstrapTest' :verifyBackendModuleGraph
```

`BUILD SUCCESSFUL` за 2m 32s. 135/135 XML cases (20 suites), без failures/errors/skips. Среди них обязательные `ApiSmokeTest` (4), `ApiRoleContextTest` (2), `WorkerRoleContextTest` (2), `WorkerRuntimeH2PersistenceTest` (8), `OwnedStandaloneRuntimePostgresTest` (3), `OwnedRuntimeH2IntegrationTest` (1) и `StandaloneTestEnvironmentIntegrationTest` (2); current Scheduler, callback и restricted Worker grants, legacy Run regression (30) также прошли. Граф модулей подтверждён.

После полного focused прогона дополнительно проверены неизменность Liquibase changesets/checksums и текущей ревизии settings после reset, предикат невозможности выбора Worker до READY и текущие split process/context fixtures с профилями `test,test-v2`. `./gradlew :standalone:test --rerun --tests '*.OwnedRuntimeH2IntegrationTest' --tests '*.WorkerRuntimeH2PersistenceTest' --tests '*.WorkerSplitOwnerHttpPostgresTest'` — 20/20 XML cases, без skips/failures, 1m 52s. Общий профиль V2 отключает старые регистрации. Прежняя election семантика прямых конструкторов и отдельная legacy calendar fixture сохраняются как явно переходные до шага 5. Приёмочная матрица дополнена именами новых тестов; реестр содержит их результаты и решение об удалении переходного legacy/V2 test на шаге 6.

Коммит шага 2 содержит общие fixtures, соответствующие проверки и корректировки зависимых runtime contexts. Production sources и production changelogs сохранены.

## Шаг 3 — FOUNDATION и сокращённые схемы

Начат после `672f5431f`. Независимые изменения role fixtures, migration tests и owned creation/Stop выполняются внутри одного шага; общий Gradle-прогон и атомарный commit общие.

Пересечение шагов 3–5: `OwnedRunCreationPostgresTest`, `OwnedRunStopPostgresTest` и `RunCreationPostgresTest` на исходной ревизии используют сокращённый changelog вместе с историческими `RunStateTxService`, `RunWorkspaceCleanupService` и `RuntimeCommandService` (включая наследуемые календарные сценарии). Простая замена changelog ломает schema validation или оставляет старую бизнес-логику. Минимальный перенос для шага 3 — эти названные suites получают полный master, актуальные owner/fence dependencies и реальные V2 use cases прямо сейчас. Остальные исторические Run и Scheduler suites продолжают переход по шагам 4–5. Наследуемые календарные сценарии сохраняются через вызов действующего Scheduler в `RunCreationPostgresTest` и временные fixture hooks для ещё исторических subclasses. Непосредственные Worker transitions, которые больше не существуют, сопоставляются с текущим `RunWorkerQueueRepository#lockForTransition`, сохраняющим lock ordering и stale-fence stop race для всех применимых состояний. Production код при переходе fixtures не изменяется.

На шаге 2 относительно `3ff8daebb` production diff — 0 строк. Тесты и их конфигурации выросли на 695 строк из-за общих fixtures и добавленной приёмки. Общий объём будет сопоставлен после удаления снятых runtime implementations на шагах 6–8; документация и реестр учтутся отдельно.

Перенос role и schema fixtures:

- `OwnedLinuxWorkerFencePostgresTest`, `ApiCatalogClusterPostgresTest`, `WorkerSettingsPostgresTest`, `LocalSeedProfileIntegrationTest`, `OwnedRunQueuePostgresTest` используют master и текущий role context; Worker подключается с предназначенной ему ролью. `BenchmarkOwnerReadModuleTest` сохраняет разделение публичного API, internal owner routes и local readers, добавляет актуальный Standalone context. Удалены 2 параметра previous-schema API readers и 4 проверки исторической регистрации report timer (`WorkerBenchmarkReportConfigurationTest`).
- `WorkerSchemaBootstrapTest#currentRuntimeRequiresCompletionOfAnInterruptedClusterMigration` проверяет запрет запуска частично мигрированной БД при disabled Liquibase и drop-first, сохранность маркеров и уже применённых checksums, завершение штатным master. Снята зависимость от фиктивного marker и исторического runtime admission.
- `OwnedRunCreationPostgresTest`, `OwnedRunStopPostgresTest`, `RunCreationPostgresTest` используют актуальные admission, gate, node transition, Stop, queue, retry и Scheduler handlers. Сохранены original XML cases с заменой исторических переходов на fenced transitions, подготовка через настоящие catalog/revision prerequisites. Сценарий schedule lock теперь покрывает 4 актуальных исходных состояния; две прежние операции для уже покрытых состояний используют тот же `lockForTransition` и объединены. Конкурентный Scheduler проверяется через два настоящих handler instances и разные committed invocation receipts.
- Из миграций удалены `perAttemptUpgradePreservesPopulatedLegacyRowsOnPostgres`, `migrationLeavesPopulatedRunAndExecutionUnchanged`, `normalBootKeepsExistingRunsOnPreviewSchemaThatPreservedHistory` и legacy-only audit. Перенос старых SHA, Gate и Run history заменён проверками действующих constraints, schema upgrade/reapply, retained schedule definitions, current bindings/receipts и Run, созданных на текущей схеме. Удалены больше не используемые `test-worker-execution-v2-schema.yaml`, `test-worker-model-catalog-schema.yaml/sql`, `test-worker-preserved-history-schema.yaml`. Production changesets/checksums не изменены.
- `RuntimeLifecycleMigrationTest` использует master в schema-only сценариях; остальные методы этого класса и второй сценарий `PerAttemptCheckpointIntegrationTest` переносятся в следующем шаге. Три persistence/registry проверки из первичного реестра (Auth bootstrap state, publication templates, Worker Registry) требуют перехода общего identity/catalog/leadership context на шаге 5.

Первый свежий targeted запуск шага 3: 257 standalone cases, 94 failures, 1 OS skip. Из них 91 в `OwnedRunCreationPostgresTest`: первый отказ допуска с устаревшим model confirmation (`RUN_MODEL_CONFIRMATION_STALE`), остальные reset на защите опубликованных Flow в PostgreSQL. В `RunCreationPostgresTest`: 3 failures из-за предыдущих wake interactions и барьера внутри сериализованного Scheduler handler. Все 18 PostgreSQL migration cases и остальные suites прошли. Исправлены state setup каталога и settings revision для тестовых Worker, очередь mock interactions, второй реальный Scheduler handler, PG cleanup.

Повтор трёх creation/Stop suites: 152 cases, 43 failures. `OwnedRunStopPostgresTest` 14/14; `RunCreationPostgresTest` 46/47; `OwnedRunCreationPostgresTest` 49/91. Один failure ручного retry: код `RETRY_PATH_FAILED` исключён из списка актуальных retryable ошибок. Fixture теперь исполняет реальный failure terminal с исходным `AGENT_EXECUTION_FAILED` и проверяет committed FAILED/error code перед retry. Остальные 42 failures в reset: PG trigger требует явного operator purge для защищённых Benchmark Run. Одноразовая PG fixture после остановки физической работы применяет `TRUNCATE runs, flows CASCADE` и обычную общую очистку; production constraints не отключены. Assertions целевых бизнес-сценариев сохранены.

Native Linux проверка шага 3: одноразовые Docker network и PostgreSQL 16 (`s7_fence`), реальный Linux aarch64 worker-runtime image с Java 21.0.13.1 и `hgsdlc-process-supervisor` (успешный `self-check`), исходники текущего кандидата скопированы в отдельный каталог контейнера. Выполнена команда `gradle --offline -PskipFrontend=true --no-daemon -D... :standalone:test --rerun --tests '*.OwnedLinuxWorkerFencePostgresTest'` с параметрами supervisor path, отдельной БД и volume как в CI. `BUILD SUCCESSFUL` за 1m 8s, JUnit XML `replacementRemainsStartingUntilAnOperatorConfirmsTheExactPredecessor` — 1/1, 0 skips/failures/errors (Linux, hostname контейнера). Проверены STARTING до точного подтверждения predecessor, READY после, STOPPING → CANCELLED, RUNNING → CRASHED, health и lifecycle ticket/generation. Тестовые контейнеры и сеть удалены; XML сохранён во временном каталоге проверок. Этот прогон локального Linux runner подтверждает сам сценарий; удалённый CI требуется в итоговой приёмке.

Повтор всех проверок шага 3 (из `backend/`):

```bash
./gradlew :standalone:test --rerun \
  --tests '*.OwnedLinuxWorkerFencePostgresTest' --tests '*.ApiCatalogClusterPostgresTest' \
  --tests '*.WorkerSettingsPostgresTest' --tests '*.BenchmarkOwnerReadModuleTest' \
  --tests '*.WorkerSchemaBootstrapTest' --tests '*.LocalSeedProfileIntegrationTest' \
  --tests '*.OwnedRunQueuePostgresTest' --tests '*.OwnedRunCreationPostgresTest' \
  --tests '*.OwnedRunStopPostgresTest' --tests '*.RunCreationPostgresTest' \
  --tests '*.RuntimeLifecycleMigrationTest' --tests '*.PerAttemptCheckpointIntegrationTest' \
  --tests '*.WorkerRuntimeCompositionTest' --tests '*.BenchmarkJudgeLogServiceTest' \
  --tests '*.OwnedStandaloneRuntimePostgresTest' --tests '*.RunScheduleRuntimeIntegrationTest' \
  --tests '*.WorkerSplitOwnerHttpPostgresTest' \
  :standalone:postgresMigrationTest --rerun :verifyBackendModuleGraph --continue
```

`BUILD SUCCESSFUL` за 5m 47s. JUnit XML: 17 Standalone suites, 268 cases, 267 passed, 1 OS skip (`OwnedLinuxWorkerFencePostgresTest`, отдельно подтверждён Linux 1/1). `OwnedRunCreationPostgresTest` 91/91, `OwnedRunStopPostgresTest` 14/14, `RunCreationPostgresTest` 47/47, `WorkerSplitOwnerHttpPostgresTest` 11/11, `ApiCatalogClusterPostgresTest` 4/4. PostgreSQL migration suite 18/18, 0 skips/failures/errors; `verifyBackendModuleGraph` успешен. `rg` не находит использования FOUNDATION fixture и четырёх удалённых changelog resources под `backend/`. `git diff --check` успешен. Реестр актуализирован для 234 исходных сценариев и одной дополнительной role regression.

Итог относительно исходного `3ff8daebb`: production Java/resources — без изменений; общий diff тестовых и production sources 1642 добавления и 935 удалений (+707 строк, из них +12 на шаге 3). Предстоит удалить перенесённые исторические реализации и fixtures согласно следующим шагам.
