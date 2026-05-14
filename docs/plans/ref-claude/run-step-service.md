# RunStepService — план рефакторинга

Файл: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java`  
Текущий размер: **2579 LOC**, 14 зависимостей  
Целевой размер: **~250 LOC** (tick-loop orchestrator) + 6 collaborators + перенос в GitReviewService

## Зависимости сейчас

```
ExecutionRunRepository, ExecutionNodeExecutionRepository,
ExecutionArtifactVersionRepository, ExecutionAuditEventRepository,
RuntimeStepTxService, ExecutionTraceBuilder, ObjectMapper,
JsonSchemaValidator, SettingsService, NodeExecutionRouter,
ProcessExecutionPort, WorkspacePort, ClockPort, RunPublishService,
InstructionTemplateRenderer, StepContextResolver,
Map<String, CodingAgentPort> strategies
```

## Зависимости orchestrator-а после рефакторинга

```
ExecutionRunRepository, ExecutionNodeExecutionRepository,
NodeExecutionRouter, RunStateTxService, NodeExecutionTxService,
ClockPort
```

Остальные 8+ зависимостей переезжают в collaborators вместе с методами.

---

## Что остаётся в RunStepService (~250 LOC)

**Публичные методы:**
- `processRunStep(runId)` :127 — tick orchestrator
- `processCurrentNode(run)` :200 — single-node tick wrapper

**Приватные (tick-loop):**
- `executeCurrentNode(run, node, execution)` :145
- `applyTransition(run, nodeId, result)` :1324
- `failRun(run, ex)` :1346
- `createNodeExecution(run, node)` :1350
- `scheduleAutoRetryIfEligible(run, execution)` :204
- `countConsecutiveRetryableFailures(run)` :256
- `resolveAiRetryPolicy(run, node)` :272
- `resolveTerminalStatus(run)` :969
- `isRunCancelled(run)` :2023
- `isRunTerminal(run)` :2029
- `normalizeNodeKind(kind)` :2033
- `skipOrOpenGate(run, node, execution)` :671
- `completeTerminalNode(run, node, execution)` :716
- `shouldSkipGate(run, node)` :703
- `firstAllowedRole(roles)` :2011

**Nested types (остаются):**
- `record RetryPolicy` :2380
- `class NodeFailureException` :2385
- `class RunCancelledException` :2574

---

## Выносится: 7 групп методов

### Группа B → AiNodeExecutor (~280 LOC)

**Новый класс:** `application/execution/service/AiNodeExecutor`  
**Альтернативы:** `AiNodeStrategy` | `AiNodeHandler`  
**Реализует:** существующий `NodeExecutorPort` (регистрируется в `NodeExecutionRouter`)  
**Ответственность:** выполнить AI-ноду — выбрать стратегию агента, отрендерить промпт, разрулить rework, дёрнуть TX-сервисы.

Зависимости: `InstructionTemplateRenderer`, `StepContextResolver`, `NodeExecutionTxService`, `SettingsService`, `Map<String, CodingAgentPort>`, `RunStepService` (для `skipOrOpenGate`, `applyTransition` — или порт обратного вызова)

| Метод (src line) | Переезжает как |
|---|---|
| `executeAiNode(run, node, execution)` :299 | публичный `execute(ctx)` |
| `renderAiNodeInstructionTemplate(...)` :526 | приватный |
| `resolveReworkContext(run, execution)` :1357 | приватный |
| `selectAgentSession(run, node)` :1430 | приватный |
| `resolveCodingAgentStrategy(run)` :727 | приватный |
| `resolveReworkDiscardAvailability(run, execution)` :818 | приватный |
| nested `record ReworkContext` :2569 | переезжает |
| nested `record AgentSessionSelection` :2563 | переезжает |
| nested `record ReworkDiscardAvailability` :2372 | переезжает |

Оценочный размер: **~280 LOC**

---

### Группа C → CommandNodeExecutor (~140 LOC)

**Новый класс:** `application/execution/service/CommandNodeExecutor`  
**Альтернативы:** `CommandNodeStrategy` | `ShellNodeExecutor`  
**Реализует:** `NodeExecutorPort`  
**Ответственность:** выполнить command-ноду через `ProcessExecutionPort`.

Зависимости: `ProcessExecutionPort`, `WorkspaceFs` (Phase 0), `RunWorkspacePaths` (Phase 0), `NodeExecutionTxService`

| Метод (src line) | Переезжает как |
|---|---|
| `executeCommandNode(run, node, execution)` :544 | публичный `execute(ctx)` |
| `resolveCommandArgs(node, run)` :989 | приватный |
| `executeCommand(run, node, execution, args)` :1008 | приватный |
| `runProcess(command, workDir, stdoutPath, stderrPath)` :1048 | приватный |
| `readFile(path)` :1072 | приватный |

Оценочный размер: **~140 LOC**

---

### Группа G → NodeCheckpointService (~180 LOC)

**Новый класс:** `application/execution/support/NodeCheckpointService`  
**Альтернативы:** `PreExecutionCheckpoint` | `WorkspaceCheckpointWriter`  
**Ответственность:** создать git-checkpoint (commit) перед запуском AI-ноды.

Зависимости: `RunGitCommandRunner` (Phase 0), `NodeExecutionTxService`, `WorkspaceFs` (Phase 0), `RunWorkspacePaths` (Phase 0), `SettingsService`

| Метод (src line) | Переезжает как |
|---|---|
| `createCheckpointBeforeExecution(run, node, execution)` :1478 | публичный |
| `configureCheckpointGitIdentity(workDir)` :1557 | приватный |
| `runGitCommand(run, execution, opName, args, stdout, stderr)` :1591 | делегирует в `RunGitCommandRunner` |
| `ensureGitCommandSuccess(result, opName)` :1635 | приватный |
| `parseCheckpointSha(stdoutPath)` :1648 | приватный |

Оценочный размер: **~180 LOC**

---

### Группа D → StepSummaryService (~190 LOC)

**Новый класс:** `application/execution/support/StepSummaryService`  
**Альтернативы:** `StepSummaryReader` | `StepSummaryExtractor`  
**Ответственность:** прочитать, распарсить и валидировать step-summary.

Зависимости: `JsonSchemaValidator`, `ObjectMapper`, `WorkspaceFs` (Phase 0), `RunWorkspacePaths` (Phase 0)

| Метод (src line) | Переезжает как |
|---|---|
| `extractStepSummary(run, node, execution, agent)` :2446 | публичный |
| `extractStepSummaryFromFile(path)` :2454 | приватный |
| `extractStepSummaryFromStdout(stdoutPath)` :2468 | приватный |
| `resolveStepSummaryPath(run, node, execution)` :2494 | приватный |
| `parseStepSummary(json)` :2498 | приватный |
| `validateStepSummaryOrThrow(summary, schema)` :2514 | приватный |
| `resolveStepSummarySchemaPath(node)` :2549 | приватный |
| `extractStepSummaryRoute(json)` :1406 | приватный |
| `extractStringFromJson(json, key)` :1418 | приватный |

Оценочный размер: **~190 LOC**

---

### Группа E → GatePayloadBuilder (~150 LOC)

**Новый класс:** `application/execution/support/GatePayloadBuilder`  
**Альтернативы:** `HumanGatePayloadAssembler` | `GateContextAssembler`  
**Ответственность:** собрать payload для human-gate (контекст артефактов + git-summary).

Зависимости: `HumanInputArtifactResolver` (Phase 0), `ArtifactPathResolver` (Phase 0), `WorkspaceFs` (Phase 0), `RunWorkspacePaths` (Phase 0), `GitReviewService`

| Метод (src line) | Переезжает как |
|---|---|
| `buildGatePayload(run, node, execution)` :747 | публичный |
| `appendGitSummaryPayload(map, run, node, execution)` :801 | приватный |
| `resolveGateContextArtifacts(run, node, execution)` :850 | приватный |
| `resolveHumanInputOutputArtifacts(run, node, execution)` :883 | приватный |
| `createHumanInputOutputFiles(run, node, execution, editableArtifacts)` :905 | приватный |
| `readFileContent(path)` :931 | приватный |
| `readInlineArtifactContent(artifact)` :947 | приватный |
| `byRefArtifactContext(run, node, execution, artifact)` :960 | приватный |
| nested `record InlineArtifactContext` :2347 | переезжает |

Оценочный размер: **~150 LOC**

---

### Группа F → ArtifactMaterializer (~220 LOC)

**Новый класс:** `application/execution/support/ArtifactMaterializer`  
**Альтернативы:** `NodeOutputMaterializer` | `ArtifactSnapshotService`  
**Ответственность:** создать/валидировать артефакты по результатам исполнения ноды, снапшотить мутации.

Зависимости: `ArtifactPathResolver` (Phase 0), `WorkspaceFs` (Phase 0), `RunWorkspacePaths` (Phase 0), `AuditTxService`, `ExecutionArtifactVersionRepository`, `ObjectMapper`

| Метод (src line) | Переезжает как |
|---|---|
| `materializeDeclaredArtifacts(run, node, execution)` :1089 | публичный |
| `renderArtifactContent(run, node, execution, artifact)` :1109 | приватный |
| `validateNodeOutputs(run, node, execution)` :1143 | публичный |
| `snapshotMutations(run, node, execution)` :1206 | публичный |
| `snapshotGlobProducedArtifacts(run, node, execution)` :1221 | приватный |
| `validateGlobArtifact(run, node, execution, artifact)` :1827 | приватный |
| `relativizePath(base, path)` :1938 | приватный |
| `recordArtifactVersion(run, node, execution, key, path)` :1982 | приватный |
| `resolveExecutionContext(run, node, execution)` :1250 | приватный |

Оценочный размер: **~220 LOC**

---

### Группа H → расширить GitReviewService (+200 LOC)

**Цель:** `application/execution/service/GitReviewService.java` (текущий 471 LOC → ~670 LOC)  
**Альтернатива:** новый `application/execution/support/GitChangesReader` (если GitReviewService превысит 700 LOC)  
**Ответственность:** читать git-status / numstat workspace-а (уже частично там есть).

| Метод (src line) | Переезжает как |
|---|---|
| `listGitChanges(run, execution)` :2070 | публичный (merge с аналогом в GitReviewService) |
| `readUntrackedNumstat(workDir)` :2096 | приватный |
| `expandGitPaths(workDir, paths)` :2112 | приватный |
| `runGitQuery(workDir, args)` :2142 | делегирует в `RunGitCommandRunner` |
| `parseGitStatusPaths(output)` :2169 | приватный |
| `parseGitNumstat(output)` :2190 | приватный |
| `normalizeNumstatPath(path)` :2214 | приватный (аналог уже есть в GitReviewService :291) |
| `parseIntSafe(s)` :2226 | приватный |
| `inferGitStatus(statusLine)` :2234 | приватный |
| nested `record GitNumstat` :2341 | переезжает (или сливается с существующей структурой в GitReviewService) |

---

## Phase 0 методы (удаляются без замены в RunStepService)

Заменяются вызовами Phase 0 helpers:

| Метод | Заменяется |
|---|---|
| `resolveRunWorkspaceRoot(String, UUID)` :1765 | `RunWorkspacePaths.resolveRunWorkspaceRoot(...)` |
| `resolveRunWorkspaceRoot(RunEntity)` :1777 | `RunWorkspacePaths.resolveRunWorkspaceRoot(...)` |
| `resolveProjectScopeRoot(Path)` :1769 | `RunWorkspacePaths.resolveProjectScopeRoot(...)` |
| `resolveRunScopeRoot(Path)` :1773 | `RunWorkspacePaths.resolveRunScopeRoot(...)` |
| `resolveProjectRoot(run)` :1785 | `RunWorkspacePaths.resolveProjectRoot(...)` |
| `resolveNodeExecutionRoot(run, execution)` :1789 | `RunWorkspacePaths.resolveNodeExecutionRoot(...)` |
| `resolvePath(run, scopeRaw, value)` :1798 | `RunWorkspacePaths.resolvePath(...)` |
| `isGlobPattern(s)` :1816 | `RunWorkspacePaths.isGlobPattern(s)` |
| `resolveGlobBase(path, pattern)` :1820 | `RunWorkspacePaths.resolveGlobBase(...)` |
| `parseFlowSnapshot(run)` :1740 | выносится в utility/domain |
| `requireNode(flow, nodeId)` :1748 | аналогично |
| `getRunEntity(runId)` :1760 | inline или в repo |
| `writeFile(path, data)` :1965 | `WorkspaceFs.writeFile(...)` |
| `createDirectories(path)` :1974 | `WorkspaceFs.createDirectories(...)` |
| `fileChecksumOrNull(path)` :1946 | `WorkspaceFs.fileChecksumOrNull(...)` |
| `fileSize(path)` :1957 | `WorkspaceFs.fileSize(...)` |
| `resolveProducedArtifactPath(...)` :1871 | `ArtifactPathResolver.resolveProducedArtifactPath(...)` |
| `resolveArtifactRefPath(...)` :1884 | `ArtifactPathResolver.resolveArtifactRefPath(...)` |
| `resolveArtifactRefGlobMatch(...)` :1912 | `ArtifactPathResolver.resolveArtifactRefGlobMatch(...)` |
| `isProducedArtifactDeclared(...)` :1720 | `ArtifactPathResolver.isProducedArtifactDeclared(...)` |
| `resolveHumanInputEditableArtifacts(...)` :1660 | `HumanInputArtifactResolver.resolve(...)` |
| `artifactKeyForPath(...)` :2051 | `ArtifactPathResolver.artifactKeyForPath(...)` |
| `artifactKeyForGlobMatch(...)` :2061 | `ArtifactPathResolver.artifactKeyForGlobMatch(...)` |
| `toArtifactScope(s)` :2002 | `ArtifactPathResolver.toArtifactScope(s)` |
| `defaultScope(run)` :2006 | `ArtifactPathResolver.defaultScope(run)` |
| `truncate(s, max)` :1079 | `TextUtil.truncate(s, max, null)` |
| `toJson(obj)` :2333 | `JsonPayloads.toJson(obj)` |
| `mapOf(Object...)` :2269 | `JsonPayloads.mapOf(...)` |
| `normalize(s)` :2284 | `TextUtil.normalize(s)` |
| `trimToNull(s)` :2325 | `TextUtil.trimToNull(s)` |
| record `HumanInputEditableArtifact` :2354 | `application/execution/result/HumanInputEditableArtifact` |
| record `CommandResult` :2364 | `application/execution/result/CommandResult` |

---

## Миграционный чеклист

- [ ] Phase 0 выполнен (все 8 shared helpers созданы и задействованы)
- [ ] Phase 1.1 NodeCheckpointService создан, RunStepService делегирует
- [ ] Phase 1.2 git-status группа перенесена в GitReviewService
- [ ] Phase 1.3 StepSummaryService создан, RunStepService делегирует
- [ ] Phase 1.4 GatePayloadBuilder создан, RunStepService делегирует
- [ ] Phase 1.5 ArtifactMaterializer создан, RunStepService делегирует
- [ ] Phase 2.1 RuntimeStepTxService → 5 TX-сервисов (RunStep меняет зависимости)
- [ ] Phase 2.2 AiNodeExecutor + CommandNodeExecutor реализуют NodeExecutorPort, зарегистрированы в NodeExecutionRouter, RunStepService удаляет executeAiNode/executeCommandNode
- [ ] `wc -l RunStepService.java` < 300
- [ ] `./gradlew test` — зелёные
