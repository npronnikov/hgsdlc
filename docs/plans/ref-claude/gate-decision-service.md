# GateDecisionService — план рефакторинга

Файл: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`  
Текущий размер: **1022 LOC**, 10 зависимостей  
Целевой: **~250 LOC** (3 публичных метода + role/session логика) + 3 collaborators

## Зависимости сейчас

```
ExecutionGateRepository, ExecutionRunRepository,
ExecutionNodeExecutionRepository, ExecutionArtifactVersionRepository,
RuntimeStepTxService, SettingsService, ObjectMapper,
ProcessExecutionPort, WorkspacePort, IdentityPort
```

## Зависимости orchestrator-а после рефакторинга

```
ExecutionGateRepository, ExecutionRunRepository,
GateTxService, AuditTxService,
GateSubmissionValidator, GateCheckpointRollback, GateStepSummaryBuilder,
HumanInputArtifactResolver (Phase 0), IdentityPort
```

---

## Что остаётся в GateDecisionService (~250 LOC)

**Публичные методы:**
- `submitInput(gateId, userId, inputData, artifacts)` :75
- `approveGate(gateId, userId, comment)` :182
- `requestRework(gateId, userId, comment)` :220

**Приватные (decision + session):**
- `enforceGateRole(gate, userId)` :676
- `resolveAllowedRoles(gate)` :683
- `applyTransition(gate, run, decision)` :438 — вызов GateTxService по результату
- `ensureResumeSessionExists(run, gateId)` :658
- `parseSessionPolicy(run)` :650
- `isCheckpointEnabledForReworkTarget(gate)` :640

---

## Выносится: 3 группы методов

### Группа 1 → GateCheckpointRollback (~150 LOC)

**Новый класс:** `application/execution/support/GateCheckpointRollback`  
**Альтернативы:** `WorkspaceRollbackService` | `CheckpointRevertService`  
**Ответственность:** откатить workspace к git-checkpoint при rework (130 LOC в одном методе).

**Зависимости:** `RunGitCommandRunner` (Phase 0), `RunWorkspacePaths` (Phase 0), `WorkspaceFs` (Phase 0), `SettingsService`

| Метод (src line) | Переезжает как |
|---|---|
| `rollbackWorkspaceToCheckpoint(gate, run)` :459 (~130 LOC) | публичный `rollback(gate, run)` |

Оценочный размер: **~150 LOC** (метод + приватные git-вспомогательные)

---

### Группа 2 → GateSubmissionValidator (~150 LOC)

**Новый класс:** `application/execution/support/GateSubmissionValidator`  
**Альтернативы:** `HumanInputValidator` | `GateInputValidator`  
**Ответственность:** валидация и приём submitted artifacts по gate human-input.

**Зависимости:** `HumanInputArtifactResolver` (Phase 0), `ArtifactPathResolver` (Phase 0), `WorkspaceFs` (Phase 0), `ExecutionArtifactVersionRepository`

| Метод (src line) | Переезжает как |
|---|---|
| `validateHumanInputOutputs(gate, run, submission)` :309 | публичный |
| `validateSubmittedArtifact(artifact, submission)` :695 | приватный |
| `isFileEmptyOrBlank(path)` :419 | приватный |
| `decodeBase64(data)` :876 | приватный |
| `recordArtifactVersion(gate, run, artifact, path)` :713 | приватный → делегирует `AuditTxService.recordArtifactVersion` |

Оценочный размер: **~150 LOC**

---

### Группа 3 → GateStepSummaryBuilder (~80 LOC)

**Новый класс:** `application/execution/support/GateStepSummaryBuilder`  
**Альтернативы:** `GateAuditPayloadBuilder` | `GateSummaryFactory`  
**Ответственность:** сборка step-summary payload для трёх типов gate-решений.

**Зависимости:** `JsonPayloads` (Phase 0)

| Метод (src line) | Переезжает как |
|---|---|
| `buildGateSubmitStepSummary(gate, input)` :590 | публичный |
| `buildGateApproveStepSummary(gate, comment)` :602 | публичный |
| `buildGateReworkStepSummary(gate, comment)` :614 | публичный |

Оценочный размер: **~80 LOC**

---

## Phase 0 методы (удаляются из GateDecisionService)

| Метод (src line) | Заменяется |
|---|---|
| `parseFlowSnapshot(run)` :735 | `FlowYamlParser.parse(run.flowSnapshot)` |
| `requireNode(flow, nodeId)` :743 | inline |
| `getGateEntity(gateId)` :755 | inline repo.findById |
| `getRunEntity(runId)` :760 | inline repo.findById |
| `resolveRunWorkspaceRoot(String, UUID)` :765 | `RunWorkspacePaths.resolveRunWorkspaceRoot(...)` |
| `resolveProjectScopeRoot(Path)` :769 | `RunWorkspacePaths.resolveProjectScopeRoot(...)` |
| `resolveRunScopeRoot(Path)` :773 | `RunWorkspacePaths.resolveRunScopeRoot(...)` |
| `resolveRunWorkspaceRoot(RunEntity)` :777 | `RunWorkspacePaths.resolveRunWorkspaceRoot(...)` |
| `resolveNodeExecutionRoot(run, execution)` :785 | `RunWorkspacePaths.resolveNodeExecutionRoot(...)` |
| `resolvePath(run, scopeRaw, value)` :794 | `RunWorkspacePaths.resolvePath(...)` |
| `resolveProducedArtifactPath(...)` :812 | `ArtifactPathResolver.resolveProducedArtifactPath(...)` |
| `resolveArtifactRefPath(...)` :824 | `ArtifactPathResolver.resolveArtifactRefPath(...)` |
| `resolveArtifactRefGlobMatch(...)` :855 | `ArtifactPathResolver.resolveArtifactRefGlobMatch(...)` |
| `isGlobPattern(s)` :851 | `ArtifactPathResolver.isGlobPattern(s)` |
| `fileChecksumOrNull(path)` :884 | `WorkspaceFs.fileChecksumOrNull(...)` |
| `fileSize(path)` :895 | `WorkspaceFs.fileSize(...)` |
| `writeFile(path, data)` :903 | `WorkspaceFs.writeFile(...)` |
| `createDirectories(path)` :912 | `WorkspaceFs.createDirectories(...)` |
| `toArtifactScope(s)` :920 | `ArtifactPathResolver.toArtifactScope(s)` |
| `defaultScope(run)` :924 | `ArtifactPathResolver.defaultScope(run)` |
| `normalizeNodeKind(kind)` :929 | `TextUtil.normalize(kind)` |
| `artifactKeyForPath(path, base)` :947 | `ArtifactPathResolver.artifactKeyForPath(...)` |
| `artifactCompositeKey(nodeId, key)` :957 | `ArtifactPathResolver.artifactCompositeKey(...)` |
| `truncate(s, max)` :965 | `TextUtil.truncate(s, max, null)` |
| `toJson(obj)` :632 | `JsonPayloads.toJson(obj)` |
| `mapOf(Object...)` :975 | `JsonPayloads.mapOf(...)` |
| `normalize(s)` :990 | `TextUtil.normalize(s)` |
| `trimToNull(s)` :997 | `TextUtil.trimToNull(s)` |
| `resolveHumanInputEditableArtifacts(run, node, execution)` :340 | `HumanInputArtifactResolver.resolve(...)` |
| `isProducedArtifactDeclared(flow, nodeId, key)` :400 | `ArtifactPathResolver.isProducedArtifactDeclared(...)` |
| record `HumanInputEditableArtifact` :1005 | `application/execution/result/HumanInputEditableArtifact` |
| record `CommandResult` :1015 | `application/execution/result/CommandResult` |

---

## Миграционный чеклист

- [ ] Phase 0 выполнен (все 30+ дублей убраны из GateDecisionService)
- [ ] Phase 2.1 выполнен (RuntimeStepTxService → GateTxService + AuditTxService)
- [ ] Phase 1.9 GateCheckpointRollback создан, GateDecisionService.requestRework делегирует
- [ ] Phase 1.10 GateSubmissionValidator создан, GateDecisionService.submitInput делегирует
- [ ] Phase 1.11 GateStepSummaryBuilder создан, все 3 публичных метода используют его
- [ ] `wc -l GateDecisionService.java` < 300
- [ ] `./gradlew test` — зелёные
