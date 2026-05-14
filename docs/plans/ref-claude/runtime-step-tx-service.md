# RuntimeStepTxService — план рефакторинга

Файл: `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeStepTxService.java`  
Текущий размер: **1120 LOC**, 36 `@Transactional(REQUIRES_NEW)` методов, 6 зависимостей  
Целевой: **удалён**, заменён 5 TX-сервисами (суммарно ~940 LOC)

## Зависимости сейчас

```
ExecutionRunRepository, ExecutionNodeExecutionRepository,
ExecutionGateRepository, ExecutionArtifactVersionRepository,
ExecutionAuditEventRepository, ObjectMapper
```

## Стратегия расщепления

Каждый из 5 новых классов получает только репозитории, нужные для его агрегата. `@Transactional(REQUIRES_NEW)` сохраняется на всех методах. Helpers (`truncate`, `toJson`, `mapOf`, `trimToNull`) — в Phase 0 (TextUtil + JsonPayloads); из них убирается private-определение.

**Переходная стратегия:** после создания 5 новых сервисов `RuntimeStepTxService` объявить `@Deprecated` и сделать его тонким делегатором на 1 итерацию. Затем обновить всех потребителей (RunStepService, RunLifecycleService, GateDecisionService, RunPublishService) и удалить оригинал.

---

## 1. RunStateTxService (~280 LOC)

**Имена-кандидаты:** `RunStateTxService` | `RunLifecycleTxService` | `RunPersistenceService`  
**Ответственность:** TX-операции над `RunEntity` — создание, переходы статусов, retry, giveUp.

**Зависимости:** `ExecutionRunRepository`, `ExecutionAuditEventRepository`, `ObjectMapper`

| Метод (src line) | Сигнатура | Тип |
|---|---|---|
| `createRun(...)` :56 | `Run createRun(CreateRunCommand)` | публичный |
| `appendAudit(runId, type, data)` :138 | `void appendAudit(...)` | публичный (потребляется многими) |
| `markRunStarted(runId)` :126 | `void markRunStarted(UUID)` | публичный |
| `cancelRun(runId)` :151 | `void cancelRun(UUID)` | публичный |
| `applyTransition(runId, nodeId, result)` :534 | `void applyTransition(...)` | публичный |
| `completeRun(runId, status)` :564 | `void completeRun(UUID, RunStatus)` | публичный |
| `resetRunForValidationRetry(runId)` :820 | `void resetRunForValidationRetry(UUID)` | публичный |
| `resetRunForAgentRetry(runId)` :845 | `void resetRunForAgentRetry(UUID)` | публичный |
| `giveUpRun(runId)` :869 | `void giveUpRun(UUID)` | публичный |
| `failRun(runId, error)` :931 | `void failRun(UUID, String)` | публичный |
| `getRun(runId)` :1098 | private helper | приватный |
| `appendAuditInternal(...)` :1022 | private | приватный |
| `logAuditEvent(...)` :1051 | private | приватный |

Оценочный размер: **~280 LOC** (методы + приватные helpers)

---

## 2. NodeExecutionTxService (~180 LOC)

**Имена-кандидаты:** `NodeExecutionTxService` | `NodeStepTxService` | `StepPersistenceService`  
**Ответственность:** TX-операции над `NodeExecutionEntity`.

**Зависимости:** `ExecutionRunRepository`, `ExecutionNodeExecutionRepository`, `ExecutionAuditEventRepository`, `ObjectMapper`

| Метод (src line) | Сигнатура | Тип |
|---|---|---|
| `createNodeExecution(runId, nodeId, iterationIndex)` :187 | `NodeExecution create(...)` | публичный |
| `markNodeExecutionCheckpoint(executionId, checkpointSha)` :212 | `void markCheckpoint(UUID, String)` | публичный |
| `markNodeExecutionFailed(executionId, error, stepSummary)` :226 | `void markFailed(...)` | публичный |
| `markNodeExecutionSucceeded(executionId, stepSummary)` :268 | `void markSucceeded(...)` | публичный |
| `markNodeExecutionCancelled(executionId)` :297 | `void markCancelled(UUID)` | публичный |
| `assignAgentSession(executionId, sessionId)` :482 | `void assignAgentSession(UUID, String)` | публичный |
| `getNodeExecution(id)` :1103 | private helper | приватный |

Оценочный размер: **~180 LOC**

---

## 3. GateTxService (~180 LOC)

**Имена-кандидаты:** `GateTxService` | `GatePersistenceService` | `HumanGateTxService`  
**Ответственность:** TX-операции над `GateEntity`.

**Зависимости:** `ExecutionGateRepository`, `ExecutionAuditEventRepository`, `ObjectMapper`

| Метод (src line) | Сигнатура | Тип |
|---|---|---|
| `openGate(runId, executionId, gateType, payload)` :318 | `Gate openGate(...)` | публичный |
| `markGateValidationFailed(gateId, errors)` :364 | `void markValidationFailed(UUID, List)` | публичный |
| `submitGateInput(gateId, input, artifacts)` :391 | `void submitInput(...)` | публичный |
| `approveGate(gateId, comment, stepSummary)` :406 | `void approve(...)` | публичный |
| `requestRework(gateId, comment, stepSummary, checkpointSha)` :438 | `void requestRework(...)` | публичный |
| `appendFeatureRequestClarification(gateId, message)` :508 | `void appendClarification(UUID, String)` | публичный |
| `getGate(id)` :1113 | private helper | приватный |

Оценочный размер: **~180 LOC**

---

## 4. PublishPipelineTxService (~210 LOC)

**Имена-кандидаты:** `PublishPipelineTxService` | `PublishStateTxService` | `RunPublishTxService`  
**Ответственность:** TX-операции для publish-pipeline Run.

**Зависимости:** `ExecutionRunRepository`, `ExecutionAuditEventRepository`, `ObjectMapper`

| Метод (src line) | Сигнатура | Тип |
|---|---|---|
| `markRunWaitingPublish(runId)` :603 | `void markWaiting(UUID)` | публичный |
| `markPublishRunning(runId)` :655 | `void markRunning(UUID)` | публичный |
| `markPublishCommitSucceeded(runId, commitSha)` :688 | `void markCommitSucceeded(UUID, String)` | публичный |
| `markPublishCommitSkipped(runId)` :706 | `void markCommitSkipped(UUID)` | публичный |
| `markPublishPushSucceeded(runId)` :723 | `void markPushSucceeded(UUID)` | публичный |
| `markPublishPrSucceeded(runId, prUrl)` :734 | `void markPrSucceeded(UUID, String)` | публичный |
| `markPublishFailed(runId, error)` :757 | `void markFailed(UUID, String)` | публичный |
| `markPublishCompleted(runId)` :792 | `void markCompleted(UUID)` | публичный |
| `resetPublishForRetry(runId)` :899 | `void resetForRetry(UUID)` | публичный |
| `getRun(runId)` | private helper (дублируется из RunStateTxService, вынести в private метод) | приватный |

Оценочный размер: **~210 LOC**

---

## 5. AuditTxService (~90 LOC)

**Имена-кандидаты:** `AuditTxService` | `ExecutionAuditTxService` | `AuditPersistenceService`  
**Ответственность:** TX-запись audit-событий и версий артефактов.

**Зависимости:** `ExecutionAuditEventRepository`, `ExecutionArtifactVersionRepository`, `ObjectMapper`

| Метод (src line) | Сигнатура | Тип |
|---|---|---|
| `appendAudit(runId, type, data)` :138 | `void appendAudit(UUID, String, Map)` | публичный |
| `recordArtifactVersion(runId, nodeId, executionId, key, path, hash, size)` :960 | `void recordArtifactVersion(...)` | публичный |
| `appendAuditInternal(...)` :1022 | private | приватный |
| `logAuditEvent(...)` :1051 | private | приватный |

Оценочный размер: **~90 LOC**

> **Примечание:** `appendAudit` сейчас определён в `RuntimeStepTxService` и используется внутри него. Если AuditTxService выделяется, то RunStateTxService, NodeExecutionTxService, GateTxService — все начинают зависеть от AuditTxService. Альтернатива: оставить appendAudit как приватный в каждом TX-сервисе (дублирование 90 LOC × 4). Рекомендуется отдельный `AuditTxService` — зависимость оправдана.

---

## Phase 0 helpers в RuntimeStepTxService (удаляются)

| Метод | Заменяется |
|---|---|
| `truncate(s, max)` :1065 | `TextUtil.truncate(s, max, "{}")` (особый null-fallback для JSON payload) |
| `toJson(obj)` :1075 | `JsonPayloads.toJson(obj)` |
| `mapOf(Object...)` :1083 | `JsonPayloads.mapOf(...)` |
| `trimToNull(s)` :1113 | `TextUtil.trimToNull(s)` |

---

## Потребители RuntimeStepTxService (нужно обновить после Phase 2.1)

После создания 5 TX-сервисов найти все `@Autowired RuntimeStepTxService` и обновить:

```bash
git grep -n 'RuntimeStepTxService\|runtimeStepTxService' backend/src/main/java/ | grep -v RuntimeStepTxService.java
```

Ожидаемые потребители:
- `RunStepService.java` — сейчас `runtimeStepTxService.createNodeExecution(...)`, `runtimeStepTxService.markNodeExecution*`, `runtimeStepTxService.applyTransition(...)`, `runtimeStepTxService.appendAudit(...)` → переключаются на `NodeExecutionTxService`, `RunStateTxService`, `AuditTxService`
- `RunLifecycleService.java` — `runtimeStepTxService.createRun(...)`, `runtimeStepTxService.cancelRun(...)`, etc. → `RunStateTxService`
- `GateDecisionService.java` → `GateTxService`, `AuditTxService`
- `RunPublishService.java` → `PublishPipelineTxService`
- `GateAskService.java` — проверить

---

## Миграционный чеклист

- [ ] Phase 0 выполнен (TextUtil, JsonPayloads убраны из RuntimeStepTxService)
- [ ] AuditTxService создан (90 LOC)
- [ ] RunStateTxService создан (280 LOC)
- [ ] NodeExecutionTxService создан (180 LOC)
- [ ] GateTxService создан (180 LOC)
- [ ] PublishPipelineTxService создан (210 LOC)
- [ ] RuntimeStepTxService объявлен `@Deprecated`, делегирует в новые сервисы
- [ ] Все потребители обновлены с `@Autowired` на новые TX-сервисы
- [ ] `RuntimeStepTxService.java` удалён
- [ ] `./gradlew test --tests "ArchitectureTest"` — зелёный
- [ ] `./gradlew test` — зелёные
