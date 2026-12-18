# Журнал реализации очистки режимов исполнения

План — [plan.md](plan.md). Исходная ревизия `3ff8daebb`, ветка `feature/81-cluster-configuration`.

## Состояние этапов

| Шаг | Статус | Коммит |
|---|---|---|
| 1. Исходное покрытие и инвентаризация | Завершён локально, native Linux gate ожидается в итоговой приёмке | `test(runtime): record legacy cleanup baseline` |
| 2. Общие fixtures | Ожидается | — |
| 3. FOUNDATION и частичные схемы | Ожидается | — |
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
