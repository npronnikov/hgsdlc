# Логика выполнения Runtime и Flow — HGS DLSC

> Документ описывает внутреннюю механику системы: как запускаются и выполняются flows, как работает каждый тип ноды, как устроены гейты, артефакты, аудит, пайплайн публикации и бенчмарк. Основан на прямом чтении исходного кода.

---

## Оглавление

1. [Flow Execution — запуск и выполнение флоу](#1-flow-execution)
2. [Node Execution — выполнение нод](#2-node-execution)
   - 2.1 [AI-нода](#21-ai-нода)
   - 2.2 [Command-нода](#22-command-нода)
   - 2.3 [Human Approval-нода](#23-human_approval-нода)
   - 2.4 [Human Input-нода](#24-human_input-нода)
   - 2.5 [Terminal-нода](#25-terminal-нода)
3. [Gate Mechanisms — механика гейтов](#3-gate-mechanisms)
4. [Artifact Handling — работа с артефактами](#4-artifact-handling)
5. [Audit Trail — аудит-трейл](#5-audit-trail)
6. [Publication Pipeline — пайплайн публикации](#6-publication-pipeline)
7. [Benchmark Flow — A/B сравнение](#7-benchmark-flow)

---

## 1. Flow Execution

### Описание

**Жизненный цикл запуска:**

1. Клиент вызывает `POST /api/runtime/runs` — попадает в `RuntimeController`.
2. `RuntimeCommandService.createRun()` → `RunLifecycleService.createRun()`.
3. Проверяется: проект активен, flow опубликован и активен, нет конфликтующего активного run на той же ветке+проекте.
4. `FlowYamlParser.parse()` разбирает YAML flow в `FlowModel`; snapshot (JSON) сохраняется вместе с run.
5. `RuntimeStepTxService.createRun()` (в отдельной транзакции `REQUIRES_NEW`) записывает `RunEntity` со статусом `CREATED`, создаёт audit-событие `run_created`.
6. Клиент вызывает `POST /api/runtime/runs/{id}/start` → `RuntimeCommandService.dispatchStartRun()` запускает асинхронный тред через `TaskExecutor`.
7. `RunLifecycleService.startRun()`:
   - Переводит run в `RUNNING` (`markRunStarted`), пишет `run_started`.
   - Вызывает `ensureWorkspacePrepared()` — git clone репозитория, создание work-ветки, материализацию workspace.
   - Запускает `runTickSafely(runId)` → `RunStepService.processRunStep()`.
8. `RunStepService.processRunStep()` — основной loop до 128 итераций:
   - Читает актуальный статус run из БД.
   - Если `status != RUNNING` — выходит.
   - Вызывает `executeCurrentNode(run)`.
   - Если нода вернула `true` (продолжать) — следующая итерация. Если `false` (гейт, завершение, ошибка) — выходит.
9. Переходы между нодами управляются `applyTransition()` → `RuntimeStepTxService.applyTransition()`: пишет `currentNodeId` в run и audit-событие `transition_applied`.
10. Run завершается через `TerminalNodeExecutor` → `completeTerminalNode()` → публикация.

**Восстановление после перезапуска:** при старте Spring Boot срабатывает `RuntimeRecoveryInitializer.run()` → `recoverActiveRuns()` — находит все runs в статусах `RUNNING/WAITING_GATE/WAITING_PUBLISH` и возобновляет их.

**Retry и Give Up при ошибке AI:**
- `retryRun()` — для `NODE_VALIDATION_FAILED`, `AGENT_EXECUTION_FAILED`, `AGENT_SESSION_RESUME_FAILED` переводит run обратно в `RUNNING` на той же ноде.
- `giveUpRun()` — только для `NODE_VALIDATION_FAILED` с `allow_retry: true`; переводит в `on_failure` ноду.

**Статусы RunEntity:**

| Статус | Значение |
|---|---|
| `CREATED` | создан, не запущен |
| `RUNNING` | выполняется |
| `WAITING_GATE` | ждёт человека (гейт) |
| `WAITING_PUBLISH` | ждёт публикации в git |
| `PUBLISH_FAILED` | ошибка публикации |
| `COMPLETED` | успешно завершён |
| `FAILED` | неустранимая ошибка |
| `CANCELLED` | отменён |

### Диаграмма: запуск и основной цикл

```mermaid
sequenceDiagram
    participant Client
    participant RuntimeController
    participant RuntimeCommandService
    participant RunLifecycleService
    participant RuntimeStepTxService
    participant RunStepService
    participant NodeExecutionRouter

    Client->>RuntimeController: POST /runs (CreateRunCommand)
    RuntimeController->>RuntimeCommandService: createRun(command, user)
    RuntimeCommandService->>RunLifecycleService: createRun()
    RunLifecycleService->>RuntimeStepTxService: createRun() [REQUIRES_NEW TX]
    RuntimeStepTxService-->>RunLifecycleService: RunEntity (CREATED)

    Client->>RuntimeController: POST /runs/{id}/start
    RuntimeController->>RuntimeCommandService: dispatchStartRun(runId)
    RuntimeCommandService->>TaskExecutor: execute(startRun)

    TaskExecutor->>RunLifecycleService: startRun(runId)
    RunLifecycleService->>RuntimeStepTxService: markRunStarted() [REQUIRES_NEW TX]
    RunLifecycleService->>RunLifecycleService: ensureWorkspacePrepared()
    Note over RunLifecycleService: git clone + work branch
    RunLifecycleService->>RunStepService: processRunStep(runId)

    loop up to 128 iterations
        RunStepService->>RunStepService: executeCurrentNode(run)
        RunStepService->>NodeExecutionRouter: execute(stepService, run, node, execution, kind)
        NodeExecutionRouter-->>RunStepService: continue=true/false
        alt continue=false
            RunStepService-->>RunLifecycleService: stop
        end
    end
```

### Ключевые классы

| Класс | Пакет | Роль |
|---|---|---|
| `RunLifecycleService` | `runtime.application.service` | Создание, старт, отмена, восстановление run |
| `RunStepService` | `runtime.application.service` | Основной tick-loop, вызов нод |
| `RuntimeStepTxService` | `runtime.application` | Все транзакционные мутации run/execution/gate |
| `RuntimeCommandService` | `runtime.application.service` | Фасад команд runtime |
| `NodeExecutionRouter` | `runtime.application.service` | Маршрутизация по типу ноды к нужному executor |
| `RuntimeRecoveryInitializer` | `runtime.application` | Восстановление при старте приложения |

---

## 2. Node Execution

### Общая схема

Для каждой итерации цикла `processRunStep`:

1. Парсится `FlowModel` из `run.flowSnapshotJson`.
2. Находится текущая `NodeModel` по `run.currentNodeId`.
3. Определяется тип ноды (`nodeKind`): `ai`, `command`, `human_approval`, `human_input`, `terminal`.
4. `RuntimeStepTxService.createNodeExecution()` создаёт `NodeExecutionEntity` (статус `RUNNING`), пишет `node_execution_started`.
5. Если `checkpoint_before_run: true` — выполняется git commit-checkpoint (только для `ai` и `command`).
6. `NodeExecutionRouter.execute()` диспатчит в нужный `NodeExecutor`.
7. При успехе нода пишет `node_execution_succeeded` + `applyTransition` на `on_success`.
8. При ошибке — `NodeFailureException`: пишет `node_execution_failed`/`node_validation_failed`. Если у ноды задан `on_failure` — переход туда (с учётом `maxFailureTransitions`), иначе `failRun()`.

---

### 2.1 AI-нода

**Что делает:** запускает coding agent (Claude/Qwen/GigaCode) с подготовленным промптом.

**Шаги `RunStepService.executeAiNode()`:**

1. Из `FlowModel` определяется `CodingAgentStrategy` (сверяется `flow.coding_agent` с настройками runtime).
2. Определяется режим сессии агента (`selectAgentSession()`):
   - `ISOLATED_ATTEMPT_SESSIONS` — каждый attempt получает новый `sessionId`.
   - `SHARED_RUN_SESSION` — все ноды одного run используют один `runSessionId`.
   - При rework с `keep_changes + resume_previous_session` — ищется предыдущий `agentSessionId` для той же ноды.
3. `strategy.materializeWorkspace()` — подготавливает файловый workspace:
   - Разрешает ссылки на skills/rules из каталога → пишет файлы `SKILL.md`, `RULE.md` в `.hgsdlc/nodes/{nodeId}/attempt-N/`.
   - Строит промпт через `AgentPromptBuilder.build()` → файл `prompt.md`.
4. Пишутся audit-события `prompt_package_built`, `agent_invocation_started`.
5. `snapshotMutations()` — делает checksums файлов, которые нода должна изменить (`expected_mutations`).
6. `runProcess()` запускает OS-процесс агента через `ProcessExecutionPort`.
7. По завершении:
   - Проверяется exit code.
   - При сессии RESUME и ошибке — `AGENT_SESSION_RESUME_FAILED`.
   - При ненулевом exit code — `AGENT_EXECUTION_FAILED`.
8. `validateNodeOutputs()` — проверяет:
   - `produced_artifacts`: все required файлы существуют → записываются в `ArtifactVersionEntity`.
   - `expected_mutations`: нужные файлы изменились (по checksum).
9. Извлекается `step-summary.json` (из файла или из stdout по маркеру `STEP_SUMMARY:`).
10. `markNodeExecutionSucceeded()`, `consumePendingReworkInstruction()`, `applyTransition(on_success)`.

**Checkpoint перед запуском (`checkpoint_before_run: true`):**
- `git config user.name/email` → `git add -A` → `git commit --allow-empty` → `git rev-parse HEAD`.
- SHA сохраняется в `NodeExecutionEntity.checkpointCommitSha`.

### Диаграмма: AI-нода

```mermaid
sequenceDiagram
    participant RSS as RunStepService
    participant RSTX as RuntimeStepTxService
    participant Strategy as CodingAgentStrategy
    participant APB as AgentPromptBuilder
    participant PEP as ProcessExecutionPort

    RSS->>RSTX: createNodeExecution() [REQUIRES_NEW]
    RSS->>RSS: createCheckpointBeforeExecution()
    Note over RSS: git add -A; git commit; git rev-parse
    RSS->>Strategy: materializeWorkspace(request)
    Strategy->>APB: build(run, flow, node, execution, context, progress)
    APB-->>Strategy: AgentPromptPackage
    Strategy-->>RSS: AgentInvocationContext
    RSS->>RSTX: appendAudit(prompt_package_built)
    RSS->>RSTX: appendAudit(agent_invocation_started)
    RSS->>RSS: snapshotMutations()
    RSS->>PEP: execute(ProcessExecutionRequest)
    PEP-->>RSS: ProcessExecutionResult (exitCode, stdout, stderr)
    RSS->>RSS: validateNodeOutputs()
    RSS->>RSTX: recordArtifactVersion() per produced/mutated file
    RSS->>RSS: extractStepSummary()
    RSS->>RSTX: markNodeExecutionSucceeded() [REQUIRES_NEW]
    RSS->>RSTX: applyTransition(on_success) [REQUIRES_NEW]
```

---

### 2.2 Command-нода

**Что делает:** выполняет shell-команду.

**Шаги `RunStepService.executeCommandNode()`:**

1. Определяется команда: если в `command_spec.args[]` — используется `["bash", "-lc", ...]` или кастомный shell + args; иначе `["bash", "-lc", node.instruction]`.
2. Рабочий каталог = project root workspace.
3. `runProcess()` запускает процесс.
4. Проверяется exit code против `success_exit_codes` (по умолчанию `{0}`). При несоответствии — `COMMAND_EXECUTION_FAILED`.
5. `materializeDeclaredArtifacts()` — для `produced_artifacts` типа command формирует markdown-файл с результатами команды (stdout/stderr).
6. `validateNodeOutputs()` — аналогично AI-ноде.
7. `markNodeExecutionSucceeded()`, `applyTransition(on_success)`.

**On_failure:** при `NodeFailureException` с `on_failure` + лимит `max_failure_transitions` — переход на указанную ноду.

### Диаграмма: Command-нода

```mermaid
sequenceDiagram
    participant RSS as RunStepService
    participant RSTX as RuntimeStepTxService
    participant PEP as ProcessExecutionPort

    RSS->>RSTX: createNodeExecution() [REQUIRES_NEW]
    RSS->>RSTX: appendAudit(command_invocation_started)
    RSS->>RSS: snapshotMutations()
    RSS->>PEP: execute(bash command)
    PEP-->>RSS: CommandResult
    RSS->>RSS: validateExitCode()
    RSS->>RSS: materializeDeclaredArtifacts()
    RSS->>RSS: validateNodeOutputs()
    RSS->>RSTX: recordArtifactVersion() per artifact
    RSS->>RSTX: appendAudit(command_invocation_finished)
    RSS->>RSTX: markNodeExecutionSucceeded() [REQUIRES_NEW]
    RSS->>RSTX: applyTransition(on_success) [REQUIRES_NEW]
```

---

### 2.3 Human_Approval-нода

**Что делает:** приостанавливает run, ждёт решения человека (approve/rework).

**Шаги:**

1. `HumanApprovalNodeExecutor.execute()` → `RunStepService.skipOrOpenGate(GateKind.HUMAN_APPROVAL, AWAITING_DECISION)`.
2. Если `run.skipGates == true` и роль ноды не `PRODUCT_OWNER` — гейт автоматически пропускается:
   - `markNodeExecutionSucceeded()` + `applyTransition(auto_on_approve)`.
   - Возвращает `true` (продолжить).
3. Иначе — `openGate()`:
   - Строится payload: rework-availability (есть ли checkpoint), git-diff summary, артефакты из execution_context.
   - `RuntimeStepTxService.openGate()` (в `REQUIRES_NEW`):
     - Переводит `NodeExecutionEntity` в `WAITING_GATE`.
     - Создаёт `GateInstanceEntity` (статус `AWAITING_DECISION`).
     - Переводит `RunEntity` в `WAITING_GATE`.
     - Пишет `gate_opened`.
   - Возвращает `false` (остановить цикл).

**Возобновление — approve:**

1. Клиент вызывает `POST /api/runtime/gates/{id}/approve`.
2. `GateDecisionService.approveGate()`:
   - Проверяет `expectedGateVersion` (оптимистичная блокировка).
   - Проверяет роль пользователя (`enforceGateRole`).
   - `runtimeStepTxService.approveGate()` → gate в `APPROVED`.
   - `markNodeExecutionSucceeded()` → `applyTransition(on_approve)`.
3. Run возвращается в `RUNNING`, следующий tick продолжает выполнение.

**Возобновление — rework:**

1. `GateDecisionService.requestRework()`:
   - Определяет целевую ноду (`on_rework.next_node`).
   - Если `keep_changes = false` — `rollbackWorkspaceToCheckpoint()` → `git reset --hard <sha>; git clean -fd`.
   - Записывает `pendingReworkInstruction` и `pendingReworkSessionPolicy` в run.
   - `markNodeExecutionSucceeded()` → `applyTransition(on_rework)`.

### Диаграмма: Human Approval

```mermaid
sequenceDiagram
    participant RSS as RunStepService
    participant RSTX as RuntimeStepTxService
    participant Client
    participant GDS as GateDecisionService

    RSS->>RSS: skipOrOpenGate(HUMAN_APPROVAL, AWAITING_DECISION)
    RSS->>RSTX: openGate() [REQUIRES_NEW]
    Note over RSTX: NodeExecution→WAITING_GATE\nGateInstance→AWAITING_DECISION\nRun→WAITING_GATE

    Client->>GDS: approveGate(gateId, command, user)
    GDS->>GDS: enforceGateRole()
    GDS->>RSTX: approveGate() → APPROVED [REQUIRES_NEW]
    GDS->>RSTX: markNodeExecutionSucceeded() [REQUIRES_NEW]
    GDS->>RSTX: applyTransition(on_approve) [REQUIRES_NEW]
    Note over RSTX: Run.currentNodeId = nextNode\nRun.status = RUNNING

    alt Rework requested
        Client->>GDS: requestRework(gateId, command, user)
        GDS->>GDS: resolveReworkTarget()
        alt keep_changes = false
            GDS->>GDS: rollbackWorkspaceToCheckpoint()
            Note over GDS: git reset --hard <sha>\ngit clean -fd
        end
        GDS->>RSTX: requestRework() → REWORK_REQUESTED
        GDS->>RSTX: stagePendingReworkSessionPolicy()
        GDS->>RSTX: replacePendingReworkInstruction()
        GDS->>RSTX: markNodeExecutionSucceeded()
        GDS->>RSTX: applyTransition(on_rework)
    end
```

---

### 2.4 Human_Input-нода

**Что делает:** запрашивает редактирование одного или нескольких файлов-артефактов у человека.

**Шаги открытия:**

1. `HumanInputNodeExecutor.execute()` → `skipOrOpenGate(GateKind.HUMAN_INPUT, AWAITING_INPUT)`.
2. При открытии: `createHumanInputOutputFiles()` — копирует исходные артефакты (из referenced нод) в директорию текущего execution. Записывает `ArtifactVersionEntity` типа `HUMAN_INPUT`.
3. Payload гейта содержит список редактируемых артефактов с текущим содержимым.

**Возобновление — submit:**

1. `GateDecisionService.submitInput()`:
   - Проверяет `expectedGateVersion`.
   - Проверяет, что присланные артефакты разрешены для этого гейта.
   - Декодирует `contentBase64`, записывает файлы на диск.
   - Обновляет `ArtifactVersionEntity` для каждого файла.
   - Валидация: required артефакты не пустые и изменены (по checksum).
   - Если ошибки — `markGateValidationFailed()`, бросает `UnprocessableEntityException`.
   - Если всё ок: `submitGateInput()` → gate `SUBMITTED`, `markNodeExecutionSucceeded()`, `applyTransition(on_submit)`.

### Диаграмма: Human Input

```mermaid
sequenceDiagram
    participant RSS as RunStepService
    participant RSTX as RuntimeStepTxService
    participant Client
    participant GDS as GateDecisionService

    RSS->>RSS: createHumanInputOutputFiles()
    Note over RSS: копирует source artifacts\nзаписывает ArtifactVersion(HUMAN_INPUT)
    RSS->>RSTX: openGate(HUMAN_INPUT, AWAITING_INPUT) [REQUIRES_NEW]
    Note over RSTX: Run→WAITING_GATE

    Client->>GDS: submitInput(gateId, artifacts, user)
    GDS->>GDS: resolveHumanInputEditableArtifacts()
    GDS->>GDS: validate submitted artifacts are allowed
    loop per artifact
        GDS->>GDS: decode base64 → write file
        GDS->>RSTX: recordArtifactVersion()
    end
    GDS->>GDS: validateHumanInputOutputs() → errors?
    alt validation errors
        GDS->>RSTX: markGateValidationFailed() [REQUIRES_NEW]
    else OK
        GDS->>RSTX: submitGateInput() → SUBMITTED [REQUIRES_NEW]
        GDS->>RSTX: markNodeExecutionSucceeded() [REQUIRES_NEW]
        GDS->>RSTX: applyTransition(on_submit) [REQUIRES_NEW]
    end
```

---

### 2.5 Terminal-нода

**Что делает:** завершает run и инициирует публикацию.

**Шаги `RunStepService.completeTerminalNode()`:**

1. Определяется финальный статус через `resolveTerminalStatus()`:
   - Если в audit есть `run_give_up_requested` → `FAILED`.
   - Если последний `transition_applied` был `on_failure` → `FAILED`.
   - Иначе → `COMPLETED`.
2. Если `FAILED`: `completeRun(FAILED)` → publish statuses = `SKIPPED`.
3. Если `COMPLETED`:
   - `markRunWaitingPublish()` → run в `WAITING_PUBLISH`, publish statuses = `PENDING/SKIPPED` в зависимости от `publishMode`.
   - `runPublishService.dispatchPublish(runId)` → асинхронный запуск публикации.
4. Возвращает `false` (цикл не продолжается).

---

## 3. Gate Mechanisms

### Описание

Гейт (`GateInstanceEntity`) — механизм блокировки выполнения flow до принятия решения человеком.

**Виды гейтов:**
- `HUMAN_APPROVAL` — пользователь апрувит или отправляет на доработку.
- `HUMAN_INPUT` — пользователь редактирует файл-артефакт.

**Статусы гейта:**

| Статус | Значение |
|---|---|
| `AWAITING_DECISION` | ждёт approve/rework |
| `AWAITING_INPUT` | ждёт submitInput |
| `FAILED_VALIDATION` | валидация провалилась (для human_input) |
| `SUBMITTED` | input подтверждён |
| `APPROVED` | апрувнут |
| `REWORK_REQUESTED` | отправлен на доработку |
| `CANCELLED` | run отменён |

**Оптимистичная блокировка:** каждый гейт имеет `resourceVersion` (JPA `@Version`). Клиент обязан передавать `expected_gate_version`, равный текущему значению. При несовпадении — `ConflictException`.

**Gate payload** содержит:
- Для `human_approval`: `rework_mode` (keep/discard), доступность discard, summary git-изменений, артефакты из execution_context, `input_artifact_content`.
- Для `human_input`: список редактируемых файлов с текущим содержимым.

**Gate inbox:** `RuntimeQueryService.findGateInbox(user)` — все открытые гейты, ожидающие роль, которую имеет пользователь.

**GateAskService:** дополнительная возможность — задать AI-вопрос по контексту гейта (чат-интерфейс). Использует `GateChatMessageEntity`.

**Rework session policy (только для human_approval → AI rework):**

| Политика | Поведение |
|---|---|
| `NEW_SESSION` | новый session_id для агента |
| `RESUME_PREVIOUS_SESSION` | повторно использует предыдущий session_id ноды |

Политика хранится в `run.pendingReworkSessionPolicy` и потребляется (`consumePendingReworkSessionPolicy()`) в начале следующего вызова AI.

### Диаграмма: жизненный цикл гейта

```mermaid
sequenceDiagram
    participant Run as RunStepService
    participant RSTX as RuntimeStepTxService
    participant DB as Database
    participant User

    Run->>RSTX: openGate(kind, initialStatus)
    RSTX->>DB: NodeExecution.status = WAITING_GATE
    RSTX->>DB: GateInstance created (AWAITING_DECISION/INPUT)
    RSTX->>DB: Run.status = WAITING_GATE
    RSTX->>DB: AuditEvent(gate_opened)

    User->>GateDecisionService: approve / submitInput / requestRework
    GateDecisionService->>RSTX: approveGate / submitGateInput / requestRework [REQUIRES_NEW]
    RSTX->>DB: GateInstance.status = APPROVED/SUBMITTED/REWORK_REQUESTED
    RSTX->>DB: AuditEvent(gate_approved / gate_input_submitted / gate_rework_requested)
    RSTX->>DB: NodeExecution.status = SUCCEEDED
    RSTX->>DB: Run.currentNodeId = nextNode, status = RUNNING
    RSTX->>DB: AuditEvent(transition_applied)
```

---

## 4. Artifact Handling

### Описание

Артефакты в системе — файлы, создаваемые или изменяемые в процессе выполнения run. Каждый файл регистрируется в `ArtifactVersionEntity`.

**Виды артефактов (`ArtifactKind`):**
- `PRODUCED` — файл, явно объявленный в `produced_artifacts` ноды (например, markdown-документ).
- `MUTATION` — файл, изменение которого ожидается (`expected_mutations`), зафиксировано по checksum.
- `HUMAN_INPUT` — файл, редактируемый пользователем в human_input гейте.

**Области видимости (`ArtifactScope`):**
- `PROJECT` — файл в рабочей директории проекта (scope = "project").
- `RUN` — файл в `.hgsdlc/nodes/{nodeId}/attempt-N/` (scope = "run").

**Создание артефакта:**
1. После выполнения AI/Command ноды `validateNodeOutputs()` проверяет `produced_artifacts` и `expected_mutations`.
2. Для каждого существующего файла вызывается `recordArtifactVersion()` → `RuntimeStepTxService.recordArtifactVersion()`.
3. Если артефакт с таким `(runId, nodeId, artifactKey)` уже есть — обновляется (инкремент `versionNo`), иначе создаётся новый.
4. SHA-256 checksum и размер файла сохраняются.

**Разрешение ссылок на артефакты (`artifact_ref`):**
- В `execution_context` ноды можно ссылаться на файлы, созданные предыдущими нодами.
- `transfer_mode: by_value` — содержимое файла передаётся inline в промпт (до 16 384 токенов; при превышении — fallback на `by_ref`).
- `transfer_mode: by_ref` — путь к файлу передаётся в промпт без содержимого.

**Артефакты в gate payload:**
- Для `human_approval` гейта резолвятся `execution_context_artifacts` (readonly preview).
- Для `human_input` гейта — модифицируемые артефакты с полным содержимым.

**Filesystem layout:**
```
{workspaceRoot}/{runId}/                    ← project scope root (git clone)
{workspaceRoot}/{runId}/.hgsdlc/            ← run scope root
{workspaceRoot}/{runId}/.hgsdlc/context/    ← context-manifest.json
{workspaceRoot}/{runId}/.hgsdlc/nodes/
    {nodeId}/attempt-{N}/                   ← node execution dir
        prompt.md
        SKILL.md / RULE.md
        step-summary.json
        command.stdout.log
        command.stderr.log
        {produced_artifact_files}
```

### Диаграмма: запись артефакта

```mermaid
sequenceDiagram
    participant RSS as RunStepService
    participant RSTX as RuntimeStepTxService
    participant WP as WorkspacePort
    participant DB as ArtifactVersionRepository

    RSS->>WP: exists(path) / size(path)
    RSS->>WP: sha256(readAllBytes(path))
    RSS->>RSTX: recordArtifactVersion(runId, nodeId, key, path, scope, kind, checksum, size)
    RSTX->>DB: findByRunIdAndNodeIdAndArtifactKey()
    alt exists
        RSTX->>DB: update(versionNo+1, checksum, size, ...)
        RSTX->>RSTX: appendAudit(artifact_version_updated)
    else new
        RSTX->>DB: insert ArtifactVersionEntity(versionNo=1)
        RSTX->>RSTX: appendAudit(artifact_version_created)
    end
```

---

## 5. Audit Trail

### Описание

Каждое значимое событие в runtime записывается в `AuditEventEntity`. Запись происходит через `RuntimeStepTxService.appendAuditInternal()`, которая вызывается внутри любой `REQUIRES_NEW` транзакции.

**Структура события:**
- `runId` — run, к которому относится событие.
- `nodeExecutionId` — опционально, execution ноды.
- `gateId` — опционально, экземпляр гейта.
- `sequenceNo` — монотонно растущий номер (max(seq) + 1 по runId).
- `eventType` — строковый тип.
- `actorType` — `SYSTEM`, `HUMAN`, `AGENT`.
- `actorId` — имя актора (runtime, имя пользователя, coding agent).
- `payloadJson` — JSON с деталями.

**Полный список типов событий:**

| eventType | Когда |
|---|---|
| `run_created` | создание run |
| `run_started` | переход в RUNNING |
| `run_completed` | успешное завершение |
| `run_failed` | ошибка run |
| `run_cancelled` | отмена |
| `run_waiting_publish` | ожидание публикации |
| `run_recovered` | восстановление при старте |
| `run_retry_requested` | запрос повтора |
| `run_give_up_requested` | give up AI node |
| `checkout_started/finished/failed` | работа с git при старте |
| `workspace_prepared` | workspace готов |
| `work_branch_prepared/recreated` | подготовка рабочей ветки |
| `agent_settings_json_materialized` | записан settings.json агента |
| `node_execution_started` | старт ноды |
| `node_execution_succeeded` | успех ноды |
| `node_execution_failed` | ошибка ноды |
| `node_validation_failed` | ошибка валидации выходов ноды |
| `node_execution_cancelled` | отмена ноды |
| `checkpoint_created` | git checkpoint создан |
| `checkpoint_creation_failed` | ошибка создания checkpoint |
| `checkpoint_reset_applied` | откат к checkpoint |
| `checkpoint_reset_failed` | ошибка отката |
| `prompt_package_built` | промпт собран |
| `agent_invocation_started` | агент запущен |
| `agent_invocation_finished` | агент завершил работу |
| `agent_session_selected` | выбрана сессия агента |
| `agent_session_resume_failed` | не удалось возобновить сессию |
| `command_invocation_started/finished` | выполнение command-ноды |
| `step_summary_missing` | нет step-summary от агента |
| `gate_opened` | гейт открыт |
| `gate_approved` | гейт апрувнут |
| `gate_rework_requested` | запрошен rework |
| `gate_input_submitted` | human_input подтверждён |
| `gate_auto_skipped` | гейт пропущен (skipGates) |
| `node_validation_failed` (gate) | ошибка валидации гейта |
| `rework_session_policy_staged` | политика сессии rework сохранена |
| `rework_instruction_staged` | инструкция rework сохранена |
| `rework_instruction_consumed` | инструкция rework потреблена |
| `feature_request_clarified` | feature request дополнен |
| `transition_applied` | применён переход между нодами |
| `artifact_version_created/updated` | новая версия артефакта |
| `publish_started/commit_succeeded/push_succeeded/pr_succeeded/failed` | шаги публикации |

**Запрос audit:** `RuntimeQueryService.findAuditEvents()` с фильтрами по runId, nodeExecutionId, eventType, actorType + курсор-пагинация.

### Диаграмма: запись audit события

```mermaid
sequenceDiagram
    participant Caller
    participant RSTX as RuntimeStepTxService
    participant AER as AuditEventRepository

    Caller->>RSTX: appendAudit(runId, nodeExecId, gateId, eventType, actorType, actorId, payload)
    RSTX->>AER: findFirstByRunIdOrderBySequenceNoDesc(runId)
    AER-->>RSTX: lastEvent (or empty)
    RSTX->>RSTX: nextSeq = lastEvent.seq + 1 (or 1)
    RSTX->>AER: save(AuditEventEntity)
    RSTX->>Logger: log(runtime_event seq=... run_id=... event_type=...)
```

---

## 6. Publication Pipeline

### Описание

После успешного завершения flow выполняется публикация результатов в git-репозиторий.

**Режимы публикации (`RunPublishMode`):**
- `LOCAL` — только локальный commit в work branch, без push.
- `BRANCH` — push work branch в remote.
- `PR` — push + создание Pull Request на GitHub.

**Процесс (`RunPublishService.publishRunInternal()`):**

1. `markPublishRunning()` — run в `WAITING_PUBLISH`, `publishStatus = RUNNING`.
2. `ensureOnWorkBranch()` — `git checkout {workBranch}`.
3. `configureLocalGitIdentity()` — `git config user.name/email`.
4. **Создание финального commit** (`createFinalCommit()`):
   - `git add -A`.
   - Для режима PR (`squash = true`): `git reset --soft {targetBranch}` — сжимает все commits в один.
   - `git commit --allow-empty -m "{template}"`.
   - `git rev-parse HEAD` → сохранение SHA.
5. Для `BRANCH` или `PR`: `pushWorkBranch()` — `git push --force-with-lease {authenticatedUrl} {workBranch}:{workBranch}`.
6. Для `PR`: `createOrFindPullRequest()` — GitHub API (`POST /repos/{owner}/{repo}/pulls`). При 422 — поиск существующего PR.
7. `markPublishCompleted()` — run в `COMPLETED`.

**Повтор при ошибке:** `retryPublish()` сбрасывает статусы через `resetPublishForRetry()` и повторно вызывает `dispatchPublish()`.

**Шаблоны:** commit message и PR body берутся из classpath-ресурсов `runtime/publish-commit-message-template.txt` и `runtime/publish-pr-body-template.md` с подстановкой токенов `{{RUN_ID}}`, `{{FLOW_CANONICAL_NAME}}`, `{{WORK_BRANCH}}`, `{{TARGET_BRANCH}}`, `{{INITIAL_USER_REQUEST}}`.

### Диаграмма: публикация run

```mermaid
sequenceDiagram
    participant Terminal as TerminalNodeExecutor
    participant RPS as RunPublishService
    participant RSTX as RuntimeStepTxService
    participant Git as ProcessExecutionPort
    participant GH as GitHub API

    Terminal->>RPS: dispatchPublish(runId)
    RPS->>TaskExecutor: execute(publishRun)

    TaskExecutor->>RPS: publishRunInternal(runId)
    RPS->>RSTX: markPublishRunning() [REQUIRES_NEW]
    RPS->>Git: git checkout {workBranch}
    RPS->>Git: git config user.name/email
    RPS->>Git: git add -A
    alt PR mode (squash)
        RPS->>Git: git reset --soft {targetBranch}
    end
    RPS->>Git: git commit --allow-empty -m {template}
    RPS->>Git: git rev-parse HEAD
    RPS->>RSTX: markPublishCommitSucceeded(sha) [REQUIRES_NEW]

    alt BRANCH or PR mode
        RPS->>Git: git push --force-with-lease {url} {branch}
        RPS->>RSTX: markPublishPushSucceeded() [REQUIRES_NEW]
    end

    alt PR mode
        RPS->>GH: POST /repos/.../pulls
        GH-->>RPS: {html_url, number}
        RPS->>RSTX: markPublishPrSucceeded(url, number) [REQUIRES_NEW]
    end

    RPS->>RSTX: markPublishCompleted() [REQUIRES_NEW]
    Note over RSTX: Run.status = COMPLETED
```

### Публикация элементов каталога (Rules/Skills/Flows)

Отдельный пайплайн в `publication/` отвечает за публикацию элементов каталога в git-репозиторий каталога.

**Сущности:**
- `PublicationRequest` — заявка на публикацию (одна на версию entity).
- `PublicationJob` — конкретный запуск публикации (может быть несколько при retry).
- `PublicationApproval` — решение аппрувера.

**Процесс для Skill/Rule/Flow:**

1. При сохранении новой версии создаётся `PublicationRequest` в статусе `PENDING_APPROVAL` (`upsertSkillRequest/upsertRuleRequest/upsertFlowRequest`).
2. Аппрувер (роль `TECH_APPROVER` или `ADMIN`) вызывает `approveSkill/RuleFlowPublication()`:
   - Self-approval запрещён.
   - `PublicationRequest → APPROVED`, создаётся `PublicationApproval(APPROVE)`.
   - Запускается `runPublishJob()`.
3. `runPublishJob()`:
   - Создаёт `PublicationJob(RUNNING)`.
   - Entity переводится в `PUBLISHING`.
   - Вызывается `publish()` (или `publishRule/Flow()`):
     - Для scope `team` — только сохранение в БД (нет git).
     - Для других scope:
       - Sync git mirror (`syncMirror()` → `git clone` или `git fetch`).
       - Создаётся branch `publish/{type}/{id}/{version}/{timestamp}`.
       - Записываются файлы (`SKILL.md`/`RULE.md`/`FLOW.yaml` + `metadata.yaml`).
       - `git add + commit + push`.
       - GitHub API: создание PR.
       - Возвращается `PublishResult(awaitingMerge=true)`.
   - При `awaitingMerge=true`: `PublicationRequest → PUBLISHING`, entity остаётся в `PUBLISHING` до merge.
   - При ошибке: `PublicationRequest → FAILED`.

**PR poll:** `PublicationPrPollService` (отдельный сервис) периодически проверяет статус PR и при merge завершает публикацию.

### Диаграмма: публикация элемента каталога

```mermaid
sequenceDiagram
    participant Author
    participant PS as PublicationService
    participant Approver
    participant Git as ProcessBuilder (git)
    participant GH as GitHub API

    Author->>PS: upsertSkillRequest(skill, actorId)
    PS->>DB: PublicationRequest(PENDING_APPROVAL)

    Approver->>PS: approveSkillPublication(skillId, version, approver)
    PS->>DB: PublicationRequest→APPROVED
    PS->>DB: PublicationApproval(APPROVE)
    PS->>PS: runPublishJob(skill, request, approverId)

    PS->>DB: PublicationJob(RUNNING)
    PS->>PS: syncMirror() → git clone/fetch
    PS->>Git: git checkout -B {branchName}
    PS->>PS: writeSkillFiles(repoPath, dir, skill)
    PS->>Git: git add + commit + rev-parse HEAD
    PS->>Git: git push {branchName}
    PS->>GH: POST /repos/.../pulls
    GH-->>PS: {html_url, number}
    PS->>DB: PublicationJob(COMPLETED)
    PS->>DB: PublicationRequest→PUBLISHING
    PS->>DB: SkillVersion.publicationStatus = PUBLISHING
```

---

## 7. Benchmark Flow

### Описание

Benchmark — механизм A/B сравнения двух вариантов выполнения одного задания (например, с разными skills или rules).

**Сущности:**
- `BenchmarkCaseEntity` — кейс: задание + проект + пара артефактов (A и B).
- `BenchmarkRunEntity` — запуск: два параллельных runtime run (runAId, runBId) + результаты сравнения.

**Процесс `BenchmarkService.startRun()`:**

1. Резолвятся canonical names артефактов A и B из каталога (по `skillId`/`canonicalName`).
2. Для каждого arm строится `FlowModel` в памяти:
   - Нода `ai_node` (type=ai) с instruction + skill_refs/rule_refs.
   - Нода `approval_node` (type=human_approval) с `on_approve→end_node`, `on_rework→ai_node`.
   - Нода `end_node` (type=terminal).
3. `RuntimeStepTxService.createRun()` создаёт два runtime run (один с flowA snapshot, другой с flowB).
4. Оба run запускаются асинхронно через `TaskExecutor` → `RunLifecycleService.startRun()`.
5. `BenchmarkRunEntity` сохраняется в `RUNNING`.

**Ожидание результата:**

При чтении `getBenchmarkRun()` или `listRunsByCase()` вызывается `checkAndTransitionToWaitingComparison()`:
- Если оба run в `WAITING_GATE` — вычисляются git diffs (`BenchmarkDiffService.computeGitDiff()`), diff-of-diffs — benchmark переходит в `WAITING_COMPARISON`.
- Если хотя бы один run завершился ошибкой — benchmark `FAILED`.

**Вердикт `submitVerdict()`:**

1. Пользователь указывает verdict (`A_BETTER` / `B_BETTER` / `EQUAL` / `INCONCLUSIVE`).
2. `approveRunGate()` автоматически апрувит открытые гейты обоих run от имени `BENCHMARK_SYSTEM_USER`.
3. Для каждого run вызывается `gateDecisionService.approveGate()` + `dispatchProcessRunStep()` для продолжения.
4. `BenchmarkRunEntity.status = COMPLETED`.

**Diff-сервис (`BenchmarkDiffService`):**
- `computeGitDiff(run)` — `git diff {targetBranch}` в workspace run → unified diff.
- `computeDiffOfDiffs(diffA, diffB)` — сравнивает два diff текста (что изменилось в подходе A vs B).

### Диаграмма: benchmark flow

```mermaid
sequenceDiagram
    participant Client
    participant BS as BenchmarkService
    participant RSTX as RuntimeStepTxService
    participant RLS as RunLifecycleService
    participant GDS as GateDecisionService
    participant BDS as BenchmarkDiffService

    Client->>BS: startRun(caseId, ...)
    BS->>BS: buildFlow(A), buildFlow(B)
    BS->>RSTX: createRun(runAId, flowA) [REQUIRES_NEW]
    BS->>RSTX: createRun(runBId, flowB) [REQUIRES_NEW]
    BS->>DB: BenchmarkRunEntity(RUNNING, runAId, runBId)
    BS->>TaskExecutor: startRun(runAId)
    BS->>TaskExecutor: startRun(runBId)

    TaskExecutor->>RLS: startRun(runAId) → AI executes
    TaskExecutor->>RLS: startRun(runBId) → AI executes

    Note over RLS: Both runs reach WAITING_GATE (human_approval)

    Client->>BS: getBenchmarkRun(benchmarkRunId)
    BS->>BS: checkAndTransitionToWaitingComparison()
    BS->>BDS: computeGitDiff(runA)
    BS->>BDS: computeGitDiff(runB)
    BS->>BDS: computeDiffOfDiffs(diffA, diffB)
    BS->>DB: BenchmarkRun(WAITING_COMPARISON, diffA, diffB, diffOfDiffs)

    Client->>BS: submitVerdict(benchmarkRunId, verdict, ...)
    BS->>GDS: approveGate(gateA, BENCHMARK_SYSTEM_USER)
    BS->>GDS: approveGate(gateB, BENCHMARK_SYSTEM_USER)
    BS->>RuntimeCommandService: dispatchProcessRunStep(runAId)
    BS->>RuntimeCommandService: dispatchProcessRunStep(runBId)
    BS->>DB: BenchmarkRun(COMPLETED, humanVerdict)
```

### Ключевые классы

| Класс | Роль |
|---|---|
| `BenchmarkService` | CRUD кейсов, запуск, вердикт |
| `BenchmarkDiffService` | git diff и diff-of-diffs |
| `BenchmarkCaseEntity` | хранение кейса |
| `BenchmarkRunEntity` | хранение запуска с diffs и вердиктом |

---

## Приложение: карта классов runtime

```
RuntimeController
└── RuntimeCommandService (фасад)
    ├── RunLifecycleService       createRun, startRun, cancelRun, retryRun, giveUpRun
    ├── RunStepService            processRunStep, executeAiNode, executeCommandNode, openGate, completeTerminalNode
    │   └── NodeExecutionRouter  → AiNodeExecutor, CommandNodeExecutor, HumanApprovalNodeExecutor,
    │                               HumanInputNodeExecutor, TerminalNodeExecutor
    ├── GateDecisionService       submitInput, approveGate, requestRework
    ├── RunPublishService         dispatchPublish, publishRun, createFinalCommit, pushWorkBranch, createPR
    └── GateAskService            ask (чат с AI по контексту гейта)

RuntimeStepTxService  ← вся транзакционная работа с БД (REQUIRES_NEW)
    ├── RunRepository
    ├── NodeExecutionRepository
    ├── GateInstanceRepository
    ├── ArtifactVersionRepository
    └── AuditEventRepository

CodingAgentStrategy (abstract)
    ├── ClaudeCodingAgentStrategy
    ├── QwenCodingAgentStrategy
    └── GigacodeCodingAgentStrategy
```
