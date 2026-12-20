# План реализации

## Краткое резюме

Удалить `acp-process-sweep` и связанные с ним устаревшие настройки простоя ACP, сохранив подтверждаемое завершение процессов и повтор аварийной очистки. Оптимизировать `benchmark-report` так, чтобы Scheduler выбирал только завершённые бенчмарки, для которых ещё не обработана текущая версия данных. Доработки независимы и могут быть выполнены двумя последовательностями атомарных коммитов.

## Архитектурные решения

- **Жизненный цикл ACP.** `AcpProcessManager` хранит процессы текущей JVM по `runId`. Для Linux supervisor этот объект представляет управляемый запуск, а `acp_process_pid` — диагностический PID супервизора. `WorkerRunProcesses.Task` и launch tickets уже обеспечивают остановку процесса, его потомков и восстановление после падения worker. Поэтому план удаляет периодический обход ACP-реестра и опирается на завершение конкретной задачи.
- **Повтор аварийной очистки.** `acp-deferred-cleanup` сохраняет обработку отложенных остановок. В текущей параллельной работе по Final Judge появился `AcpProcessManager.retryPendingBenchmarkReleases()`, вызываемый из `AcpProcessSweeper`. Перед удалением Sweep перенести этот вызов в существующую задачу `acp-deferred-cleanup`, если изменения Final Judge к этому времени включены в ветку. Это сохраняет независимость двух доработок и единственное расписание повторной очистки.
- **Версия Benchmark Report.** Использовать существующую `benchmark_runs.resource_version`. В `BenchmarkRunCompletion.finishParentIfTerminal()` версия увеличивается при завершении бенчмарка, а в `BenchmarkJudgeRetry.retry()` — при возврате на оценку. Добавить nullable-поле `report_checked_resource_version`, которое фиксирует успешную проверку текущей версии данных, включая случай, когда новая версия отчёта не потребовалась.
- **Долговечный отбор кандидатов отчёта.** Scheduler выбирает только `COMPLETED`-запуски с отсутствующим или отстающим маркером проверки. PostgreSQL использует частичный индекс по этому условию. Запись отчёта и обновление маркера происходят в одной транзакции под действующим scheduler fence и блокировкой родительского Benchmark Run. Использовать версию данных вместо сравнения часов worker и Control Plane.
- **История отчётов.** Сохраняются существующие `version_no`, comparison snapshots, рекомендации и решения пользователя. Исторические Benchmark Run получают пустой маркер и один раз проходят проверку текущим алгоритмом. Если алгоритм рекомендаций изменится в будущем и потребует пересчёта истории, сброс маркера должен быть частью соответствующего изменения.

## Шаги реализации

### Шаг 1 — обеспечить очистку ACP-реестра по подтверждённому выходу (medium)

**Цель** — закрыть сценарии, для которых Sweep мог быть последней страховкой после физического завершения процесса.

**Файлы**

- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java` — проверить `registerStartedProcess()`, `stopPreparedProcess()`, `removeAndDestroy()` и `persistStopped()`. После подтверждённого физического выхода очистить регистрацию, состояние квоты и уведомить Run-очередь даже при ошибке записи диагностического статуса в БД либо `process.json`. Сейчас исключение из `recordStop` в `removeAndDestroy()` может прервать метод до `processes.remove()`.
- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessLauncher.java` — проверить порядок подтверждения выхода и закрытия транспорта. Отделить ошибку после доказанного выхода от ошибки физической остановки, если существующий контракт не позволяет это различить.
- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/WorkerRunProcesses.java` — использовать `Task.close()` и точные launch tickets как источник подтверждения. Проверить обработку ошибки cleanup callback после полученного `ExitEvidence`.
- `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/ManagedWorkerExecutionTest.java` — добавить регрессию отказа записи телеметрии после подтверждённого выхода. Проверить явный Stop, завершение у Shell/Gate и повторный Stop.

**Детали реализации**

1. Выполнить физический Stop через `AcpProcessLauncher` и подтвердить остановку соответствующего launch ticket.
2. При успешном подтверждении убрать только зарегистрированный экземпляр процесса и освободить соответствующую квоту. Для Judge использовать его действующий контракт резервирования до конца оценки.
3. Обновить телеметрию в БД и диагностический marker с прежней проверкой владельца. Ошибка телеметрии фиксируется в журнале и не должна сохранять занятый слот после доказанного выхода.
4. При неподтверждённом физическом выходе сохранить `unconfirmedStops`, launch ticket, квоту и запрет новых изменений workspace. В Linux supervisor режиме использовать существующий `WorkerRecycle` и восстановление предыдущего поколения.

**Зависит от** — нет зависимостей. Проверить актуальную версию менеджера с учётом параллельной унификации Final Judge.

**Проверка**

- `cd backend && ./gradlew :standalone:test --tests '*AcpProcessManagerTest' --tests '*ManagedWorkerExecutionTest' --tests '*WorkerRunStartAdmissionTest'`.
- На успешном выходе дерево процессов завершено, launch ticket снят, ACP-слот освобождён ровно один раз. При неопределённом исходе квота остаётся занятой, повторный запуск с тем же workspace заблокирован.

### Шаг 2 — перенести аварийные повторы и удалить ACP Process Sweep (medium)

**Цель** — убрать периодический обход устаревших ACP-записей, сохранив конкретные операции повторной очистки после ошибок.

**Файлы**

- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessSweeper.java` — удалить класс. Перед удалением перенести активный вызов `retryPendingBenchmarkReleases()`, если параллельная реализация Final Judge использует его здесь.
- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpDeferredCleanup.java` — при необходимости добавить небольшой обработчик существующей задачи, который вызывает `AcpProcessLauncher.retryDeferredCleanup()` и `AcpProcessManager.retryPendingBenchmarkReleases()` независимо друг от друга. Поместить его в тот же пакет, чтобы избежать циклической зависимости launcher от manager.
- `backend/runtime-composition/src/main/java/ru/hgd/sdlc/bootstrap/scheduling/SystemJobs.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/worker/WorkerSystemJobs.java`, `backend/worker/src/main/java/ru/hgd/sdlc/bootstrap/WorkerRuntimeTimersConfiguration.java` — удалить определение, регистрацию и bean Sweep. Привязать существующий `ACP_DEFERRED_CLEANUP` к объединённому обработчику аварийного повтора.
- `backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java` — удалить `sweepProcess()`, `sweepProcessLocked()`, `removeSweptProcess()` и `suspendIdle()` с их устаревшими вспомогательными аргументами. Удалить `trackedProcesses()`, если после переноса тестов он больше нигде не нужен. Существующая проверка capacity и точная проверка владельца при закрытии процесса продолжают защищать активные исполнения.
- `backend/modules/orchestration/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpProcessLifecyclePort.java` — убрать неиспользуемый контракт `suspendIdle()`.
- `frontend/src/domains/platform/settings/model/systemJobs.ts` и `frontend/src/shared/i18n/locales/{ru,en}.json` — удалить джобу из интерфейса и оба перевода `acp-process-sweep`.
- `backend/worker/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessSweeperTest.java`, `backend/worker/src/test/java/ru/hgd/sdlc/leakrepro/AcpDeadProcessEntryRetainedLeakReproTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManagerTest.java` — заменить тесты искусственно простаивающего ACP проверками нового жизненного цикла из шага 1. Сохранить регрессии неподтверждённого завершения и потери записи после аварии.
- `backend/runtime-composition/src/test/java/ru/hgd/sdlc/bootstrap/scheduling/JobRegistryTest.java` — использовать `ACP_DEFERRED_CLEANUP` либо локальное тестовое определение для проверки универсального реестра таймеров.
- Обновить точные перечни задач и bean в `StandaloneCompositionContractTest`, `WorkerRoleContextTest`, `ApiRoleContextTest`, `RoleCompositionInventoryTest`, `OwnedStandaloneRuntimePostgresTest`, `WorkerAssistantRoleContextTest`, `WorkerRolePostgresTest`.

**Детали реализации**

В результате остаётся один существующий периодический обработчик повторной остановки. Если в ветке присутствует очередь `pendingJudgeReleases`, она обслуживается с той же периодичностью и соблюдает подтверждение выхода перед освобождением Benchmark-слота. Проверить, что сбой одной очереди повторов не мешает вызову второй.

**Зависит от** — шаг 1. При включённых изменениях Final Judge перенос его аварийного повтора входит в этот же шаг.

**Проверка**

- `cd backend && ./gradlew :runtime-composition:test :worker:test --tests '*WorkerAssistantRoleContextTest' --tests '*WorkerRolePostgresTest' :standalone:test --tests '*StandaloneCompositionContractTest' --tests '*WorkerRoleContextTest' --tests '*ApiRoleContextTest' --tests '*OwnedStandaloneRuntimePostgresTest' --tests '*AcpCapacityAdmissionTest'`.
- На Worker и Standalone отсутствует регистрация `acp-process-sweep`, присутствует `acp-deferred-cleanup`. Проверить восстановление квоты после отложенной остановки Final Judge при наличии нового обработчика.
- `rg -n 'AcpProcessSweeper|ACP_PROCESS_SWEEP|acp-process-sweep|sweepStaleProcesses' backend frontend/src` — старые ссылки в рабочем коде устранены.

### Шаг 3 — удалить устаревшие настройки простоя и обновить документацию (medium)

**Цель** — убрать настройки, которые после шага 2 не управляют исполнением.

**Файлы**

- `backend/modules/runtime-settings/src/main/java/ru/hgd/sdlc/application/settings/{SettingsService,RuntimeSettingsAssembler,SettingsNormalizer,SystemSettingStore,OperationalSettingsReader}.java`, `command/UpdateRuntimeSettingsCommand.java` — удалить активное чтение, валидацию и запись `runtime.acp_idle_timeout_seconds`, `runtime.acp_gate_idle_timeout_seconds`, включая перегрузки методов и компоненты записи RuntimeSettings.
- `backend/control-plane/src/main/java/ru/hgd/sdlc/adapters/rest/settings/{SettingsController,SettingsRestMapper}.java` — убрать поля из действующего ответа и отображения. Принимать прежние поля запроса как устаревшие игнорируемые атрибуты на период совместимого обновления клиентов.
- `backend/worker/src/main/java/ru/hgd/sdlc/application/assistant/service/AdminPageContextResolver.java` — убрать устаревшее описание ACP idle timeout из контекста Assistant.
- `frontend/src/domains/platform/settings/{ui/RuntimeSettingsSection.tsx,api/settingsApi.ts,lib/settingsDefaults.ts,model/types.ts}`, `frontend/src/shared/i18n/locales/{ru,en}.json` — убрать поле, значения по умолчанию, DTO и переводы ACP idle timeout.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java` и зависимые тесты REST и RuntimeSettings — обновить проверки контракта, сохранив тесты AI timeout и ACP capacity limits.
- `docs/spec/execution/acp_runtime.md`, `docs/user-guide/reference/runtime-settings.md`, `backend/worker/src/main/resources/assistant/skills/run-status-triage.md` — описать завершение по `launchId`, lifecycle тика и действующую аварийную очистку; убрать рекомендации, основанные на старом таймере простоя.

**Детали реализации**

Обе настройки являются историческими строками `system_settings`. Для совместимого обновления оставить существующие значения в БД как инертные записи и прекратить их использование новым runtime. Для исторических Run сохранить возможность чтения `SUSPENDED`. Продолжать использовать `resource_version`, ACP PID, статус процесса и диагностические маркеры для их действующих задач.

**Зависит от** — шаг 2.

**Проверка**

- `cd backend && ./gradlew :standalone:test --tests '*SettingsServiceTest' --tests '*SettingsControllerTest' --tests '*SettingsRestMapperTest' --tests '*AcpCapacitySettingsTest'`.
- `cd frontend && npm test && npm run typecheck && npm run lint`.
- В Runtime отсутствует настройка ACP idle timeout. `runtime.ai_timeout_seconds`, `runtime.assistant_turn_timeout_seconds` и действующие лимиты процессов сохраняют рабочую семантику.

### Шаг 4 — добавить долговечный маркер проверки Benchmark Report (low)

**Цель** — подготовить индексируемый отбор только нуждающихся в проверке отчётов.

**Файлы**

- `backend/database-schema/src/main/resources/db/changelog/156-benchmark-report-revision.sql` (следующий свободный номер на момент реализации) — добавить поле `report_checked_resource_version` в `benchmark_runs` и PostgreSQL partial index.
- `backend/database-schema/src/main/resources/db/changelog/db.changelog-master.yaml` — подключить новую миграцию.
- `backend/modules/evaluation/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkRunCompletion.java`, `backend/modules/evaluation/workflow/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkJudgeRetry.java`, `backend/modules/evaluation/execution/src/main/java/ru/hgd/sdlc/application/benchmark/OwnedBenchmarkJudgeRepository.java` — зафиксировать проверками существующий контракт версий. Все текущие production-изменения результатов оценок происходят при `RUNNING`, после чего `finishParentIfTerminal()` увеличивает версию и переводит родителя в `COMPLETED`. При purge исходного Run `RunCleanupTxService` изменяет сведения о доступности кейса, а сохранённые результаты оценок остаются историческими данными отчёта.
- `deploy/k8s/worker-postgres.sql` — сверить гранты, чтобы worker, как и сейчас, менял статус/версию Benchmark Run, а маркер отчёта записывал Control Plane.

**Детали реализации**

```sql
ALTER TABLE benchmark_runs ADD COLUMN report_checked_resource_version BIGINT;

-- PostgreSQL changeset
CREATE INDEX idx_benchmark_report_pending ON benchmark_runs(id)
WHERE status = 'COMPLETED'
  AND (report_checked_resource_version IS NULL
       OR report_checked_resource_version <> resource_version);
```

Для H2 использовать общий changeset для nullable-колонки; PostgreSQL-индекс оформить отдельным changeset с `dbms:postgresql`. Маркер первоначально `NULL` у всех существующих запусков. Они проверяются один раз без искусственной генерации новых версий отчёта. Сравнение версий не зависит от момента создания snapshot или синхронизации часов.

**Зависит от** — нет зависимостей от ACP.

**Проверка**

- Миграция проходит на H2 и PostgreSQL с историческими snapshot, включая завершённые бенчмарки без snapshot.
- Проверка ролевых прав подтверждает запись маркера через API/Standalone, worker продолжает выполнять существующий `UPDATE status, finished_at, resource_version`.

### Шаг 5 — изменить выборку и транзакцию публикации отчёта (medium)

**Цель** — исключить повторное чтение, расчёт и блокировку неизменившихся отчётов.

**Файлы**

- `backend/modules/evaluation/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkReportPublication.java` — заменить выборку всех `COMPLETED` в `publishFenced()` на выборку кандидатов по маркеру. Под блокировкой родителя повторно проверить статус и версию; после успешного сравнения обновить маркер независимо от создания snapshot.
- `backend/control-plane/src/main/java/ru/hgd/sdlc/bootstrap/ApiSchedulerDomainConfiguration.java` — сохранить вызов отчёта через `invocation.transaction(...)`. Показатели job summary отражают количество обработанных кандидатов.
- `backend/standalone/src/test/java/ru/hgd/sdlc/application/benchmark/WorkerBenchmarkReportPostgresTest.java`, `backend/worker/src/test/java/ru/hgd/sdlc/bootstrap/WorkerRolePostgresTest.java` — расширить проверки реального Scheduler, версий, ролевых границ и повторной оценки.

**Детали реализации**

Выбирать пакетами (например, 100 записей) с keyset-пагинацией по `id`:

```sql
SELECT id
FROM benchmark_runs
WHERE status = 'COMPLETED'
  AND (report_checked_resource_version IS NULL
       OR report_checked_resource_version <> resource_version)
  AND id > :after_id
ORDER BY id
LIMIT :page_size;
```

Для первой страницы условие по курсору отсутствует. Обходить найденные страницы с продвижением курсора даже после ошибки отдельного отчёта, чтобы повреждённый бенчмарк не блокировал последующие записи. Следующий вызов Scheduler повторяет только ещё необработанные кандидаты.

Внутри `PublicationFence.commit()`:

1. Заблокировать `benchmark_runs` по ID и прочитать `status`, `resource_version`, `report_checked_resource_version`.
2. Повторно проверить, что запуск завершён и текущая версия ещё требует проверки. Удалённый либо переведённый на retry запуск пропустить.
3. Выполнить существующий расчёт `compareCurrentReport()` для актуальных данных под уже полученной блокировкой. Вынести вычисление из участка получения блокировки так, чтобы scheduler и явная проверка использовали общую логику. Сохранить правило отбора последней попытки каждого кейса, при котором INVALID или INTERRUPTED после VALID исключает прежний результат.
4. Если расчёт прошёл успешно, записать `report_checked_resource_version = resource_version`, даже если сравнение совпало с последним snapshot и состав новой версии не потребовался. Использовать условный `UPDATE` под той же блокировкой и проверить одну обновлённую строку. Бизнес-версия при записи служебного маркера сохраняет прежнее значение.
5. При несовместимых схемах, исключении SQL или потере scheduler lease транзакция откатывает и snapshot, и маркер. Запуск остаётся кандидатом на повторную обработку.

Метод `compareIfChanged(UUID)` сохраняет явную проверку одного запуска по ID и актуализирует маркер после её успеха. Для scheduler-пути нужен ранний отказ по уже обработанной версии. Это позволяет сохранить действующие тесты ручного сравнения, включая сценарии прямой тестовой модификации оценок.

В существующем `globalSchedulerPublishesBothOwnersOnceAndNextInvocationPublishesTheNextVersion()` тест прямо добавляет попытку в завершённый Benchmark Run через SQL. Обновить подготовку этого сценария до реального состояния production-повтора (через `BenchmarkJudgeRetry` и повторное завершение либо эквивалентные транзакции с увеличением родительской версии), сохранив проверку публикации v2 и coverage. Тесты потери scheduler lease проверяют запись результата и маркера при наличии кандидата. Пустая очередь должна возвращать нулевой summary; защита самой scheduler invocation проверяется её существующим executor/fence.

**Зависит от** — шаг 4.

**Проверка**

- Два конкурентных глобальных Publisher создают один snapshot и один служебный маркер.
- Следующий вызов на неизменённых данных получает `processed=0` и не входит в `PublicationFence.commit()` для обработанных Run.
- Повтор Judge с новой VALID-оценкой, INVALID/INTERRUPTED после VALID и повтор с тем же содержимым корректно создаёт обновлённый отчёт либо отмечает завершённую проверку без лишней версии.
- Проверить SQL-план PostgreSQL на базе с большой историей через `EXPLAIN (ANALYZE, BUFFERS)`: отбор через `idx_benchmark_report_pending`, без блокировки и чтения полных данных обработанных отчётов.
- `cd backend && ./gradlew :standalone:test --tests '*WorkerBenchmarkReportPostgresTest' --tests '*WorkerBenchmarkPostgresTest' --tests '*OwnedBenchmarkEvidenceServiceTest' :worker:test --tests '*WorkerRolePostgresTest'`.

### Шаг 6 — регрессионная проверка обеих доработок (medium)

**Цель** — подтвердить корректность завершения процессов и публикации отчётов на обычном и распределённом runtime.

**Файлы**

- `backend/standalone/src/test/java/ru/hgd/sdlc/bootstrap/OwnedLinuxSupervisorStopPostgresTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/LinuxSubreaperProcessLauncherTest.java`, `backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/shared/ManagedWorkerExecutionTest.java` — проверить физическое завершение ACP-дерева в доступной платформенной конфигурации.
- `docs/user-guide/benchmarks/benchmark-runs.md` — указать, что отчёт обновляется после завершения бенчмарка и повторной оценки текущей версии данных.

**Детали реализации**

| Сценарий | Критерий |
|---|---|
| Run `AI → AI → Shell → Gate` | Supervisor завершён, launch tickets и реестр ACP очищены в пределах тика без обращения к удалённой джобе. |
| Timeout, Stop, EOF или потеря JVM | Supervisor выполняет очистку; при отсутствии подтверждения сохраняется защита workspace и активируется действующий recovery. |
| Deferred cleanup Assistant, model probe и Judge | Подтверждённые остановки освобождают квоту через существующую аварийную джобу, ошибки остаются доступными для повтора. |
| Исторические завершённые бенчмарки | Первоначальная проверка обрабатывает их пакетами, следующие вызовы исключают обработанные версии. История snapshot и решения пользователя сохраняются. |
| Бенчмарк с ошибкой отчёта, затем другой готовый бенчмарк | Второй отчёт строится в том же обходе. Маркер первого не продвигается до успешного расчёта. |
| Retry конкурентно с публикацией | Блокировка родителя и scheduler fence сохраняют атомарность, следующая версия данных становится кандидатом независимо от результата прежней попытки. |

**Зависит от** — шаги 1–5.

**Проверка**

- `cd backend && ./gradlew test`.
- `cd frontend && npm test && npm run typecheck && npm run lint`.
- Выполнить PostgreSQL migration tests через `cd backend && ./gradlew :standalone:postgresMigrationTest` в среде с Docker. Проверку физического Linux supervisor выполнить на Linux, локальную managed-process проверку на macOS. Отметить недоступные платформенные сценарии.

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|---|---|---|---|
| Отказ после подтверждённой остановки оставляет запись ACP в памяти | med | high | Отделить освобождение физической квоты от записи диагностического состояния и добавить тест с ошибкой телеметрии. |
| Удаление sweep одновременно с внедрением повторов освобождения Judge | high | high | Перенести `pendingJudgeReleases` в существующий deferred cleanup в том же коммите. |
| Публикация помечает устаревшую версию при параллельном retry | med | high | Повторный отбор под `FOR UPDATE`, условный маркер и scheduler fence в одной транзакции. |
| Очередь отчётов не продвигается из-за ошибочных кандидатов | med | med | Keyset-пагинация с продвижением после каждой записи, отдельный rollback на ошибке. |
| Исторические отчёты требуют однократного большого обхода | med | med | Nullable-маркер, обработка пакетами, существующее идемпотентное сравнение snapshot. |
| Редкое изменение отчётных данных при неизменной версии родителя | low | high | Проверить все production-пути записи оценок; изменения после `COMPLETED` должны увеличивать родительскую версию или явно инвалидировать маркер. |

## Критические точки

- Перед удалением Sweep устранить зависимость освобождения зарегистрированного процесса от успешности диагностической записи, не ослабляя подтверждение выхода.
- Сохранить обработку всех активных очередей аварийной очистки, включая очередь Final Judge из параллельной доработки.
- У Benchmark Report маркер означает успешно проверенную версию входных данных, а `version_no` snapshot — собственную версию отчёта. Эти две версии имеют разные назначения.
- Блокировка родительского Benchmark Run и запись маркера выполняются под тем же scheduler fence, что публикация snapshot и рекомендации.

## Итоговые критерии готовности

- [x] `acp-process-sweep` удалён из backend, реестра фоновых задач и UI.
- [x] Штатное и аварийное завершение процессов подтверждается supervisor и launch tickets; квота освобождается только после подтверждения.
- [x] Все необходимые deferred cleanup callbacks и повтор освобождения слотов выполняются через существующий `acp-deferred-cleanup`.
- [x] Устаревшие поля ACP idle timeout выведены из активного Runtime API и UI; таймауты AI/Assistant и capacity limits работают.
- [x] Неизменившийся отчёт Benchmark не выбирается и не блокируется на очередном периодическом вызове.
- [x] Исторические отчёты и повторные оценки обрабатываются с сохранением snapshot, рекомендаций и решений пользователя.
- [x] При сбое или потере scheduler lease отчёт и служебный маркер откатываются атомарно.
- [x] Backend, frontend, проверка типов, lint и доступные платформенные и миграционные тесты проходят без новых ошибок.


## Результаты проверки

- Полный `./gradlew --offline test :standalone:postgresMigrationTest --continue`: 4431 backend-тест, 36 пропущено, одно падение тестовой фикстуры `AcpProcessManagerTest` (в следующем Run отсутствовал статус `QUEUED`). После исправления контрольный прогон прошёл: 156 Standalone-тестов (2 Linux-only пропущены) и 161 Worker-тест без падений.
- `WorkerBenchmarkReportPostgresTest`: 29 тестов прошли, включая конкурентную публикацию, повтор Judge, откат маркера и использование частичного индекса на 10 000 проверенных Run. H2-тест перехода со старой схемы прошёл.
- `postgresMigrationTest`: 19 тестов прошли.
- `npm test && npm run typecheck && npm run lint`: 2692 теста прошли, 4 пропущены, TypeScript и ESLint прошли, 19 предупреждений ESLint.
- Сборка трёх backend JAR, `verifyBackendModuleGraph` и `deploy/tests/verify-backend-jars.py` прошли. Проверка состава ролей в режиме `HGSDLC_CAPTURE_ROLE_INVENTORY=true` прошла.
- Linux-only сценарии физической остановки supervisor пропущены на macOS. Доступные managed-process проверки на macOS прошли.
