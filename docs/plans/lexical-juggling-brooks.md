# Чекпоинты и сессии кодинг-агента: единый механизм revisit

## Цель

Привести в порядок три связанных механизма:

1. **Чекпоинты** — git-снэпшот перед каждой AI/COMMAND нодой, чтобы откат всегда был возможен независимо от конфигурации YAML.
2. **Revisit** — унифицированный пайплайн возврата к ноде для всех трёх источников: human gate, AI dynamic routing, retry-policy.
3. **Сессии агента** — корректная передача `session_policy` и `keep_changes` через все три пути.

---

## Проблемы в текущем коде

| Проблема | Где |
|---|---|
| Чекпоинт создаётся только при `checkpoint_before_run: true` в YAML — без него `GateCheckpointRollback` бросает `CHECKPOINT_NOT_FOUND_FOR_REWORK`, а `GateDecisionPolicyService` принудительно форсит `keepChanges=true` | `NodeCheckpointService`, `GateDecisionPolicyService`, `GateCheckpointRollback` |
| AI dynamic routing `on_rework` handler не имеет поля `keep_changes` в YAML и не делает git rollback | `HandlerConfig`, `AiNodeExecutionService` |
| При retry-policy нода НЕ откатывает workspace перед следующим attempt'ом | `RunStepService` |
| `session_policy` и `keep_changes` передаются непоследовательно: в gate есть, в AI handler — нет `keep_changes` | `HandlerConfig`, `GateStepSummaryBuilder` |

---

## Решения

### 1. Чекпоинт — инвариант

Перед каждым dispatch AI или COMMAND ноды:

```
git add -A && git commit --allow-empty -m "checkpoint:pre:<runId>:<nodeId>:attempt-<N>"
pre_attempt_sha = git rev-parse HEAD  →  NodeExecutionEntity.preAttemptSha
```

**Зачем pre-run, а не post-run:** human gate открывается после работы ноды. `pre_attempt_sha` нужен как reference point уже в момент, когда человек смотрит изменения — UI строит `git diff pre_attempt_sha HEAD`. Если коммитить после, этот reference point появится слишком поздно.

**Нода B видит работу A:** pre-run checkpoint для B делает `git add -A`, который захватывает незакоммиченные изменения A. Конфликта нет.

**`.hgsdlc/`** — уже в `.gitignore`, трогать не надо. `git reset --hard` эту папку не затрагивает: attempt-1 остаётся на диске даже после retry-отката.

Поле `checkpoint_before_run` удаляется из YAML-схемы и БД. Старые snapshots его игнорируют (`@JsonIgnoreProperties(ignoreUnknown = true)` уже стоит на `NodeModel`).

### 2. Единый revisit-пайплайн

Новый `RevisitOrchestrationService` содержит логику, которая сейчас рассыпана по `GateDecisionService.requestRework`, `GateCheckpointRollback`, `GateTxService` и отсутствует в AI/COMMAND dynamic routing.

```java
record RevisitDecision(
    String sourceNodeId,
    String sourceRoute,       // имя обработчика (у gate всегда "on_rework")
    String targetNodeId,
    boolean keepChanges,
    ReworkSessionPolicy sessionPolicy,
    String reworkInstruction,
    String comment
) {}
```

`RevisitOrchestrationService.revisit(Run run, RevisitDecision decision)`:

1. Валидировать `targetNodeId` — AI или COMMAND нода в `flowSnapshot`.
2. `RevisitWorkspaceService.apply(run, target, keepChanges)`:
   - `true` → no-op
   - `false` → `git reset --hard target.lastAttempt.preAttemptSha && git clean -fd`
3. `RunStateTxService.applyTransition(run, targetNodeId)`.
4. Audit `revisit_requested` — включить все поля `RevisitDecision`: `sourceNodeId`, `sourceRoute`, `targetNodeId`, `keepChanges`, `sessionPolicy`, `reworkInstruction`, `comment`.

Step-summary **не трогается внутри `RevisitOrchestrationService`** — каждый источник управляет им самостоятельно до вызова revisit (см. ниже).

---

### Алгоритм по типу источника revisit

#### Gate (human_approval / human_input)

`GateDecisionService.requestRework` получает `ReworkGateCommand`. Поток:

1. `GateStepSummaryBuilder` записывает step-summary gate-execution **целиком** (до вызова revisit):
   ```json
   {
     "route": "on_rework",
     "decision": "rework",
     "keep_changes": true,
     "session_policy": "resume_previous_session",
     "rework_instruction": "...",
     "comment": "...",
     "actions": ["user_requested_rework"]
   }
   ```
   `route` у гейта всегда `"on_rework"` — фиксированная семантика human gate.

2. `GateDecisionService` строит `RevisitDecision` из полей step-summary (они уже записаны) и вызывает `RevisitOrchestrationService.revisit(...)`.

---

#### AI нода (dynamic routing)

Агент завершил работу и записал `step-summary.json` — этот файл **не изменяется**:
```json
{
  "route": "<произвольное имя — задаёт пользователь в FLOW.yaml>",
  "rework_instruction": "...",
  "actions": [...]
}
```

`AiNodeExecutionService` по `route` из step-summary находит `HandlerConfig` в FLOW.yaml. Если handler задаёт `transition` на другую ноду — строит `RevisitDecision` из `HandlerConfig` + step-summary и вызывает `RevisitOrchestrationService.revisit(...)`.

```java
RevisitDecision.of(
    sourceNodeId    = currentNodeId,
    sourceRoute     = stepSummary.route,          // имя обработчика как есть
    targetNodeId    = handlerConfig.transition,
    keepChanges     = handlerConfig.keepChanges,  // из FLOW.yaml
    sessionPolicy   = handlerConfig.sessionPolicy,// из FLOW.yaml
    reworkInstruction = stepSummary.reworkInstruction,
    comment         = null
)
```

---

#### COMMAND нода (dynamic routing)

Аналогично AI ноде. `CommandNodeExecutionService` читает step-summary (написан командой), находит `HandlerConfig` по `route`, строит `RevisitDecision` из тех же источников. Step-summary не изменяется.

---

#### Retry (любая нода, ошибка из `on_errors`)

`RunStepService` строит `RevisitDecision` автоматически:
- `keepChanges = false`
- `sessionPolicy = RESUME_PREVIOUS_SESSION`
- `sourceRoute = "retry"`
- `reworkInstruction = null`

Step-summary не задействован.

---

### 3. keep_changes и session_policy — откуда берутся

| Источник | session_policy | keep_changes |
|---|---|---|
| Human gate | из `ReworkGateCommand` → step-summary → `RevisitDecision` | то же |
| AI dynamic routing | из `HandlerConfig` в FLOW.yaml | из `HandlerConfig` (**добавить поле**) |
| COMMAND dynamic routing | из `HandlerConfig` в FLOW.yaml | из `HandlerConfig` (**добавить поле**) |
| Retry | всегда `RESUME_PREVIOUS_SESSION` | всегда `false` |

Пример `HandlerConfig` в FLOW.yaml после изменений:
```yaml
needs_revision:                        # имя произвольное
  transition: ai-develop
  session_policy: resume_previous_session
  keep_changes: true
  max_loop_count: 3
```

---

## Диаграмма выполнения

```
RunStepService.executeCurrentNode
  ├── createNodeExecution(nodeId, attempt = max+1)
  ├── CheckpointService.takePreAttemptCheckpoint(run, nodeExecution)
  │     git add -A && git commit --allow-empty "checkpoint:pre:..."
  │     preAttemptSha = git rev-parse HEAD → nodeExecution
  ├── dispatch AI/COMMAND node
  │     AiNodeExecutionService.execute
  │       ├── resolveReworkContext → session_policy из step[sourceNode]
  │       ├── selectAgentSession   → SUCCEEDED-фильтр
  │       ├── assignAgentSession
  │       └── invokeStrategy (agent работает)
  │
  ├── [успех] markNodeExecutionSucceeded → gate / next node
  │
  └── [ошибка в on_errors] retry-policy
        RevisitOrchestrationService.revisit(keepChanges=false, RESUME_PREVIOUS_SESSION)
          → git reset --hard preAttemptSha
          → новый attempt

[Human gate: пользователь выбирает keepChanges + sessionPolicy]
  GateDecisionService.requestRework
    → RevisitOrchestrationService.revisit(decision)

[AI dynamic routing: route=on_rework в step-summary]
  AiNodeExecutionService (после получения summary)
    → RevisitOrchestrationService.revisit(decision из HandlerConfig)
```

---

## Файлы

### Миграции

| Файл | Содержимое |
|---|---|
| `053-revisit-checkpoint-fields.sql` | `ALTER TABLE node_executions DROP COLUMN IF EXISTS checkpoint_enabled; ALTER TABLE node_executions RENAME COLUMN checkpoint_commit_sha TO pre_attempt_sha; ALTER TABLE node_executions RENAME COLUMN checkpoint_created_at TO pre_attempt_created_at;` |
| `db.changelog-master.yaml` | зарегистрировать `053-revisit-checkpoint-fields.sql` |

### Backend — domain

| Файл | Изменение |
|---|---|
| [NodeExecutionEntity.java](backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionEntity.java) | `checkpointCommitSha → preAttemptSha`, `checkpointCreatedAt → preAttemptCreatedAt`, удалить `checkpointEnabled` |
| [ReworkSessionPolicy.java](backend/src/main/java/ru/hgd/sdlc/domain/execution/ReworkSessionPolicy.java) | без изменений |
| [RevisitDecision.java](backend/src/main/java/ru/hgd/sdlc/domain/execution/RevisitDecision.java) | **NEW** record DTO |

### Backend — application

| Файл | Изменение |
|---|---|
| [NodeCheckpointService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/support/NodeCheckpointService.java) | переименовать в `CheckpointService`; убрать условие `checkpoint_before_run==true`; метод `takePreAttemptCheckpoint(run, nodeExecution)` |
| [RunStepService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java) | вызов `takePreAttemptCheckpoint` перед каждым dispatch; при retry — вызов `RevisitOrchestrationService` |
| [RevisitWorkspaceService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java) | **NEW** — `apply(run, target, keepChanges)`: при `false` → `git reset --hard && git clean -fd` |
| [RevisitOrchestrationService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/service/RevisitOrchestrationService.java) | **NEW** — единый пайплайн revisit |
| [GateCheckpointRollback.java](backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateCheckpointRollback.java) | удалить (заменён `RevisitWorkspaceService`) |
| [GateDecisionService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java) | `requestRework` строит `RevisitDecision`, делегирует `RevisitOrchestrationService` |
| [GateDecisionPolicyService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateDecisionPolicyService.java) | убрать принудительный `keepChanges=true` при отсутствии чекпоинта; убрать флаги `discardAvailable=false` |
| [GatePayloadBuilder.java](backend/src/main/java/ru/hgd/sdlc/application/execution/support/GatePayloadBuilder.java) | `discard_available` всегда `true`; удалить константы `REWORK_REASON_TARGET_CHECKPOINT_*` |
| [GateStepSummaryBuilder.java](backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateStepSummaryBuilder.java) | добавить `keep_changes` в step_summary рядом с `session_policy` |
| [AiNodeExecutionService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java) | dynamic routing `on_rework` → строит `RevisitDecision` из `HandlerConfig`, вызывает `RevisitOrchestrationService`; `selectAgentSession` фильтр по `status=SUCCEEDED` |
| [GateTxService.java](backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateTxService.java) | `appendFeatureRequestClarification` вызывается из `RevisitOrchestrationService` при `appendToFeatureRequest=true` |
| [HandlerConfig.java](backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/HandlerConfig.java) | добавить `@JsonProperty("keep_changes") Boolean keepChanges`, `@JsonProperty("append_to_feature_request") Boolean appendToFeatureRequest` |
| [NodeModel.java](backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java) | удалить `checkpointBeforeRun` |
| [FlowValidator.java](backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java) | удалить проверку `checkpoint_before_run`; добавить валидацию `keep_changes` в `on_rework` handler |

### Backend — adapters

| Файл | Изменение |
|---|---|
| [ExecutionNodeExecutionRepository.java](backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/ExecutionNodeExecutionRepository.java) | добавить метод с фильтром `status=SUCCEEDED` для поиска sessionId |
| [DefaultWorkspaceAdapter.java](backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultWorkspaceAdapter.java) | при старте run в не-git workspace: `git init && git commit --allow-empty -m "init"` |

### Frontend

| Что | Изменение |
|---|---|
| Gate-decision UI | чекбокс «discard changes» всегда enabled (нет больше серого состояния) |

### FLOW.yaml

| Файл | Изменение |
|---|---|
| [hgdlc-light-development-flow/1.0/FLOW.yaml](docs/aidlc/flows/hgdlc-light-development-flow/1.0/FLOW.yaml) | удалить `checkpoint_before_run` из всех нод; добавить `keep_changes: true` в `ai-code-review.on_rework` |

---

## Последовательность реализации

1. Миграция `053-revisit-checkpoint-fields.sql` + регистрация.
2. `NodeExecutionEntity` — переименовать поля, удалить `checkpointEnabled`.
3. `RevisitDecision` record (domain).
4. `CheckpointService` — убрать условие `checkpoint_before_run`, метод `takePreAttemptCheckpoint`.
5. `DefaultWorkspaceAdapter` — git init при пустом workspace.
6. `RunStepService` — `takePreAttemptCheckpoint` перед каждым dispatch.
7. `RevisitWorkspaceService` (новый).
8. `RevisitOrchestrationService` (новый).
9. `GateDecisionService.requestRework` → делегировать.
10. `AiNodeExecutionService` — dynamic routing через `RevisitOrchestrationService`; SUCCEEDED-фильтр.
11. `RunStepService` — retry через `RevisitOrchestrationService`.
12. `GateDecisionPolicyService` — убрать downgrade-ы.
13. `GatePayloadBuilder` — `discard_available` всегда `true`.
14. `GateStepSummaryBuilder` — добавить `keep_changes`.
15. `HandlerConfig` — добавить `keep_changes`, `append_to_feature_request`.
16. `NodeModel` + `FlowValidator` — удалить `checkpoint_before_run`.
17. `GateTxService.appendFeatureRequestClarification` — вызов из `RevisitOrchestrationService`.
18. `GateCheckpointRollback` — удалить.
19. FLOW.yaml — убрать `checkpoint_before_run`, добавить `keep_changes`.
20. Тесты.

---

## Верификация

### Backend (`./gradlew test`)

- `CheckpointServiceTest` — `takePreAttemptCheckpoint` делает commit и сохраняет sha; пустой репо инициализируется.
- `RevisitWorkspaceServiceTest` — `keepChanges=true` → no-op; `keepChanges=false` → `git reset --hard`.
- `RevisitOrchestrationServiceTest` — gate-источник и AI dynamic-routing; step_summary содержит `keep_changes` и `session_policy`; audit записан.
- `RunStepServiceTest` — retry делает `git reset --hard preAttemptSha` до нового attempt.
- `GateDecisionPolicyServiceTest` — discard всегда доступен.
- `AiNodeExecutionServiceTest` — FAILED sessionId не подбирается; fallback → NEW_SESSION.
- `ArchitectureTest` (ArchUnit) — слоёвые правила сохранены.

### Интеграционный сценарий (MockMvc)

1. Run на flow `aiA → humanGate → aiA`. aiA создаёт `a.md`.
2. Rework `keepChanges=false, RESUME_PREVIOUS_SESSION` → `git rev-parse HEAD == attempt1.preAttemptSha`, `a.md` отсутствует, `attempt2.agentSessionId == attempt1.agentSessionId`.
3. Rework `keepChanges=true, NEW_SESSION` → `a.md` сохранён, новый sessionId.
4. Retry по ошибке → `git reset --hard` произошёл до attempt2.

### Ручной тест

```bash
docker compose -f deploy/compose.dev.yaml up -d
cd backend && SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun
cd frontend && npm run dev
```

- `approve-implementation-plan` → rework `keepChanges=false` → AI стартует с чистого workspace.
- `ai-code-review` critical → `on_rework` к `ai-develop` с `keep_changes: true` → AI работает поверх изменений.
