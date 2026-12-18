# План удаления исторических режимов исполнения

## Краткое резюме

Завершаем [шаг 11 плана оптимизации и очистки](../2026-12-18-performance-and-dead-code/plan.md#шаг-11--очистить-исторические-режимы-исполнения-high) в структуре backend после декомпозиции и переименования Control Plane. Все три ролевых приложения используют единственную актуальную модель исполнения, интеграционные тесты запускают её на действующих миграциях, устаревшие реализации и тесты выведенных из эксплуатации механизмов удалены. Работа разделена на девять шагов, с отдельной миграцией тестовых сценариев и последующим удалением production-ветвлений. Основной риск — потеря регрессионного покрытия бизнес-поведения при удалении исторических тестов.

Исходная ревизия — `3ff8daebb`.

## Архитектурные решения

- **Единая модель исполнения.** Удаляются `WorkerExecutionMode`, режимы `LEGACY` и `FOUNDATION`, условия `Managed`, `V2Schema`, `PreviousSchema`, выражения для инъекции флагов и механизм активации режимов через ресурс `worker-execution-test-fixtures`. Текущие реализации проходят через обычные Java use cases и сохраняют fencing, owner scope, транзакционные границы и физические действия Worker.
- **Три ролевых приложения.** Сохраняются API/Control Plane, Worker и Standalone, публичные REST/SSE, внутренний owner HTTP, локальный transport Standalone, PostgreSQL и H2 в Standalone. Условия видимости beans по роли сохраняют актуальную V2-семантику. Общая унификация Spring-композиции выполняется на следующем этапе архитектурной работы.
- **Одна актуальная схема для runtime.** Обычные интеграционные тесты используют `db.changelog-master.yaml`, `ddl-auto: validate` и реальные bootstrap-проверки. Узкие SQL fixtures допустимы для изолированных тестов отдельных адаптеров при соответствии актуальному контракту таблиц. Исторические changelogs нужны для сохранившихся проверок механики миграции.
- **Контракт исторических данных.** Перенос данных из выведенных режимов `LEGACY` и `FOUNDATION`, включая прежние Run, аудит, снапшоты и receipts, больше не является требованием. Допустима полная переинициализация базы исторической установки. Для обычного перехода по существующему master действует миграция `140` с однократной очисткой pre-V2 истории. История Liquibase, применённые changesets и checksums сохраняются для целостности действующей схемы. Данные, записанные актуальным V2 runtime, сохраняются при его повторном старте. Автоматическую дополнительную очистку действующей V2 базы при обычном старте не вводим. Новые production changesets на этом этапе не требуются. Политика допуска актуальной схемы и защита от разрушающих опций Liquibase остаются обязательными.
- **Регрессия через действующий код.** Тесты могут заменять физические зависимости ACP, Shell, Git transport и внешние HTTP-сервисы, задавать часы и управлять вызовом действующего тика. Правила исполнения, REST routing, реальное сохранение состояний и business transitions проверяются через актуальные реализации.
- **Осознанное удаление тестов.** Каждому историческому тестовому сценарию назначаем решение по его проверяемому поведению. Устаревший механизм удаляется вместе с тестом, дублирующий тест объединяется с проверенным V2 эквивалентом, актуальная регрессия переносится. Количество тестов может обоснованно уменьшиться. Сохраняются проверки актуальных контрактов, целостности схемы и повторного старта V2. Тесты, проверяющие исключительно сохранение и интерпретацию данных выведенных режимов, подлежат удалению.
- **Единый Scheduler.** Удаляются `hgsdlc.scheduler.legacy-timers`, `SystemJobs.LegacyTimers`, старые регистрации заданий, выбор лидера расписаний из Worker и связанные тесты. Единственный источник глобальных и адресных заданий — `db-scheduler` в Control Plane или Standalone. Worker сохраняет адресный receiver и собственные локальные таймеры, включая heartbeat, обработку очереди, остановку и обслуживание процессов. `hgsdlc.scheduler.enabled=false` отключает централизованное планирование и receiver без активации прежних регистраций. Откат выполняется с прежним комплектом артефактов и grants той ревизии. Свойство `legacy-timers` удаляется из действующих установочных конфигураций, а его историческое использование при откате документируется применительно к прежним артефактам. Перенос и удаление выполнять атомарно на шагах 5 и 8.
- **Атомарные изменения.** Сначала мигрируем тестовый срез. Когда его исторические зависимости перестают обслуживать оставшиеся тесты, удаляем их. Снятие глобальных условных beans происходит после перехода всех использующих их контекстов. После каждого шага проверяем компиляцию, целевые тесты и регрессии соседних срезов. Коммиты атомарны и соответствуют Conventional Commits.

## Исходная инвентаризация

| Показатель | Состояние `3ff8daebb` |
|---|---|
| Java-файлы production с упоминанием `WorkerExecutionMode` | 79, включая сам enum |
| Java-файлы тестового source set с упоминанием `WorkerExecutionMode` | 36 |
| Java-файлы тестового source set с упоминанием `PreviousSchema` | 32, многие из них реализации старой бизнес-логики |
| Классы `*Test.java` с буквальным `@ActiveProfiles("test")` или `@ActiveProfiles({"test"})` в Standalone | 99, без учёта наследования и программного запуска контекста |
| Ресурсы `worker-execution-test-fixtures` | `control-plane/src/test/resources` и `standalone/src/test/resources` |
| Исторические schema fixtures | `standalone/src/test/resources/db/changelog/test-legacy-runtime-schema.yaml`, `test-legacy-schema.yaml` и сокращённые worker fixtures |

`application-test.yml` по умолчанию подключает `test-legacy-runtime-schema.yaml` и `worker-fixture: legacy`. Профиль `test-v2` отключает это переопределение. Следовательно, прямые упоминания enum дают только часть объёма: проверяются наследуемые тестовые контексты, программные `SpringApplicationBuilder`/`ApplicationContextRunner`, подпроцессы и обычные unit-тесты, собранные вокруг исторических сервисов.

Инвентаризацию нужно вести также по production-портам без прямой ссылки на enum. Уже выявлены `LegacyRunPreparation`, `LegacyRunCreationWorkspace`, `LegacyRunWorkspaceCleanup`, `LocalRunWorkspaceCleanup`, `LegacyExternalGateCallbackResolution`, `LegacyRuntimeMonitoring`, `AiNodeExecutionService.LegacyTransitions` и их потребители.

## Шаги реализации

### Шаг 1 — Установить исходное покрытие и классифицировать исторические тесты (high)

**Цель** — определить объём миграции по проверяемым сценариям и обосновать удаление ненужных тестов и реализаций.

**Файлы и области**

- `backend/shared-kernel/src/main/java/ru/hgd/sdlc/application/execution/support/WorkerExecutionMode.java` — все механизмы выбора режима.
- `backend/standalone/src/test/resources/application-test.yml`, `backend/standalone/src/test/resources/db/changelog/`, оба ресурса `worker-execution-test-fixtures`.
- Все production и test Java-потребители enum, перечисленных исторических портов и старых реализаций. Особое внимание классам `Historical*Configuration`, `LegacyRuntimeController`, `LegacyRunStepService`, `RuntimeCommandService`, `RuntimeQueryService`, `RunLifecycleService`, `RunStateTxService`, `ExternalGateDispatchWorker`, `ExternalGateResolutionService`, `BenchmarkDispatcher`, `BenchmarkEvidenceService`, `BenchmarkJudgeService`, `BenchmarkReportService` в `standalone/src/test/java`.
- [Текущая архитектурная спецификация](../../../spec/architecture/control-plane-execution-plane.md), [план жизненного цикла Run](../2026-12-16-run-tick-lifecycle/plan.md), [план Scheduling](../2026-12-17-scheduler-module/plan.md), [приёмка декомпозиции](../2026-12-17-service-decomposition/execution-journal.md), актуальные `openspec/specs/` и действующие REST-контракты.

**Детали реализации**

1. Запустить исходные `cd backend && ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest` на Java 21 с доступным Docker. Обеспечить свежие результаты тестовых tasks (`--rerun` для отдельных tasks или `--rerun-tasks`), зафиксировать результаты по suites, число тестовых методов и параметризованных сценариев, skips и ошибки. Сверить JUnit XML с фактически исполненными тестами. Использовать отдельные fixtures, базы и временные рабочие каталоги. Зафиксировать результаты до очистки, включая CI на ревизии после исправления пути Control Plane и расширения PostgreSQL gate.
2. Получить актуальный список файлов и всех непосредственных потребителей. Дополнить автоматический поиск анализом вызовов, конструкторов, `@MockBean`, импорта старых fixtures в контексты и ссылок в ресурсах запуска.

   ```bash
   rg -n 'WorkerExecutionMode|worker-execution-test-fixtures|worker-fixture|test-v2|legacy-fixture' backend deploy testing docs --glob '!**/build/**'
   rg -n 'LegacyRunPreparation|LegacyRunWorkspaceCleanup|LegacyRunCreationWorkspace|LocalRunWorkspaceCleanup|LegacyExternalGateCallbackResolution|LegacyRuntimeMonitoring|LegacyTransitions|LegacyRunStepService|LegacyRuntimeController|Historical.*Configuration' backend --glob '!**/build/**'
   ```

3. В журнале исполнения плана создать реестр на уровне тестового метода или отдельной значимой ветки параметризованного теста. Колонки — исходный тест, защищаемое поведение/идентификатор дефекта, источник актуального требования, тест/метод V2, решение, обоснование, команда и результат проверки. Учитывать тесты, которые используют исторический runtime косвенно через общий контекст.
4. Назначить каждому сценарию один из исходов:
   - **Перенести** — актуальная бизнес-логика, публичный контракт либо регрессия без эквивалентной проверки. Переиспользовать уточнённые fixtures и действующий use case.
   - **Объединить** — есть действующая V2-проверка с эквивалентными исходными условиями, негативными случаями и assertions. Указать конкретный метод, выполнить его и удалить дубль.
   - **Удалить** — тест существует исключительно для снятого режима, специфичной схемы, регистрации исторического bean, тестовой копии бизнес-логики, переноса данных выведенных режимов или выведенного из эксплуатации поведения. Обосновать отсутствие актуального требования.
   - **Сохранить** — проверяются механика миграции и актуальные ограничения схемы, действующий API/формат или самостоятельный физический адаптер. При необходимости перевести окружение на актуальную схему.
5. Для production-файлов классифицировать ветки по актуальному V2 пути, специфике роли, историческому runtime и совместимости актуальных данных. Имена `Legacy`, `V2`, `Old`, `Previous` сами по себе не определяют решение. Ветви, существующие исключительно для чтения данных выведенных режимов, можно удалить после проверки отсутствия актуальных потребителей и действующих требований.
6. Решение об удалении legacy timers принято до начала реализации. Инвентаризировать все регистрации и прямые конструкторы с прежней семантикой Scheduler, связать каждое действующее задание с его обработчиком `db-scheduler` или локальным таймером Worker и зафиксировать проверку конфигураций enabled/disabled. На этом шаге определить порядок миграции зависимых тестов и удаления регистраций.

**Полный начальный перечень тестовых реализаций с прямой зависимостью от `WorkerExecutionMode`**

Все 36 файлов находятся в `backend/standalone/src/test/java`. Все 36 — исторические реализации и конфигурации. Классы `*Test.java`, которые их вызывают, учитываются отдельно. Их следует убрать как самостоятельные реализации снятого runtime, предварительно перенести необходимые проверки и сохранить применимые общие тестовые данные/физические stubs. Проверяется также транзитивный граф тестовых consumers, в том числе классы без ссылки на enum.

| Группа | Классы для удаления после переноса |
|---|---|
| Admission и bootstrap (6) | `LegacyRunPreparationAdapter`, `HistoricalWorkspacePreparationConfiguration`, `HistoricalRunContinuationConfiguration`, `HistoricalBenchmarkConfiguration`, `LegacyExternalGateCallbackConfiguration`, `PluginAdaptersConfig` |
| Run и Gate state (12) | `RunStateTxService`, `RuntimeRecoveryInitializer`, `LegacyRunStepService`, `CommandNodeExecutionService`, `GateDecisionService`, `GateReviewFinalizationService`, `NodeExecutionRouter`, `RevisitOrchestrationService`, `RunGateOrchestrationService`, `RunLifecycleService`, `RuntimeCommandService`, `GateTransitionService` |
| Workspace/query и REST (6) | `RunWorkspaceCleanupService`, `WorkspaceService`, `RunGitRepositoryOperations`, `RuntimeQueryService`, `LegacyRuntimeController`, `RuntimeRestMapper` |
| Dispatch/External Gate (6) | `AcpCapacityScheduler`, `LocalRunWorkerAdapter`, `ExternalGateNodeExecutor`, `ExternalGateDispatchWorker`, `ExternalGatePollingWorker`, `ExternalGateResolutionService` |
| Benchmark (6) | `BenchmarkRunController`, `BenchmarkReportController`, `BenchmarkDispatcher`, `BenchmarkEvidenceService`, `BenchmarkJudgeService`, `BenchmarkReportService` |

Дополнительно удалить ставшие ненужными `NodeExecutorPort` и тестовые `AiNodeExecutor`, `CommandNodeExecutor`, `TerminalNodeExecutor`, `HumanApprovalNodeExecutor`, `HumanInputNodeExecutor`, `ExternalGateTxService` и связанные тестовые use cases/helper-классы после проверки отсутствия актуальных потребителей. Они не обязательно упоминают enum. Конечный критерий — отсутствие альтернативного бизнес-исполнения среди тестовых fixtures.

**Первоначальные решения по конкретным тестам, проверенным при подготовке плана**

| Тест / сценарий | Решение и ожидаемая замена |
|---|---|
| `BenchmarkOwnerReadModuleTest#previousSchemaApiStillUsesLocalReadersInTheCombinedApplication` | Удалить обе исторические параметризации. Сохранить `ownedApiDoesNotRegisterWorkerFilesystemReaders` и проверить, что Standalone использует локальный owner reader, а Control Plane в split обращается к owner transport. |
| `WorkerBenchmarkReportConfigurationTest#legacyStandaloneUsesItsExistingReportTimer` | Удалить утверждение о специальной регистрации для `FOUNDATION`. Сохранить актуальные проверки роли и отдельную конфигурацию Scheduler. |
| `BenchmarkLegacyTimersTest#legacyTimersOnlyTouchTheDatabaseInTheLegacyFixture` | Удалить вместе с тестовыми копиями старых benchmark dispatcher/evidence/judge/report. Инварианты отсутствия двойной регистрации и соблюдения owner scope проверять на реальных актуальных компонентах. |
| `WorkerSchemaBootstrapTest#legacyRuntimeRefusesDatabaseWithIncompleteClusterMigration` | Заменить сценарием допуска текущего runtime на частично мигрированной БД. Проверить отказ при отключённых миграциях и запрещённом `drop-first`, сохранность маркеров и данных, нормальное завершение миграции при штатном старте. |
| `DebugContinuationLegacyGuardTest#oldDebugRetryAndRecoverRequireCheckpointContinuation` | Перенести или объединить с `DebugContinuationControllerTest#legacyRetryAndRecoverRequireContinuationForDebugRun` после его перевода на актуальные команды. Запрет неверной операции над debug Run остаётся действующим контрактом. |
| `RunCleanupServiceTest#purgeRunsBeforeKeepsDeletedRowsWhenWorkspaceDeletionFails` и `#purgeRunsBeforeKeepsDeletedRowsWhenWorkspaceListingThrowsUncheckedIo` | Изменить сценарии под очередь удаления владельца, сохранив committed metadata, повторяемость обработки и изоляцию ошибок физического I/O. Проверить через `OwnedCleanupAdmissionPostgresTest` и cleanup executor. Старый синхронный best-effort обход workspace удаляется. |
| `NodeExecutionRouterTest` | Удалить проверку диспетчеризации по историческому `NodeExecutorPort`. Проверку исполнения поддерживаемых видов узлов и реакции на неизвестный node kind сохранить на актуальном validation/tick path, если действующий контракт её предусматривает. |
| `AcpCapacitySchedulerTest` | Перенести инварианты capacity, повторного wake, старта после recovery и продолжения Gate при занятом ACP в `OwnedRunDispatcherTest` и `AcpCapacityAdmissionTest`, где уже есть проверки owner queue и квот. Сверить конкретные assertions и дополнить пробелы. Удалить старые ожидания вызова глобального `RuntimeCommandService.onWorkerWake`. |
| `WorkerRuntimeCompositionTest#legacyAdapterCannotBypassAnActiveSupervisorGeneration` | Сохранить проверку writer fence. Она защищает активное поколение supervisor при выборе физического адаптера и актуальна для V2. |
| `RuntimeControllerTest#launchParamsReadLegacySnapshotWithRemovedAndUnknownFields`, `#launchParamsReconstructsLegacyRunWithMultiRepoSelection` | Удалить проверки реконструкции исключительно исторических snapshot-данных. Сохранить эквивалентные проверки launch params и multi-repo selection для Run, созданных текущим API, и действующего контракта неизвестных полей, если он применяется к V2. |
| `RuntimeLifecycleMigrationTest`, `ClusterConfigurationMigrationPostgresTest`, `ExternalAdapterProjectMigrationPostgresTest`, `AiClarificationMigrationPostgresTest`, `RunExecutionColumnCleanupPostgresTest` | Сохранить проверки применения master, constraints, целостности ссылок, checksums и повторного старта с V2 данными. Удалить сценарии, единственная цель которых — сохранить или интерпретировать историю Run выведенных режимов. `ClusterConfigurationMigrationPostgresTest#normalBootClearsMasterHistoryAndPreservesNewRunsOnRestart` и чистый старт остаются проверками действующей миграции. |

**Зависит от** — нет зависимостей.

**Проверка** — исходный suite и список skips зафиксированы, инвентарь охватывает прямые и косвенные потребители, каждый исторический сценарий имеет решение и ссылку на требование либо обоснование снятого механизма. Изменения реализации пока отсутствуют.

Предварительная проверка CI (18.12.2026, `3ff8daebb`, macOS, Java 21, Docker). Исправлен путь JUnit XML Control Plane, расширен PostgreSQL gate и добавлен отдельный Linux predecessor fence gate. Локальный прогон всех 12 suites обновлённого PostgreSQL gate с `--rerun` завершился за 3m21s. Проверка фактических JUnit XML из CI-скрипта подтвердила 78/78 тестов, 0 skips, 0 failures/errors (21 миграционный, 38 Standalone, 1 Control Plane, 1 Worker, 16 Scheduler, 1 Event Stream). Новая Linux-проверка прошла статическую валидацию CI-скрипта и XML gate, её фактический запуск предстоит на Linux runner. Полный исходный backend suite и реестр сценариев остаются работой шага 1.

### Шаг 2 — Подготовить общие fixtures для действующей модели (high)

**Цель** — получить воспроизводимые V2 контексты для миграции остальных тестов.

**Файлы**

- `backend/standalone/src/test/resources/application-test.yml`, `backend/standalone/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java`, `runtime/application/RuntimeIntegrationTestConfig.java` (относительно `backend/standalone/src/test/java/ru/hgd/sdlc/`).
- Там же `bootstrap/WorkerSchemaTestDatabase.java`, `bootstrap/OwnedStandaloneRuntimePostgresTest.java`, `runtime/WorkerRuntimeH2PersistenceTest.java`, `api/ApiSmokeTest.java`, `bootstrap/ApiRoleContextTest.java`, `bootstrap/WorkerRoleContextTest.java`.
- `backend/app-resources/application.yml` и `backend/database-schema/src/main/resources/db/changelog/db.changelog-master.yaml` — эталон актуальной конфигурации.

**Детали реализации**

1. Использовать действующий `test-v2` для переносимых тестов. Исторический профиль временно доступен до полного переноса consumers. Подготовить единый способ запуска V2 Standalone с временным workspace, зарегистрированным `worker_solo`, готовым startup admission и применённой ревизией настроек. Перейти на мастер Liquibase, сохранив `ddl-auto: validate`. Общий профиль V2 на время перехода явно задаёт `hgsdlc.scheduler.enabled=false` и `hgsdlc.scheduler.legacy-timers=false`. Тесты Scheduler и проверки штатной композиции включают актуальный Scheduler и задают нужный allowlist `hgsdlc.scheduler.jobs` либо интервалы выполнения. После удаления `legacy-timers` убрать его из всех профилей.
2. Общие fixtures на базе `RuntimeIntegrationTestBase` и `RuntimeIntegrationTestConfig`:
   - Контекст владеет собственной БД, workspace, volume ID и регистрацией Worker. H2 получает уникальное имя на класс или осознанно разделяемый Spring context, PostgreSQL — отдельную disposable database. Профили legacy и V2 никогда не используют одну БД. Идентификатор fixture фиксируется до старта контекста и совпадает с ключом кэша Spring; если его нельзя гарантированно разделить, использовать закрытие контекста и `@DirtiesContext`. Сохранить кэширование совместимых контекстов, избегая запуска Spring и Liquibase для каждого тестового метода.
   - Переписать `resetRuntimeData()` под актуальные FK и таблицы. В частности, использовать `worker_metric_samples`, учесть `run_read_revisions`, очереди cleanup, принятые callbacks, attempt/gate dependencies, scheduler journal и outbox. Перед очисткой завершить или остановить активную работу и дождаться освобождения владельца. Сохранить Liquibase history, внутренние schema markers, текущую ревизию настроек, активную регистрацию Worker и необходимые bootstrap-данные. Для тестов повторного старта использовать явный lifecycle с той же БД и volume. Удалить все обращения обычных V2 тестов к `server_metric_samples`.
   - Кэш токенов `LOGIN_TOKEN_CACHE` ограничить текущей БД/контекстом или заменить локальным login fixture; очищать при прекращении его lifecycle. Исключить токены из другого контекста, сброшенной сессии или пользователя, чьи права были изменены тестом. Кэш immutable password hashes можно переиспользовать.
   - Переиспользовать `createPublishedFlow` и остальные builders для настоящих catalog snapshots, привязок пользователя к команде, Worker-идентичностей и Run. Исправить отсутствие актуальных owner/fence/snapshot prerequisites и сохранять негативные сценарии. Общий fixture предоставляет ожидание применённой ревизии настроек и readiness. Состояние разных тестовых методов разделяется через уникальные данные и явный reset при необходимости.
   - Закрывать контексты и фоновые исполнители до удаления временных каталогов и БД. Для PG-сценариев с отдельными процессами сохранять фактические границы ролей и учётные записи.
3. В `RuntimeIntegrationTestConfig` сохранить управляемые ACP и другие физические stubs. Добавить или переиспользовать тестовый способ ожидания реальных зафиксированных состояний, запуска `OwnedRunDispatcher` и `RunStepService` по актуальным контрактам. Проверка не должна зависеть от синхронного исполнения историческим `ControllableTaskExecutor`. Вызов тика выполняется после commit, ожидание конкретного состояния ограничено по времени, workers/процессы и контексты очищаются.
4. Настроить периодичность локальных таймеров обычных интеграционных тестов так, чтобы результаты были детерминированными. Управлять вызовом действующего dispatcher/handler после commit и ждать зафиксированное состояние с ограничением времени. Реальные тесты scheduler/wake и проверки композиции с включённым Scheduler выполняются отдельно. Проверить обе конфигурации `hgsdlc.scheduler.enabled` с выключенными legacy timers и запрет глобального DML в ограниченной Worker DB-роли.

**Зависит от** — шаг 1.

**Проверка** — JUnit suites `ApiSmokeTest`, `ApiRoleContextTest`, `WorkerRoleContextTest`, `WorkerRuntimeH2PersistenceTest`, `OwnedStandaloneRuntimePostgresTest` (macOS, Docker). Дополнить focused V2 интеграционную проверку реального HTTP запуска с ACP stub и командой, Gate/continuation и Stop. Проверить запуск двух изолированных контекстов с одинаковыми именами пользователей и независимыми сессиями, последовательный запуск legacy/V2 suites на разных БД в переходный период, два вызова reset и успешный перезапуск на той же V2 базе с сохранёнными schema markers. Standalone запускает Run через настоящий API и завершает его через действующий tick. H2 и PostgreSQL проходят валидацию схемы, повторный старт и Stop. Отдельно проверяется отсутствие выполнения фоновых операций до readiness и отсутствие legacy registrations в V2 контекстах.

### Шаг 3 — Перенести FOUNDATION, частичные схемы и ролевые fixtures (medium)

**Цель** — удалить зависимость тестов промежуточного режима от специальной конфигурации.

**Файлы** (под `backend/standalone/src/test/java/ru/hgd/sdlc/`)

- `bootstrap/OwnedLinuxWorkerFencePostgresTest.java`, `bootstrap/ApiCatalogClusterPostgresTest.java`, `bootstrap/WorkerBenchmarkReportConfigurationTest.java`, `bootstrap/BenchmarkOwnerReadModuleTest.java`, `application/auth/initialize/LocalSeedProfileIntegrationTest.java`.
- `bootstrap/WorkerSchemaBootstrapTest.java`, `bootstrap/WorkerSettingsPostgresTest.java`, `runtime/OwnedRunQueuePostgresTest.java`, `runtime/OwnedRunCreationPostgresTest.java`, `runtime/OwnedRunStopPostgresTest.java`, `runtime/RunCreationPostgresTest.java`.
- `backend/standalone/src/test/resources/db/changelog/test-worker-execution-v2-schema.yaml`, `test-worker-model-catalog-schema.yaml`, `test-worker-preserved-history-schema.yaml` — инвентаризировать прямые consumers и назначение каждого.

**Детали реализации**

1. Перевести контексты `foundation`/`legacy` с реальными задачами catalog publication, writer fence и auth seed на текущую модель. Удалить проверки условных регистраций предыдущего runtime согласно реестру. Проверки разрешённых и запрещённых действий ролей на актуальной схеме обязательны.
2. Убрать использование сокращённых схем из полных runtime contexts. `WorkerSchemaTestDatabase.migrate(DataSource)` использует master и подходит для подготовленных split БД, включая запуски с отключённым Liquibase. DB grants применяются после master. Worker подключается с предназначенной ему ролью.
3. Оставить исторические схемы, используемые сохранившимися тестами механики миграции. Проверить штатное обновление, валидацию и текущий контракт V2 при повторном старте. Удалить из тестового набора фикстуры исключительно для переноса истории прежних режимов после классификации на шаге 1. Не переписывать применённые production changesets и migration checksums.
4. Сохранить отдельные проверки реального supervisor и его поколения. Нативные Linux-сценарии выполнить на Linux CI/native runner при недоступности Linux локально. `OwnedLinuxWorkerFencePostgresTest#replacementRemainsStartingUntilAnOperatorConfirmsTheExactPredecessor` выполняется в отдельной disposable PostgreSQL базе и workspace, с собственным обязательным JUnit XML gate в `process-supervisor-linux`. Обновить CI-фильтры совместно с переносом или переименованием классов.

**Зависит от** — шаг 2.

**Проверка** — перечисленные тесты, `WorkerSchemaBootstrapTest`, `ClusterConfigurationMigrationPostgresTest`, `WorkerRuntimeCompositionTest`. Использования `worker-fixture=foundation` исчезают. Реальный split API/Worker с master и ограниченными PostgreSQL grants обеспечивает выполнение Run и публикацию каталога своими ролями.

### Шаг 4 — Перенести тесты Run, workspace и External Gate (high)

**Цель** — перенести основные интеграционные и unit-регрессии с исторического пути запуска/исполнения на актуальные use cases и удалить тестовые копии этих механизмов после завершения миграции.

**Файлы и сценарии**

| Область | Исторические тесты и fixtures | Актуальные реализации и опорные проверки |
|---|---|---|
| Admission, preflight, запуск | `RunLifecycleServiceTest`, `RunCreationPostgresTest`, `RunModelPreflightServiceTest`, `RunMcpPreflightServiceTest`, `ProductOwnerFlowEligibilityTest`, `LegacyRunPreparationAdapter` | `RunCreationPreparationService`, `OwnedRunAdmission`, `StoredCatalogContent`, `OwnedRunCreationPostgresTest`, `OwnedCatalogMaterializationTest` |
| Переходы, retry, Stop и recovery | `RunStepServiceTest`, `RuntimeRecoveryInitializerTest`, `RuntimeControllerTest`, `RuntimeRegressionFlowTest`, `LegacyRunStepService`, `RunStateTxService`, `RuntimeCommandService`, `LocalRunWorkerAdapter` | `RunStepService`, `OwnedRunDispatcher`, `RunNodeTransitionTxService`, `OwnedAcpAttemptStart`, `OwnedCommandNodeExecutionService`, `OwnedRunStartupRecovery`, `OwnedRunStopPostgresTest`, `OwnedRunQueuePostgresTest`, `OwnedStandaloneRuntimePostgresTest` |
| Gate, rework, debug continuation | `RuntimeGateDecisionServiceTest`, `GateRoleReviewRuntimeIntegrationTest`, `GateReviewControllerTest`, `PerAttemptReworkIntegrationTest`, `PerAttemptReworkTransitionIntegrationTest`, `DebugContinuation*Test`, `GateDecisionService`, `RevisitOrchestrationService`, `HistoricalRunContinuationConfiguration` | `OwnedGateAdmission`, `GateDecisionTxService`, текущие `RunContinuationUseCase`, owner routing, `DebugContinuationTxService`, `WorkerSplitOwnerHttpPostgresTest`, `WorkerOwnerDebugContinuationRoutingTest` |
| Workspace, purge, query | `RunCleanupServiceTest`, `RunWorkspaceCleanupServiceTest`, `RuntimeQueryService`, `RuntimeRestMapper`, `LegacyRuntimeController`, `HistoricalWorkspacePreparationConfiguration` | `RunReadQueryService`, `RunCleanupTxService`, `OwnedRunWorkspaceRetention`, `WorkspaceCleanupQueue`, `OwnedCleanupAdmissionPostgresTest`, `WorkerWorkspaceCleanupPostgresTest`, актуальные REST mappers |
| External Gate | `ExternalGateCallbackServiceTest`, `ExternalGateDispatchWorkerTest`, `ExternalGateResolutionServiceTest`, `ExternalGateExecutionGuardAndRecoveryTest`, `ExternalGateTxService`, `ExternalGateNodeExecutor`, `LegacyExternalGateCallbackConfiguration` | `ExternalGateCallbackService`, `OwnedExternalGateWorker`, `OwnedExternalGateCallbackResolver`, `OwnedExternalGateCompletionTxService`, `OwnedExternalGateCallbackPostgresTest`, `ExternalGateOwnershipPostgresTest`, `ExternalGateJournalPostgresTest` |

Имена классов служат ориентирами для реестра, а не утверждением о полном совпадении их тестового покрытия.

**Детали реализации**

1. Переносить сценарии подтаблицами в указанном порядке. Unit-тесты тестовых сервисов `RunLifecycleService`, `LegacyRunStepService`, `RunStateTxService` и других разбить по защищаемому поведению. Перенести применимые assertions в тесты действующих admission, state transition, snapshot, policy и tick компонентов. Исторические проверки реализации и дубли удалить с указанием конкретного основания в реестре.
2. HTTP-тесты выполняют действующие `RunCreationController`, `RuntimeController`, `GateCommandController`, `RunContinuationController` и запросы к Control Plane. Заменить обращения к тестовым контроллерам/мапперам, сохраняя HTTP statuses, DTO, авторизацию, повторные команды, idempotency, audit и read-проекции.
3. Создание Run проверяет содержимое snapshot, materialization owner workspace, отсутствие физических изменений/лишних попыток при отказе допуска, rework и повторное исполнение. Проверки старых синхронных действий обновить под committed command/очередь и реальный owner tick. Сохранить проверки сбоя между commit и физическим действием, восстановление, отмену и отсутствие двойного исполнения.
4. Для purge проверять commit очистки метаданных и durable queue, защищённые Benchmark/активные Run, dry-run, retry reservation, недоступного владельца и ошибки I/O с повторной обработкой. Удалить тесты внутреннего старого синхронного алгоритма листинга workspace после переноса инвариантов.
5. Для callback проверить все значимые коды ошибок, duplicate/deduplication, retry, неоднозначное внешнее действие, Stop/смену incarnation между приёмом и применением результата, секреты и журнал обмена. Приём callback сохраняет receipt, обработка производится через владельца. Сохранить проверки подписи, scope и отсутствия повторной физической отправки.

**Зависит от** — шаги 2–3.

**Проверка** — целевые suites по каждой строке таблицы плюс `RuntimeArchitectureTest`, `ArchitectureTest`, `WorkerSplitOwnerHttpPostgresTest`. Для каждого снятого теста имеется подтверждённое решение из реестра. Старый runtime ещё может требоваться не перенесённым потребителям шага 5.

### Шаг 5 — Перенести тесты Assistant, Benchmark, Scheduler и общих функций (high)

**Цель** — устранить оставшиеся зависимости от исторического runtime в смежных доменах и ролевой композиции.

**Файлы и сценарии**

| Область | Проверки для ревизии и переноса | Опорные актуальные проверки |
|---|---|---|
| Assistant и Gate Ask | `AssistantControllerTest`, `AssistantProposalServiceTest`, `AssistantProposalControllerTest`, `AssistantAcpSessionStoreTest`, `GateAskServiceTest`, `GateChatStoreImplTest` | `AssistantConversationOwnershipTest`, `AssistantCleanupProducerPostgresTest`, `GateChatBindingPostgresTest`, `GateConversationOwnerHttpTest`, `WorkerGateConversationHttpTest` |
| Benchmark | `BenchmarkDispatcherLifecycleTest`, `BenchmarkDispatcherModelTest`, `BenchmarkEvidenceCleanupServiceTest`, `BenchmarkEvidenceRecoveryTest`, `BenchmarkJudgeServiceRetryTest`, `BenchmarkDeletionServiceTest`, `BenchmarkRunLaunchTest`, `BenchmarkAuthorizationIntegrationTest`, `BenchmarkLegacyTimersTest`, `HistoricalBenchmarkConfiguration`, тестовые Benchmark контроллеры и четыре исторических background service | `WorkerBenchmarkPostgresTest`, `WorkerBenchmarkReportPostgresTest`, `OwnedBenchmarkCheckoutTest`, `OwnedBenchmarkEvidenceServiceTest`, `OwnedCleanupAdmissionPostgresTest`, `OwnedStandaloneRuntimePostgresTest` |
| Scheduling/notifications | `RunScheduleRuntimeIntegrationTest`, `RunScheduleServiceTest`, `RunScheduleLeadershipPostgresTest`, `RunScheduleOverlapStrategyTest`, `RunScheduleControllerTest` | `RunScheduleSchedulerPostgresTest`, `NotificationSchedulerPostgresTest`, `WorkerSplitOwnerHttpPostgresTest`, тесты `modules/scheduling` и Scheduler receiver |
| Identity, Projects, Settings, catalog, observability | Все оставшиеся contexts с профилем `test` и зависимости `LegacyRuntimeMonitoring`, `RuntimeSettingsAssembler`, Worker model catalog | `ApiRoleContextTest`, `ApiRoleHttpTest`, `ApplicationRoleContextTest`, `WorkerModelCatalogPostgresTest`, `WorkerObservabilityPostgresTest`, `WorkerSettingsPostgresTest`, `ApiCatalogClusterPostgresTest` |

**Детали реализации**

1. Assistant тестирует текущие ownership, связанный scope и возобновление диалога, Gate Ask binding/session timeout, маршрутизацию, очистку и запрет чужого доступа. Устранить зависимости от прежних owner-less хранилищ и локальных readers в API-роли. Сохранить действующие совместимые форматы запросов.
2. Benchmark тестирует постановку кандидата, checkout/evidence, Judge и повтор, Gate, отчёты, удаление и owner cleanup. Перенести полезные assertions из unit-тестов исторических `BenchmarkDispatcher`, `BenchmarkEvidenceService`, `BenchmarkJudgeService`, `BenchmarkReportService` на актуальные компоненты. Удалить сами тестовые копии и исторические REST controllers после переноса всех consumers. Проверить отсутствие глобальных benchmark записей со стороны ограниченной Worker DB-роли.
3. Scheduler-взаимодействия проверять через `db-scheduler`, адресный receiver и реальные команды запуска. Сохранить SKIP/QUEUE_ONE/START_ANYWAY, receipt atomicity, UTC, конкуренцию, недоступность Worker, one active scheduler/job. Перевести текущие V2 tests, которые ещё проверяют исторический `WorkerBenchmarkReportTimer`, `RunScheduleDispatchJob` с прежним лидерством и legacy job registrations, на актуальную конфигурацию. Проверки `WorkerRuntimeH2PersistenceTest`, `RunScheduleLeadershipPostgresTest` и других прямых конструкторов `WorkerRegistryRepositoryImpl`, выбирающих legacy leadership, классифицировать отдельно. Вместе с шагом 8 убрать `SystemJobs.LegacyTimers`, `JobRegistry.legacyTimers`, `WorkerScheduleLeadership`, `WorkerScheduleLeadershipConfiguration`, `WorkerScheduleDispatchConfiguration`, `WorkerBenchmarkReportTimer`, исторические ветви `WorkerRuntimeTimersConfiguration`, `WorkerSystemJobs`, `WorkerBenchmarkReportConfiguration`, `WorkerBenchmarkReportReadsConfiguration`, `ApiCatalogConfiguration`, `SystemJobConfiguration`, `WorkerMetricSamplingConfiguration`, `WorkerRegistryRepositoryImpl`, `IdentityCommandRoleCondition` и другие consumers `legacy-timers`. Оставить нужные текущие обработчики, локальный `worker-heartbeat`, `worker-run-queue`, ACP, cleanup и локальные метрики. `schedule_leader` в существующей схеме остаётся техническим compatibility полем с актуальным значением `false`; Worker больше не использует его для лидерства. Проверить отключённый Scheduler (глобальные jobs и адресный receiver выключены, локальные таймеры продолжают работать), включённый Scheduler (одна регистрация и fenced доставка) и отклонение глобальных identity/calendar/report/metric-pruning команд в Worker. Удалить legacy-only тесты и конфигурацию в том же срезе.
4. Перенести настройки, авторизацию, каталог, API/listing и observability на текущие контексты. Проверить отсутствие чужих JPA/FS adapters в ролевых конфигурациях и прежние результаты RBAC, OIDC/seed. Инвентаризировать unit-тесты, использующие флаги `schemaV2`, `ownedGateBinding`, `managed` через конструкторы или reflection, и устранить тесты исключительно старой семантики.

**Зависит от** — шаги 2–4.

**Проверка** — перечисленные suites и полный `./gradlew test :verifyBackendModuleGraph`. У всех актуальных сценариев есть зелёный V2 тест. Реестр не содержит сценариев со статусом «не классифицирован» или «перенос ожидается». Сохранившиеся миграционные fixtures проверяют реальные изменения схемы. Действующие роли и V2 fixtures используют только современный Scheduler либо его явно отключённую конфигурацию.

### Шаг 6 — Сделать действующую схему единственным runtime окружением тестов (medium)

**Цель** — прекратить использование старой модели всеми test contexts до удаления условий из production.

**Файлы**

- `backend/standalone/src/test/resources/application-test.yml`, тестовые конфигурации и аннотации профилей, команды запуска дочерних JVM (например, `WorkerSplitOwnerHttpPostgresTest`, `WorkerModelCatalogPostgresTest`, `ApiCatalogClusterPostgresTest`).
- `backend/control-plane/src/test/resources/worker-execution-test-fixtures` и `backend/standalone/src/test/resources/worker-execution-test-fixtures`.
- Тестовые классы, инвентаризированные на шагах 1–5, и `test-legacy-runtime-schema.yaml`.

**Детали реализации**

1. Удалить исторический YAML document с `!test-v2` и `worker-fixture: legacy`. Обычному профилю `test` передать мастер Liquibase. Удалить ставшие избыточными `test-v2` и принудительные `worker-fixture=v2` в настройках запуска после проверки иных отличий профилей.
2. Удалить исторические controllers, services, bootstrap configurations, legacy-only helpers и тесты, для которых предыдущие шаги зафиксировали перенос, объединение или отсутствие актуального требования. Убедиться, что тестовые классы без `@Test` не содержат альтернативные реализации Run/Benchmark/Gate runtime. Провести поиск ссылок и проверить остаточные прямые конструкции и imports.
3. Удалить marker resources в обеих сборках. На этой ревизии оставшийся enum автоматически возвращает V2, что позволяет проверить переход тестов независимо от рефакторинга production. Оставить старые schema fixtures только там, где они требуются миграционным сценариям.

**Зависит от** — шаги 3–5.

**Проверка** — полный `./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest`. Все нормальные Spring runtime contexts используют актуальную схему. Поиск исторических профилей, properties и fixture marker в тестах не находит действующих запусков старой модели. Проверить фактический состав Spring beans и результаты тестов в каждой роли. Проверки актуальных данных создают записи через V2 runtime и подтверждают их повторное чтение после штатного старта.

### Шаг 7 — Удалить исторические реализации и ветвления бизнес-логики (high)

**Цель** — упростить production-код на основе перенесённых проверок. Выполнять отдельными атомарными изменениями по областям.

**Файлы** (Java-классы внутри указанных модулей)

| Модуль / область | Конкретные классы и изменения |
|---|---|
| `modules/orchestration`, `control-plane` — admission | `LegacyRunPreparation`, `RunCreationPreparationService`, `ExternalGateScheduleBindingService`, `RunMcpPreflightService`, `RunModelPreflightService`, `ExternalGatePreflightService`, `ProductOwnerFlowEligibility`. Использовать `StoredCatalogContent` и обязательный актуальный admission в контекстах, где создаются Run. Удалить legacy-протокол materialization и лишние зависимости. |
| `modules/orchestration/execution` — физическая подготовка и tick | `LegacyRunCreationWorkspace`, `AiNodeExecutionService.LegacyTransitions` и исторический `execute(...)` в `AiNodeExecutionService`. Сохранить путь актуального attempt со всеми проверками и общими нужными helpers. |
| `modules/orchestration`, `modules/orchestration/execution`, `control-plane` — cleanup и monitoring | `RunCleanupService`, `RunCleanupTxService`, `LegacyRunWorkspaceCleanup`, `LocalRunWorkspaceCleanup`, `LegacyRuntimeMonitoring`, `RuntimeMonitoringService`, `WorkspaceCleanupQueueImpl`. Использовать durable owner queue и `WorkerLiveObservability`. Удалить старое синхронное удаление и provider fallback. |
| `modules/orchestration` — External Gate | `ExternalGateCallbackService`, `LegacyExternalGateCallbackResolution`, `OwnedExternalGateCallbackRepositoryImpl` и `modules/orchestration/execution` (`OwnedExternalGateCallbackResolver`, `OwnedExternalGateWork`, `OwnedExternalGateWorker`, `OwnedExternalGateCompletionTxService`). Сохранить current receipt/owner processing, разрешение callback по policy и wake after commit. |
| `modules/orchestration` — queue и query | `RunWorkerQueueRepositoryImpl`, `RunReadQueryService`, `OwnedRunScheduleStateImpl`, `AssistantExecutionOwnerAccess`, `ApiReworkCheckpointConfiguration`, `ApiRunCancellationConfiguration`. Удалить альтернативные SQL-контракты предыдущей схемы и флаги. Сохранить eligibility, due external gate, benchmark preparation, ограничения node/attempt, pagination, owner projection и freshness. |
| `modules/assistant`, `control-plane`, `worker`, `runtime-composition` | `AssistantTurnExecution`, `AssistantProposalService`, `AssistantProposalController`, `AssistantAcpSessionStore`, `WorkerGateConversationClient`, `GateAskService` (в Orchestration execution), `AssistantConversationCleanupImpl`, `AssistantConversationOwnerStoreImpl`, `AssistantConversationOwnership`, `AssistantCleanupQueueBridge`, `AssistantOwnerRoutingBridge`. Использовать обязательные зависимости там, где их требует текущая роль. Убрать mode-specific timeouts/старые bindings, сохранив актуальные session-dependent timeouts и error handling. |
| `modules/evaluation/workflow`, `modules/evaluation/execution`, `worker`, `runtime-composition` | `BenchmarkDeletionService`, `BenchmarkJudgeLogLookup`, `OwnedBenchmarkDispatchRepository`, `OwnedBenchmarkJudgeRepository`, `OwnedBenchmarkDispatcher`, `OwnedBenchmarkGateDispatch`, `OwnedBenchmarkEvidenceService`, `OwnedBenchmarkJudge`, `OwnedBenchmarkCheckout`, `BenchmarkCaseOwnershipAdapter`, `BenchmarkEvidenceCleanupQueueAdapter`. Удалить historical provider fallback и schema flags, использовать текущую очередь и owner contracts. |
| `modules/runtime-settings`, `modules/analytics/observability`, `runtime-composition` | `RuntimeSettingsAssembler`, `WorkerLiveObservability`, `WorkerObservabilityHttpClient`, `WorkerMetricBindingsConfiguration`. Закрепить актуальные read/write пути, worker-scoped metrics. Сохранить нужный доступ к мигрированной истории метрик. |

**Детали реализации**

1. Для каждого среза обновить constructors, settings injection, producer/consumer beans и все тесты. Удалять только поля, условия и методы, которые обслуживали снятый runtime либо потеряли всех потребителей. Например, `LegacyRunPreparation.StoredUserFile` используется текущим кодом как тип. Проверить его V2 использования и при необходимости перенести действительно необходимые данные в существующий актуальный контракт перед удалением порта. Избегать сохранения искусственного legacy-флага со значением `true`.
2. Сохранять роль и фактическую optional-семантику зависимостей. Для допуска и cleanup выбирать constructor injection при гарантированном bean, проверять startup misconfiguration. Условия отсутствия физического адаптера в Control Plane и текущие ошибки недоступного Worker остаются действующими.
3. Удалить старые реализации и вызовы из SQL/Java. Для `RunWorkerQueueRepositoryImpl` проверить конкретные параметры `benchmarkOwnerPreparation`, `dispatchOnly`, external-gate-ready условия, pagination и выбор due работы. Инварианты текущих запросов сохраняются. Удалить устаревшие constructor overloads, которые позволяют тестам выбрать старую ветку.
4. Удалить оставшиеся тесты методов, удалённых вместе с исторической реализацией, после сопоставления с реестром. Unit-проверки общих helpers остаются при наличии актуального вызова. Сверить тесты отказов, повторных попыток, race, fencing, receipt/pin и транзакционные rollback сценарии.

**Зависит от** — шаг 6.

**Проверка** — после каждого среза `./gradlew testClasses :verifyBackendModuleGraph` и соответствующие тесты шагов 4–5. Full suite после всех срезов. Для запросов, которые изменялись, обязательно выполнить H2 и PostgreSQL сценарии. Поиск исторических портов и реализаций не находит живых consumers. Текущие REST и внутренний HTTP transport совместимы.

### Шаг 8 — Упростить mode-specific Spring-конфигурацию и закрепить архитектурные ограничения (high)

**Цель** — удалить enum, специальные условия и marker branches с сохранением точного набора действующих ролевых компонентов и защиты схемы.

**Файлы и области**

- `shared-kernel/.../WorkerExecutionMode.java` — удалить.
- `runtime-composition/.../bootstrap/WorkerSchemaRuntimeConfiguration.java`, `WorkerSchemaAdmission.java`, `WorkerSchemaMarkers.java`, `OwnedRunAdmissionConfiguration.java`, `RunModelCatalogConfiguration.java`.
- `standalone/.../bootstrap/ApplicationRoleComponentFilter.java`, `RuntimeSchedulingConfig.java`, `WorkerRuntimeConfiguration.java`, `OwnedRunApiConfiguration.java`, `OwnedGateAdmissionConfiguration.java`, `StandaloneBenchmarkConfiguration.java`, `StandaloneTakeoverConfiguration.java`, `StandaloneV2RunConfiguration.java`.
- `control-plane/.../bootstrap/ApiBenchmarkCommandConfiguration.java`, `ApiGateCommandConfiguration.java`, `ApiWorkerDrainConfiguration.java`, `api/ApiTakeoverConfiguration.java`, `WorkerModelCatalogClient.java`.
- `worker/.../bootstrap/WorkerAssistantExecutionConfiguration.java`, `WorkerBenchmarkReadConfiguration.java`, `WorkerBenchmarkRuntimeConfiguration.java`, `WorkerBenchmarkReportConfiguration.java`, `WorkerDrainConfiguration.java`, `WorkerGateConversationConfiguration.java`, `WorkerMetricOwnershipConfiguration.java`, `WorkerModelCatalogConfiguration.java`, `WorkerObservabilityConfiguration.java`, `WorkerOwnedDispatchConfiguration.java`, `WorkerProcessConfiguration.java`, `WorkerRuntimeTimersConfiguration.java`, `WorkerSettingsConfiguration.java`, `WorkerWakeConfiguration.java`, `WorkerWorkspaceCleanupConfiguration.java`, `WorkerWorkspacePreparationConfiguration.java`, `scheduler/WorkerSchedulerConfiguration.java` и соответствующие internal Worker controllers.
- Все оставшиеся `WorkerExecutionMode` consumers из актуального инвентаря, `backend/standalone/src/test/java/ru/hgd/sdlc/{ArchitectureTest,runtime/RuntimeArchitectureTest}.java`, `deploy/tests/verify-backend-jars.py`.

**Детали реализации**

1. Удалить mode-only условия, сохраняя актуальные ограничения по роли, наличию transport, фоновым задачам, scheduler feature flags и другим независимым условиям. Например, в `WorkerAssistantExecutionConfiguration.LocalExecution` и `WorkerBenchmarkReadConfiguration.LocalReads` текущее V2 условие сводится к `ApplicationRole.read(environment) != ApplicationRole.API`. У `OwnedRunAdmissionConfiguration.AdmissionRole` проверить, что актуальный V2 admission доступен также Worker в применимых контекстах. Не переносить исторические ограничения FOUNDATION в актуальную роль.
2. Сократить поля `ownedRuntime`/`workerSchema` в `ApplicationRoleComponentFilter`, сохранив запреты V2 на глобальные фоновые Run jobs и управление ролью. Удалить из фильтра и импортов ссылки на удалённые тестовые компоненты. Полную замену широкого scan оставить для следующего этапа.
3. `WorkerSchemaRuntimeConfiguration`: сделать обязательными `WorkerSchemaAdmission` и текущий Hibernate naming strategy метрик, а проверку `drop-first` — безусловной. Сохранить отказы по `hgsdlc.schema-migrate-only`, `hgsdlc.schema-target`, старому контексту `worker-v2-cutover`. Удалить `legacyDatabaseAdmission` и `migrationStarted()` только после подтверждения отсутствия потребителей. `schemaComplete` продолжает проверять актуальные хранимые маркеры `CUTOVER`, `SCHEMA`, `COMPATIBILITY`. Их имена принадлежат контракту существующей БД.
4. Удалить все условия enum, SpEL-константы, test-marker code и сам `WorkerExecutionMode.java`. Завершить удаление `legacy-timers` из конфигураций, default properties, scheduler receiver, условий сканирования компонентов, тестовых прямых конструкторов, настроек запуска и актуальных инструкций. Упростить `IdentityCommandRoleCondition` до ограничения по роли, исключить устаревшие DML по `schedule_leader` из Worker. Настройка `hgsdlc.scheduler.enabled` сохраняет семантику включения/отключения современной регистрации. При необходимости переименовать классы с `V2` в имени, которые обозначали временный режим (`StandaloneV2RunConfiguration`), обновив только относящиеся к ним импорты и проверки.
5. В ArchUnit/JAR verifier закрепить отсутствие исторических runtime-типов, переключателя режима, снятых Scheduler-регистраций и тестового ресурса в production, используя фактический инвентарь удалённых механизмов. Существующие проверки отсутствия тестовых fixtures в JAR, границ ролей, owner contracts и persistence сохранить. Строки `legacy`, `v2`, `foundation` в бизнес-данных и истории схемы оцениваются по их актуальному назначению.
6. Проверить роль-контексты на наличие нужных и отсутствие недопустимых beans, включая Control Plane без физических исполнителей / локальных owner readers, Worker без публичных административных endpoints и global scheduler, Standalone с локальным owner transport, единственной регистрацией `worker_solo` и SPA.

**Зависит от** — шаг 7.

**Проверка** — `./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest`, role contexts и `WorkerSchemaBootstrapTest`. Компиляция и тесты не требуют `WorkerExecutionMode` и удалённых типов. Сборка трёх JAR и `deploy/tests/verify-backend-jars.py` подтверждают отсутствие снятых runtime классов, marker/test resources в приложении и неизменность ролевой изоляции.

### Шаг 9 — Выполнить итоговую регрессию и завершить инвентаризацию (high)

**Цель** — подтвердить полную готовность единственной модели исполнения и отсутствие тестовых остатков снятых функций.

**Файлы и области**

- `backend/standalone/src/test/java/ru/hgd/sdlc/`, module suites и тесты миграций, `testing/e2e/README.md`, `testing/e2e/scripts/run-local.sh`, `deploy/tests/verify-backend-jars.py`, `.gitverse/workflows/ci.yml`.
- Журнал выполнения этого плана и итоговые критерии [плана оптимизации](../2026-12-18-performance-and-dead-code/plan.md).

**Детали реализации**

1. Выполнить общий backend suite и миграционный suite. Использовать Java 21, Docker PostgreSQL и нативный Linux runner для supervisor/lease сценариев, которые зависят от Linux. Для `OwnedStandaloneRuntimePostgresTest` требуется macOS с Docker. Зафиксировать реальные CI/локальные результаты, причины skips и классификацию каждого отказа. Обязательные suites должны иметь свежие JUnit XML без skips. CI gate проверяет путь `control-plane/build/test-results/test`, фактический запуск миграций, role tests, split HTTP, callback, Run Scheduler, PostgreSQL journal/recovery и межрепличные events; Linux gate выполняет Stop и predecessor fence с отдельными disposable БД и workspace.

   ```bash
   cd backend
   ./gradlew test :verifyBackendModuleGraph :standalone:postgresMigrationTest
   ./gradlew :control-plane:bootJar :worker:bootJar :standalone:bootJar
   ```

2. Проверить состав JAR по действующей CI схеме. Передать фактическое имя standalone JAR, единственный выбранный артефакт из `backend/standalone/build/libs/`, соответствующий сборке. Из корня репозитория:

   ```bash
   standalone_jars=(backend/standalone/build/libs/human-guided-sdlc-*.jar)
   python3 deploy/tests/verify-backend-jars.py --standalone-image \
     backend/control-plane/build/libs/hgsdlc-control-plane.jar \
     backend/worker/build/libs/hgsdlc-worker.jar \
     "${standalone_jars[0]}"
   ```

   Перед запуском проверки убедиться, что массив `standalone_jars` содержит ровно один актуальный артефакт (как в CI). Для проверки build commit использовать `HGSDLC_EXPECTED_BUILD_COMMIT` при наличии артефактов, собранных для конкретного SHA. Состав production changelog и хеши его файлов между тремя JAR совпадают.
3. Выполнить полный изолированный E2E из корня репозитория с настройками из README и действительным тестовым ключом шифрования:

   ```bash
   testing/e2e/scripts/run-local.sh
   ```

   Отдельно выполнить или подтвердить соответствующими существующими tests приёмочную матрицу актуального runtime:

   | Конфигурация | Обязательные сценарии |
   |---|---|
   | Standalone H2 | `ApiSmokeTest`, `WorkerRuntimeH2PersistenceTest`, `WorkerSchemaBootstrapTest`, `OwnedRuntimeH2IntegrationTest#httpRunContinuesThroughAcpCommandReworkAndApprovalThenStopsAnotherRun`, `StandaloneTestEnvironmentIntegrationTest#contextsKeepIdenticalUsersAndWorkerRegistrationsIsolatedAndRestartTheSameVolume`. Чистый старт, Run с ACP stub и командой, Gate/rework/continuation, Stop, REST/SSE и локальные owner-вызовы. |
   | Standalone PostgreSQL | `OwnedStandaloneRuntimePostgresTest#publicLaunchAndStopUseTheEmbeddedOwnerAndManagedProcess`, `#restartKeepsCurrentSchemaAndVolumeInADisposablePostgresDatabase` (macOS + Docker), `ClusterConfigurationMigrationPostgresTest#normalBootClearsMasterHistoryAndPreservesNewRunsOnRestart` и `#normalBootPreparesFreshDatabaseAndProtectsRunsCreatedAfterCutover`. Чистая установка, штатная миграция, повторный старт, существующий `worker_solo`, чтение новой V2 истории и метрик. |
   | Split PostgreSQL | `ApiRolePostgresTest`, `WorkerRolePostgresTest`, `WorkerSplitOwnerHttpPostgresTest#restrictedWorkerRunsGateResumeAndStopWithoutAdministrativeWritePrivileges`, `#apiWakesNetworkWorkerForLaunchAndStopWithoutPolling`, `#privateSchedulerTransportAcceptsOnePrScanOnTheRealWorkerRole`, `RunScheduleSchedulerPostgresTest`, `OwnedExternalGateCallbackPostgresTest`, `WorkerBenchmarkPostgresTest`, `WorkerOwnerIoPostgresTest`. Реальные role entry points, restricted grants, wake, owner workspace, callback, Assistant, Benchmark, Scheduler. `WorkerSplitOwnerHttpPostgresTest#workerCompletesAnAcceptedRunAfterControlPlaneStops` — остановка Control Plane во время уже принятого Run и подтверждение завершения Worker при доступной БД. |
   | Cluster 2×2 PostgreSQL | `WorkerSplitOwnerHttpPostgresTest#authenticatedApiRoutesToTwoOwnersAndRejectsRevokedAndUnavailableAccess`, `#apiAndWorkerReplacementPreserveCreatedRunAndOpenGate`, `PostgresNotificationReceiverTest#bothApiReplicasReceiveOnlyCommittedSignalsAndRecoverAfterListenerTermination`, `SchedulerJournalPostgresTest`, `SchedulerRecoveryPostgresTest`, `OwnedExternalGateCallbackPostgresTest#replacementAppliesTheAcceptedCallbackExactlyOnceAfterItsDeadline`. На изолированном стенде с двумя реальными API/Worker на одной кандидатной ревизии подтвердить concurrent admission, restart/смену incarnation, fencing, отсутствие двойного выполнения Scheduler, callback и SSE на обеих API, права. |
   | Native Linux | Linux CI `process-supervisor-linux`, `OwnedLinuxSupervisorStopPostgresTest` и `OwnedLinuxWorkerFencePostgresTest#replacementRemainsStartingUntilAnOperatorConfirmsTheExactPredecessor`, запуск с реальным supervisor и отдельной базой для каждого из этих suites. |

   На шаге 1 сопоставить указанные опорные методы с каждым сценарием матрицы и дополнить недостающие checks. Если тест переносится или удаляется, до изменения обновить CI-фильтр, XML gate и эту матрицу. Подтверждение полной кластерной приёмки записать с ревизией, конфигурацией изолированного стенда и фактическими результатами.

4. Повторить поиск по всем историческим переключателям, production портам, удалённым тестовым сервисам и укороченным changelog fixtures. Для каждого найденного остатка определить фактического потребителя и актуальное назначение. Удалить неиспользуемые тестовые классы, resources, imports, helpers, mocks, build/test параметры и упоминания в действующих инструкциях. Исторический журнал и миграционные данные продолжают документировать прежнюю модель.
5. Сверить итоговый список тестов с базой шага 1. Для каждого исчезнувшего исторического теста зафиксировать удаление снятого поведения или выполненный актуальный эквивалент. Отдельно указать число перенесённых, объединённых, удалённых и сохранённых сценариев. Проверить, что test-only implementations снятой бизнес-логики не остались под новым именем и в ручных unit fixtures. Записать результаты полного набора тестов с командами, временем и skips. Обновить статус шага 11 и ссылку на настоящий план в исходном плане оптимизации после подтверждения приёмки.

**Зависит от** — шаги 6–8.

**Проверка** — все позиции итоговых критериев готовы, решения об удалённых тестах подтверждены реестром и результаты исполнения зафиксированы. Проверки с Docker/Linux, не выполненные локально, проходят на соответствующих CI runners до завершения приёмки.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| Удаление тестовой копии бизнес-логики стирает важную регрессию | high | high | Реестр по тестовым методам и требованиям с обязательным переносом необходимых отрицательных сценариев и проверкой V2 эквивалента |
| Перенос всех старых тестов механически увеличивает suite и сохраняет ненужные сценарии | high | medium | Обоснованная классификация и удаление утверждений исключительно о LEGACY/FOUNDATION, слияние дублей, удаление всех тестовых реализаций снятых механизмов |
| Случайное удаление действующего контракта по имени `legacy` | high | high | Сверка актуальных требований и consumers, сохранение действующих V2 snapshots/receipts, удаление исторических данных согласно принятому контракту |
| Изменение профиля активирует фоновые задачи и создаёт flaky tests | high | high | Управляемый tick/часы, ожидание зафиксированного состояния, сценарии реальных фоновых задач отдельно, изолированные БД и workspace |
| Механическое снятие `@Conditional` приводит к недопустимому bean в API/Worker | medium | high | Сравнить текущие V2 role-contexts с итоговыми, сохранить role predicates, проверить JAR, ограниченные DB grants и routing |
| Удаление старых схем ломает применение master или повторный старт V2 | medium | high | Сохранить production history/checksums и необходимые migration fixtures, проверить чистую установку, schema admission и повторный старт с V2 данными |
| Старые тестовые реализации остаются доступными через прямой `new` или сканирование | high | medium | Инвентаризировать consumers, запретить снятые типы и marker в production, удалить старые classes/resources вместе с tests и провести финальный поиск |
| Удаление legacy scheduler нарушает локальные таймеры или ролевой допуск | medium | high | Проверить enabled/disabled конфигурации db-scheduler, сохранение heartbeat/queue и ограниченные Worker DB grants |
| Физическое I/O теряет связь с owner или транзакционным заказом | medium | high | Проверки accepted receipt/queue, commit/rollback, повтор после рестарта, смена incarnation/fence, остановка при недоступности owner |

## Критические точки

1. Шаг 1 определяет допустимое сокращение набора тестов. Объём миграции измеряется покрываемыми сценариями и судьбой тестовых реализаций. Сохранение исходного количества тестов не является целью.
2. Шаг 2 устраняет общий технический барьер: тесты должны получать изолированный актуальный контекст, корректный reset и авторизацию, действительный snapshot, зарегистрированного владельца и возможность вызвать действующий tick. Это условие переноса нескольких десятков suites.
3. Шаги 4–5 завершаются проверками действующих production-компонентов с эквивалентным покрытием. Крупные historical services перестают существовать в тестовом source set к завершению шага 6.
4. Шаг 6 — точка перехода всех нормальных тестов на единственную модель. Только после её подтверждения глобальные условия, marker и enum могут быть полностью удалены из production.
5. Шаг 8 завершает удаление режима, сохраняя актуальную schema admission, role isolation и boot behavior. Это входное условие для следующего архитектурного этапа — унификации Spring-композиции.
6. Заключительная приёмка требует PostgreSQL, корректных ролевых JAR и native Linux проверок. Наличие зелёного H2 suite само по себе недостаточно.

## Итоговые критерии готовности

- [ ] В production исходниках и JAR отсутствуют `WorkerExecutionMode`, `LegacyRunPreparation`, `LegacyRunWorkspaceCleanup`, `LegacyRunCreationWorkspace`, `LocalRunWorkspaceCleanup`, `LegacyExternalGateCallbackResolution`, `LegacyRuntimeMonitoring`, `AiNodeExecutionService.LegacyTransitions` и другие подтверждённые в инвентаре снятые runtime реализации.
- [ ] Runtime contexts тестов используют актуальную схему и модели, независимые DB/workspace fixtures, актуальный reset и сессии, связанные с текущей БД. `worker-fixture`, маркер `worker-execution-test-fixtures`, fallback к историческому runtime и выведенные профили отсутствуют.
- [ ] Исторические тестовые controllers, business services, configs, fixtures и тесты выведенных механизмов удалены. Реестр полностью закрыт с обоснованием каждого удаления или объединения и ссылками на выполненные актуальные тесты.
- [ ] Сохранены проверяемые контракты и негативные сценарии Run lifecycle, Gate, retry/rework/debug, Stop/recovery, cleanup, Assistant, Benchmark, Scheduler, auth и RBAC. Действующие unit и integration tests исполняют актуальные реализации.
- [ ] Production changesets и их checksums сохранены. Миграционные tests подтверждают действующий контракт чистого старта, schema admission, однократного перехода и повторного старта с актуальными V2 данными. История выведенных режимов может быть удалена. Текущий runtime отклоняет незавершённую схему и запрещённые настройки миграции.
- [ ] Legacy Scheduler registrations, leadership и `hgsdlc.scheduler.legacy-timers` удалены. `db-scheduler` проверен во всех ролях, режим disabled сохраняет локальные таймеры Worker и ролевые ограничения.
- [ ] `./gradlew test :verifyBackendModuleGraph` и `./gradlew :standalone:postgresMigrationTest` проходят. PostgreSQL CI gate и native Linux gate подтверждают выполнение обязательных текущих suites без пропусков. Standalone PostgreSQL на macOS подтверждён отдельно. Нет новых предупреждений компилятора, неожиданных skipped или скрытых failures.
- [ ] Все три bootJar собираются и проходят `deploy/tests/verify-backend-jars.py`, сохраняется единая production схема и ролевой состав артефактов, тестовых fixtures и снятых runtime типов в них нет.
- [ ] Проверены Standalone H2/PostgreSQL, split и кластерная матрица PostgreSQL. Ограничения owner scope и fencing, DB grants, публичные REST/SSE контракты и существующий локальный/удалённый транспорт подтверждены.
- [ ] Полный изолированный E2E `testing/e2e/scripts/run-local.sh` выполнен. Результаты всех отказов, пропусков, исправлений и целевых повторов документированы по правилам репозитория.
- [ ] Итоговое сравнение сценариев отражает число перенесённых, объединённых, удалённых и сохранённых тестов. Шаг 11 исходного плана оптимизации отмечен завершённым после приёмки.
