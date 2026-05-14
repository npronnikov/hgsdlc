# RunLifecycleService — план рефакторинга

Файл: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`  
Текущий размер: **1081 LOC**, 15 зависимостей  
Целевой: **~250 LOC** (public API + делегирование) + 3 collaborators

## Зависимости сейчас

```
ExecutionRunRepository, ExecutionNodeExecutionRepository,
FlowYamlParser, SettingsService,
ProcessExecutionPort, WorkspacePort, ClockPort, IdentityPort,
RuntimeStepTxService, RunStepService, RunPublishService,
CatalogContentResolver, StepContextResolver (опционально)
```

## Зависимости orchestrator-а после рефакторинга

```
ExecutionRunRepository, FlowYamlParser, RunStateTxService,
RunStepService, RunPublishService, CreateRunValidator,
RunWorkspaceBootstrap, WorkBranchService, ClockPort
```

---

## Что остаётся в RunLifecycleService (~250 LOC)

**Публичные методы (use-case API):**
- `createRun(CreateRunCommand)` :105 — валидирует через `CreateRunValidator`, создаёт Run через `RunStateTxService`
- `startRun(runId)` :190
- `resumeRun(runId)` :202
- `cancelRun(runId)` :213
- `retryRun(runId)` :222
- `giveUpRun(runId)` :256
- `recoverActiveRuns()` :282 — восстановление после рестарта приложения

**Приватные (orchestration):**
- `runTickSafely(runId)` :296 — безопасный вызов RunStepService.processRunStep
- `resolveRunCodingAgent(command)` :951
- `resolveWorkBranch(command)` :939

---

## Выносится: 3 группы методов

### Группа 1 → RunWorkspaceBootstrap (~250 LOC)

**Новый класс:** `application/execution/support/RunWorkspaceBootstrap`  
**Альтернативы:** `WorkspaceProvisioner` | `RunWorkspaceInitializer`  
**Ответственность:** подготовить workspace перед стартом Run — clone/checkout repo, записать manifest, создать agent-settings.json.

**Зависимости:** `WorkspaceFsPort`, `WorkspaceFs` (Phase 0), `RunWorkspacePaths` (Phase 0), `SettingsService`, `WorkBranchService`, `ObjectMapper`

| Метод (src line) | Переезжает как |
|---|---|
| `ensureWorkspacePrepared(run)` :305 | публичный |
| `materializeAgentSettingsJson(run, workDir)` :395 | приватный |
| `writeContextManifest(run, workDir)` :782 | приватный |
| `ensureRuntimeMetadataIgnored(workDir)` :823 | приватный |
| `deleteDirectoryContents(dir)` :810 | приватный |
| `parseContextManifestEntries(run)` :994 | приватный |

Оценочный размер: **~250 LOC**

---

### Группа 2 → WorkBranchService (~250 LOC)

**Новый класс:** `application/execution/support/WorkBranchService`  
**Альтернативы:** `RunGitWorkflow` | `WorkspaceBranchManager`  
**Ответственность:** git checkout на нужный branch + создание work-branch для Run.

**Зависимости:** `RunGitCommandRunner` (Phase 0), `RunWorkspacePaths` (Phase 0), `SettingsService`

| Метод (src line) | Переезжает как |
|---|---|
| `runGitCheckout(run, workDir)` :422 | публичный |
| `prepareWorkBranch(run, workDir)` :511 | публичный |
| `runGitOrThrow(run, workDir, args)` :628 | приватный (делегирует в RunGitCommandRunner) |
| `readGitHead(workDir)` :670 | публичный |
| `executeGitCommand(run, args, workDir, timeout, stdout, stderr)` :692 | приватный (делегирует в RunGitCommandRunner) |
| `redactRepoUrl(url)` :1034 | приватный утилитарный |

Оценочный размер: **~250 LOC**

---

### Группа 3 → CreateRunValidator (~150 LOC)

**Новый класс:** `application/execution/support/CreateRunValidator`  
**Альтернативы:** `CreateRunCommandValidator` | `RunCreationGuard`  
**Ответственность:** валидация и нормализация команды `CreateRun` — проверить настройки, разрешённые publish-mode, доступность параллельных запусков.

**Зависимости:** `SettingsService`, `ExecutionRunRepository`

| Метод (src line) | Переезжает как |
|---|---|
| `validateCreateRunCommand(command)` :720 | публичный (основной) |
| `resolveSkipGates(command)` :886 | приватный |
| `resolvePublishMode(command)` :902 | приватный |
| `resolvePrCommitStrategy(command)` :916 | приватный |
| `validatePublishModeAvailability(publishMode, settings)` :927 | приватный |
| `resolveAiSessionMode(command)` :744 | приватный |
| `normalizeBranch(branch)` :894 | приватный |

Оценочный размер: **~150 LOC**

---

## Phase 0 методы (удаляются из RunLifecycleService)

| Метод (src line) | Заменяется |
|---|---|
| `getRunEntity(runId)` :752 | inline repo.findById |
| `resolveProject(run)` :757 | inline или в RunWorkspacePaths |
| `resolveRunWorkspaceRoot(String, UUID)` :762 | `RunWorkspacePaths.resolveRunWorkspaceRoot(...)` |
| `resolveProjectScopeRoot(Path)` :766 | `RunWorkspacePaths.resolveProjectScopeRoot(...)` |
| `resolveRunScopeRoot(Path)` :770 | `RunWorkspacePaths.resolveRunScopeRoot(...)` |
| `resolveRunWorkspaceRoot(RunEntity)` :774 | `RunWorkspacePaths.resolveRunWorkspaceRoot(...)` |
| `writeFile(path, data)` :793 | `WorkspaceFs.writeFile(...)` |
| `createDirectories(path)` :802 | `WorkspaceFs.createDirectories(...)` |
| `parseFlowSnapshot(run)` :974 | `FlowYamlParser.parse(run.flowSnapshot)` |
| `toJson(obj)` :986 | `JsonPayloads.toJson(obj)` |
| `mapOf(Object...)` :1012 | `JsonPayloads.mapOf(...)` |
| `normalize(s)` :1027 | `TextUtil.normalize(s)` |
| `trimToNull(s)` :1041 | `TextUtil.trimToNull(s)` |
| `truncate(s, max)` :1049 | `TextUtil.truncate(s, max, null)` |
| record `CommandResult` :1059 | `application/execution/result/CommandResult` |
| class `NodeFailureException` :1067 | переезжает в RunStepService или shared |

---

## Миграционный чеклист

- [ ] Phase 0 выполнен
- [ ] Phase 2.1 выполнен (RuntimeStepTxService → RunStateTxService и др.)
- [ ] Phase 1.7 WorkBranchService создан, RunWorkspaceBootstrap использует его
- [ ] Phase 1.6 RunWorkspaceBootstrap создан, RunLifecycleService делегирует
- [ ] Phase 1.8 CreateRunValidator создан, RunLifecycleService делегирует в `validateCreateRunCommand`
- [ ] `wc -l RunLifecycleService.java` < 300
- [ ] `./gradlew test` — зелёные
