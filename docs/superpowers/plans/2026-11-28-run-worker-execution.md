# Assigned Run Worker Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Исполнение Run только закреплённым worker с устойчивыми командами Gate, корректными ACP-ходами, Stop и восстановлением.

**Architecture:** API сохраняет входы и решения в общей БД. Владелец Run подбирает свои операции через единый dispatcher, удерживая локальный слот до завершения тика и процессов. Транзакции короткие; внешние эффекты имеют явный intent и проверяемый либо неизвестный результат.

**Tech Stack:** Java 21, Spring Boot, JPA/Liquibase, PostgreSQL, React/TypeScript, Vitest, Playwright, Linux process supervisor.

**Spec:** [Полный проект и последовательности S1–S8, H1–H9](/Users/nick/IdeaProjects/hgsdlc/docs/superpowers/specs/2026-11-28-run-worker-execution-design.md).

## Global Constraints

- Основной код и миграции пока не менять: этот план предназначен для отдельного последующего выполнения по запросу пользователя.
- «БД общая. При создании Run получает конкретный worker_id, который сохраняется весь срок жизни Run.»
- «Внутри назначенного worker у одного Run в каждый момент один исполняющийся тик.»
- «До готовности сессии Run остаётся QUEUED.»
- «Только после сохранения отправляется промпт.»
- «CANCELLED фиксируется после остановки исполнителя.»
- «Ответ должен сохраниться. Новый ход того же Run начинается после завершения прежнего исполнения.»
- Java 21; frontend locales RU/EN синхронны; architecture boundaries сохраняются; регрессионный E2E запускается только через `e2e/scripts/run-local.sh`.
- Не создавать screenshots, screen recordings и visual evidence. UI-проверка описывается текстом.

## Review Focus

- Падение между OS spawn и регистрацией PID: остаток находится по containment/token, новый ход не идёт поверх него. Тест задачи 3.
- STOPPING после полного файлового этапа, но перед commit результата: поздний callback не возобновляет Run. Тесты задач 2 и 5.
- Новое сообщение без смены phase Gate: старое решение получает конфликт, два независимых сообщения сохраняются. Тесты задачи 4.
- Уточнение isolated-попытки: resume имеет приоритет над newSession, номер попытки/checkpoint сохраняется. Тест задачи 3.
- Live-файл изменён при тех же base/head SHA: исторический snippet не привязывается к новым строкам, решение требует нового context. Тесты задач 4 и 6.

## Проверено при проектировании

Исследован HEAD `8c63d0349703325a1c5160e1beeb89ec57939f0c`, рабочее дерево исходного кода было чистым. Проверки ниже — существующие тесты текущего поведения, а не доказательство будущего распределённого runtime.

```bash
cd /Users/nick/IdeaProjects/hgsdlc/backend
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew test -PskipFrontend=true --offline \
  --init-script /private/tmp/hgsdlc-run-design-test.gradle \
  --tests 'ru.hgd.sdlc.application.execution.service.GateReviewConcurrencyTest' \
  --tests 'ru.hgd.sdlc.application.execution.service.GateReviewFinalizationTest' \
  --tests 'ru.hgd.sdlc.application.execution.service.QueuedRunDispatchTest' \
  --tests 'ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest'
```

Результат: **78 passed, 0 failed, 0 skipped**: concurrency 6, finalization 52, dispatch 15, bootstrap 5. Temporary init script меняет только destination отчётов на `/private/tmp/hgsdlc-run-design-tests/`, чтобы проверки из других задач не перезаписали результаты в общем build directory. Для обычного повтора параметр `--init-script` можно опустить. Первый запуск без доступа к пользовательскому Gradle cache остановился на wrapper lock; разрешённый запуск с локальным кэшем прошёл.

Frontend:

```bash
cd /Users/nick/IdeaProjects/hgsdlc/frontend
npm test -- src/domains/runtime/gate/hooks/gateHooks.test.tsx \
  src/domains/runtime/gate/gateDomain.test.ts \
  src/domains/runtime/gate/ui/gatePanels.test.tsx
```

Результат: **270 passed, 0 failed** в трёх файлах (hooks 111, model/API 21, UI 138). Полная backend suite, frontend typecheck/lint и E2E в рамках проектирования не запускались.

HTML-документ упакован в один автономный файл и проверен локальным headless-браузером без screenshots: пять основных веток раскрываются; два state machine переключаются независимо; два варианта попадают в Respond; desktop 1440 px и mobile 390 px без переполнения/обрезанных mockups; JavaScript errors отсутствуют. У pack нет ошибок; девять предупреждений относятся к известному общему поиску `data-state` между двумя разными machines. Browser-проверка подтвердила корректную область каждого machine. Встроены только шесть перечисленных pack исходных файлов, secrets не включены.

---

## Task 1: Долговечные операции и неизменный владелец

**Files (от корня `/Users/nick/IdeaProjects/hgsdlc`):**

- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunOperationEntity.java`, `OperationKind.java`, `OperationStatus.java` в том же пакете.
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunOperationRepository.java`.
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunOperationJpaRepository.java`, `RunOperationRepositoryImpl.java`.
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerIdentity.java`, `RunWorkTx.java`.
- Modify: `RunEntity.java`, `RunStatus.java`, `RunStateTxService.java`, `ExecutionRunRepository.java`, `RunJpaRepository.java`, `RunRepositoryImpl.java` в существующих пакетах execution.
- Future migration: `backend/src/main/resources/db/changelog/136-assigned-run-execution.sql` и `db.changelog-master.yaml`; номер заново проверить перед реализацией, сейчас 135 занят identity-links.
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AssignedRunOwnershipPostgresTest.java`.

**Interfaces:**

- Produces: `record WorkerIdentity(String workerId, UUID bootId)`; stable ID из конфигурации с ЦОД/StatefulSet/ordinal, boot ID на JVM.
- Produces: `record WorkToken(UUID runId, UUID operationId, String workerId, UUID workerBootId, UUID tickId)`.
- Produces: `List<UUID> RunWorkTx.findRunnableIds(String workerId, int limit)`, `boolean isAssignedTo(UUID runId, String workerId)`, `Work beginNextWork(UUID runId, WorkerIdentity self, UUID tickId)`; `Work` содержит token, kind и immutable input.
- Produces: operation read model `OperationView(id,status,inputHash,result,error)` для последующего status API.

- [ ] Написать `AssignedRunOwnershipPostgresTest`: два application contexts, одна PostgreSQL, разные workspace roots; foreign-owner dispatch/recovery дают ноль mutations; `worker_id` неизменен; два STARTING root work у Run запрещены; PENDING рядом с DRAINING разрешён; prompt children не считаются конкурентными root work.
- [ ] Выполнить `cd backend && ./gradlew test --tests '*AssignedRunOwnershipPostgresTest' -PskipFrontend=true`; до реализации ожидается отсутствие контрактов/провал assertions.
- [ ] Добавить поля/operation repository и `RunWorkTx` по §3 спецификации. Использовать существующие session/base SHA/version поля. Миграции должны работать в local H2 и PostgreSQL; PG-specific constraints проверять на PostgreSQL.
- [ ] Повторить focused test: все assertions проходят, Docker-тесты действительно исполнены, а не silently skipped.
- [ ] Commit: `feat(runtime): persist assigned worker and run operations`.

## Task 2: Единый dispatcher и отдельная подготовка workspace

**Files:**

- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AssignedRunDispatcher.java`, `RunExecutionRegistry.java`, `RunWorker.java`.
- Modify: `RuntimeCommandService.java`, `RunLifecycleService.java`, `RunWorkspaceBootstrap.java`, `RunCreationFacade.java`, `AcpCapacityScheduler.java`, `RunUserFileService.java`.
- Modify: `RunWorkTx.java` и operation persistence из задачи 1.
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AssignedRunDispatchTest.java`, `WorkspacePreparationRecoveryTest.java`; сохранить существующие Queue/Bootstrap tests.

**Interfaces:**

- Consumes: contracts задачи 1.
- Produces: `void AssignedRunDispatcher.tryDispatch(UUID runId)` для timer и всех немедленных wakeups.
- Produces: `Slot RunExecutionRegistry.tryReserve(UUID runId)`, `markJavaBodyDone(Slot)`, `releaseUnstarted(Slot)`, `releaseConfirmed(UUID runId)`; Slot содержит tick UUID и cancellation token.
- Produces: `PreparationResult RunWorkTx.commitWorkspaceReady(WorkToken token, WorkspaceManifest manifest)`; manifest содержит input hash, readiness files и map repo→branch/base SHA.

- [ ] Написать тесты S1/S6: CREATED весь checkout; поздний ready не перезаписывает STOPPING; оба исхода потерянного commit; remote HEAD сдвинут, retry использует сохранённый manifest; event+timer, inline executor, rejection и queued task дают один slot.
- [ ] Запустить `./gradlew test --tests '*AssignedRunDispatchTest' --tests '*WorkspacePreparationRecoveryTest' -PskipFrontend=true`; ожидать провал новых контрактов.
- [ ] Реализовать §7.1–7.2, в create-TX сохранять launch files как DB bytes/blob references. Удалить локальный старт из API; `afterCommit` оставляет только wakeup. Статусы/SHA/ready/hash/result фиксируются одной TX; .git directory не заменяет readiness.
- [ ] Повторить focused tests вместе с `QueuedRunDispatchTest` и `RunWorkspaceBootstrapTest`.
- [ ] Commit: `feat(runtime): separate workspace preparation from queued execution`.

## Task 3: ACP-ход, раннее сохранение сессии и Clarification

**Files:**

- Modify: `AcpRuntimePort.java`, `AcpRuntimeAdapter.java`, `AcpProcessManager.java`, `AcpProcessLauncher.java`, `AcpProcessSweeper.java`, `AiNodeExecutionService.java`, `RunStepService.java`, `NodeExecutionTxService.java`, `GateTxService.java`, `GateKind.java`.
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/OwnedProcessSupervisorPort.java`.
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/OwnedProcessSupervisor.java` и `deploy/runtime/owned-process-launcher.sh`; launcher contract должен предусмотреть Linux containment до exec, а не только запись PID после initialize.
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AcpSpanLifecycleTest.java`, `AiClarificationContinuationTest.java`; `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/OwnedProcessRecoveryLinuxTest.java`.

**Interfaces:**

- Consumes: Work/WorkToken/Slot и `RunWorkTx` задач 1–2.
- Produces: `OwnedProcess openOwnedProcess(WorkToken token, ProcessConfig config, Cancellation cancel)`, `OpenSession openOrLoadSession(OwnedProcess process, SessionChoice choice, AttemptContext context, Cancellation cancel)`.
- Produces: `PromptPermit RunWorkTx.beginInvocation(WorkToken token, AttemptPlan plan, OpenSession session)`, `void commitAiOutcome(WorkToken token, UUID invocationId, AiOutcome outcome)`.
- Produces: supervisor `stopAllOwnedExecutionProcesses(UUID runId)`, `boolean confirmEmpty(UUID runId)`, `void reconcilePreviousBootsAndUntrackedLaunches(WorkerIdentity self)`.
- Produces: `AiOutcome` имеет SUCCESS/CLARIFICATION_REQUIRED, question ID/text; `SessionChoice` сначала проверяет resume незавершённой попытки, затем режим Run.

- [ ] Написать тесты основной таблицы §4 и S2–S4: prompt невозможен до commit; session ID у всех attempts; isolated E1/S1 E2/S2; shared E1/E2/S; answer того же E2; STARTING timeout; thread done при живом child; hard crash до DB PID; PID reuse и current tick не убиваются; несовместимый MCP envelope отклоняется.
- [ ] Запустить `./gradlew test --tests '*AcpSpanLifecycleTest' --tests '*AiClarificationContinuationTest' --tests '*OwnedProcessRecoveryLinuxTest' -PskipFrontend=true`; Linux/process часть запускать в целевом Linux-окружении, не объявлять macOS skip успехом.
- [ ] Разделить open session и prompt; сохранить permit как в §7.3. Manager владеет процессом span, registry держит Run до confirmed cleanup. Реализовать portable завершённый clarification outcome; ephemeral незавершённый RPC не считать resume. Сохранить существующий completion barrier. Отключить скрытый restart/replay при неподтверждённом эффекте.
- [ ] Повторить focused tests и существующие `AcpProcessManagerTest`, `AcpProcessLauncherTest`, `AcpProcessSweeperTest`, `AiNodeExecutionServiceTest`; отдельно проверить real-provider persistence/load на pinned версиях без сохранения секретов.
- [ ] Commit: `feat(acp): scope agent processes to durable ai spans`.

## Task 4: Принятие Gate-действий и версии контекста

**Files:**

- Modify: `GateDecisionService.java`, `GateReviewService.java`, `GateReviewFinalizationService.java`, `GateReviewRequestReceiptService.java`, `GateFinalizationIntent.java`, `GateReviewCommentService.java`, `GateReworkInstructionService.java`, `GateReviewInstructionBuilder.java`, `RunStateTxService.java`, `GateInstanceJpaRepository.java`.
- Modify: `RuntimeController.java`, `GateReviewController.java`, `ReworkGateCommand.java`, `StartGateReviewCommand.java`, `SubmitGateReviewDecisionCommand.java`, `CreateGateReviewCommentCommand.java`, `GateReviewCommentEntity.java` и REST mappers.
- Modify: `RunWorkTx.java`, operation API/query в existing runtime adapters.
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/MultiPodGateCommandPostgresTest.java`, `GateDecisionContextPostgresTest.java`; расширить `GateReviewConcurrencyTest.java`.

**Interfaces:**

- Consumes: operation/dispatcher/supervisor contracts задач 1–3.
- Produces: `AcceptedOperation acceptGateCommand(UUID gateId, GateCommand command, RequestKey key, User actor)`; результат неизменен, содержит operation UUID и acceptance time.
- Produces: `DecisionContext(gateId, gateVersion, cycleId, cycleVersion, workspaceSnapshotId)`; nullable cycle поля только до review.
- Produces: rework command содержит manual instruction, selected message/slot IDs, keep/session, context; snapshot/result читаются через GET operation и согласованный Gate decision-context endpoint.

- [ ] Написать тесты H1–H6/H9 на двух contexts: winner один, loser не вызывает FS; same pending key даёт один operation; другой body — 409; start-review/approve/rework; два verdict одной cycle version; два append сохраняются и повышают Gate version дважды; exact replay не повышает; frozen selection не меняется от поздних сообщений; старая вкладка G1 не влияет на G2.
- [ ] Запустить `./gradlew test --tests '*MultiPodGateCommandPostgresTest' --tests '*GateDecisionContextPostgresTest' --tests '*GateReviewConcurrencyTest' -PskipFrontend=true`.
- [ ] Перевести **все** Gate entrypoints на приёмную TX без I/O и исполнение владельцем. Reuse receipt/payload intent; canonical hash нормализует только set-поля, не смысл текста. Все locks перевести на общий порядок. Append без expected version принудительно повышает Gate @Version. Canonical rework собирается из выбранных записей БД и сохраняется один раз.
- [ ] Повторить focused tests и 52 existing finalization cases, сохранив полезные replay/commit/checkpoint guarantees. Добавить оба порядка closing/append и stale uncommitted source snapshot.
- [ ] Commit: `feat(gate): persist decisions before assigned worker effects`.

## Task 5: HUMAN_INPUT, Stop, recovery и неизвестные эффекты

**Files:**

- Modify: `GateSubmissionValidator.java`, `GateDecisionService.java`, `RevisitOrchestrationService.java`, `RevisitWorkspaceService.java`, `RunLifecycleService.java`, `RuntimeRecoveryInitializer.java`, `RunStateTxService.java`, `AuditTxService.java`, `CommandNodeExecutionService.java`, `DefaultProcessExecutionAdapter.java`, `RunPublishService.java`, `PublishPipelineTxService.java`.
- Modify: `RunWorker.java`, `RunWorkTx.java`, `RunExecutionRegistry.java`, supervisor из задач 1–3.
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/HumanInputOwnerConsistencyPostgresTest.java`, `AssignedWorkerRecoveryTest.java`, `ExternalEffectOutcomeTest.java`.

**Interfaces:**

- Consumes: accepted operation input, WorkToken, applied manifest и supervisor contracts.
- Produces: `void RunWorkTx.commitGateOperation(WorkToken token, AppliedManifest manifest)`, `void markContextChanged(WorkToken token, SnapshotMismatch mismatch)`.
- Produces: `RunView requestStop(UUID runId, User actor)`, `void reconcileStop(UUID runId)`, `void RunWorkTx.finishCancellationIfStillStopping(UUID runId)`.
- Produces: `void reconcilePersistedRun(UUID runId)`; owner-only recovery с классификацией §5, не общий replay.

- [ ] Написать H7/H8 и S5/S7 tests: две версии content A/B; принят A, B не пишет даже temporary stage; crash между файлами восстанавливает A; frozen baseline не ломает validation retry; STOPPING до/после apply; RUNNING→CRASHED; STOPPING→CANCELLED только после подтверждения; remote push new/old/other/advanced ancestry; prompt/shell UNKNOWN не повторяется.
- [ ] Запустить `./gradlew test --tests '*HumanInputOwnerConsistencyPostgresTest' --tests '*AssignedWorkerRecoveryTest' --tests '*ExternalEffectOutcomeTest' -PskipFrontend=true`.
- [ ] Сделать stage/reconcile только owner, данные брать из принятой операции. Final audit/artifact writes присоединяются к текущей TX, не вызывают вложенный REQUIRES_NEW с тем же Run-lock. Длительные I/O без DB-lock, conditional commits и отдельный control loop. Все subprocess paths обрабатывают STOPPING; terminal/publish завершение также guarded. История partial effects сохраняется. PR merge criterion оставить текущим, пока явно не выбран иной вариант.
- [ ] Повторить focused tests с существующими runtime/rework/publish tests; проверить, что recovery чужого worker не изменяет ни одной строки и не интерпретирует чужие PID.
- [ ] Commit: `fix(runtime): reconcile stop and uncertain effects on the assigned worker`.

## Task 6: UI статусов, операций и повторного подтверждения

**Files:**

- Modify: `frontend/src/shared/lib/ACTIVE_RUN_STATUSES.ts`; status maps в runtime detail/console.
- Modify: `frontend/src/domains/runtime/gate/api/gateApi.ts`, `model/{types,reviewTypes,commentTypes,reworkComments}.ts`, `hooks/{useGate,useGateReview,useGateActions,useGateReviewComments,useReworkComments,useGateBuffer}.ts`, `ui/{GatePanel,GateReworkPanel,GateReviewCommentModal}.tsx`.
- Modify: `frontend/src/domains/runtime/run-detail/ui/HumanGatePanel.tsx`, runtime run-detail/console hooks для operation progress; `frontend/src/shared/i18n/locales/{ru,en}.json`.
- Test: existing `gateHooks.test.tsx`, `gateDomain.test.ts`, `gatePanels.test.tsx`; add cases in existing run-detail UI/hooks tests.

**Interfaces:**

- Consumes: backend AcceptedOperation, OperationView, DecisionContext и source snapshots задачи 4.
- Produces: draft bound к actor/run/gate/root; pending request immutable и отделён от нового draft; `onResolved` только после финального GET.

- [ ] Написать cases: context stale при неизменной phase; polling не меняет editor token/selection; 409 сохраняет draft и требует reconfirm; network retry повторяет exact body/key; 202 не уводит со страницы как finished; G1 draft не переезжает в G2; historical S0 не подсвечивает S1; STOPPING poll активен; owner unavailable не выглядит пустым diff.
- [ ] Выполнить `cd frontend && npm test -- src/domains/runtime/gate` и focused run-detail tests; до изменений ожидается провал новых cases.
- [ ] Подключить operation polling, новые tokens/selection IDs и Clarification UI; расширить existing conflict/retry hooks вместо второго независимого механизма. Обновить RU/EN keys вместе.
- [ ] Выполнить `npm test`, `npm run typecheck`, `npm run lint`; проверить desktop/mobile текстом, без screenshots.
- [ ] Commit: `feat(gate): retain decision drafts across context conflicts`.

## Task 7: Остальные workspace-пути, rollout и сквозная проверка

**Files:**

- Modify: `RunCodeViewService.java`, `RunCodeEditService.java`, `GateAskService.java`, `HumanTakeoverService.java`, `RunWorkspaceCleanupService.java`, `RunCleanupService.java`, scheduled/benchmark dispatch paths: все через owner и тот же Run slot.
- Modify: `deploy/backend-entrypoint.sh`, `deploy/compose.prod.yml` для history paths/worker identity; добавить StatefulSet deployment guidance в `docs/user-guide/getting-started/docker-installation.md`.
- Modify specs: `docs/spec/execution/acp_runtime.md`, `run_lifecycle/{spec,design}.md`, `gate_decision/{spec,design}.md`, `workspace_initialization/{spec,design}.md` и relevant OpenSpec capabilities.
- Test: `e2e/tests/run-owner-execution.spec.ts` (новый), existing runtime tests; отдельный Linux process-restart harness в `e2e/scripts/` с изолированной БД/PVC.

**Interfaces:**

- Consumes: owner routing, operations и confirmed slot lifecycle предыдущих задач.
- Produces: любой Run-related filesystem endpoint либо обращается к owner, либо читает immutable DB/snapshot; startup не допускает old/new executors одновременно.

- [ ] Написать сквозные проверки основного Flow для isolated/shared и rework G1→E2'→G2; Stop checkout/rework/ACP; отказ owner и восстановление; читать метаданные через другой API-pod. Подготовить данные через API и временные PVC, а не рабочую платформу.
- [ ] Запустить focused `e2e/scripts/run-local.sh -- e2e/tests/run-owner-execution.spec.ts` с учётом аргументации существующего runner; Linux/multi-process harness отдельно запускает нужное число API/worker и PostgreSQL. Single-instance E2E не заменяет этот harness.
- [ ] Закрыть owner routing всех дополнительных путей, deployment containment и durable history. Описать drain старого runtime → cleanup → привязка существующих Run к фактическому PVC → backfill → включение нового dispatcher. Не назначать старым Run owner по новому hash.
- [ ] Выполнить `cd backend && ./gradlew test` и `./gradlew postgresMigrationTest`; frontend full checks; focused E2E и Linux restart tests. Отчёт содержит pass/fail, expected/actual и классификацию каждого E2E failure.
- [ ] Commit: `feat(runtime): complete assigned worker deployment and regression coverage`.

## Самопроверка

Все пользовательские сценарии имеют ссылку на тестовую задачу: main Flow→3/7; S1→2/5; S2–S4→3; S5→5; S6→2; S7–S8→5; H1–H6/H9→4/6; H7–H8→5/6. Пять Review Focus учтены в собственных задачах. Реализация не начата; перед ней нужен отдельный запрос пользователя. Выбор метода исполнения сейчас не запрашивается, поскольку задача пользователя заканчивается исследованием и проектом.
