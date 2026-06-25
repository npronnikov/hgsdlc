---
version: "1.0"
last_updated: 2026-06-26
---

# Дизайн: Agent Quarantine (Карантин agent-файлов)

## Обзор

Текущая реализация quarantine строится вокруг простого переключения workspace между двумя представлениями:

- `project view` — в project root лежат repository-owned agent files
- `runtime view` — project-owned agent files скрыты в quarantine, а runtime материализует временный agent state для AI-ноды

Command-ноды этот механизм не используют.

Несмотря на то, что класс `AgentWorkspaceQuarantineService` всё ещё содержит manifest-структуры со старыми `kind/state` полями, после redesign runtime фактически использует только карантин project-owned originals и их последующее восстановление. Регистрация runtime-owned paths оставлена как no-op для совместимости вызовов.

---

## Точки интеграции

### 1. Workspace bootstrap

Класс: `RunWorkspaceBootstrap`

Текущая ответственность bootstrap:

- подготовить git checkout/worktree
- создать runtime metadata directories
- обновить `.git/info/exclude` и `.gitignore` для runtime metadata

Bootstrap больше **не** выполняет quarantine и больше **не** материализует agent runtime state автоматически при подготовке workspace.

Отдельный публичный метод:

```java
materializeAgentSettingsJson(RunEntity run, Path projectRoot)
```

используется уже внутри AI execution path, когда runtime действительно вошёл в `runtime view`.

### 2. AI execution

Класс: `AiNodeExecutionService`

Именно здесь теперь находится основной lifecycle quarantine:

1. `projectRoot = runWorkspacePaths.resolveProjectRoot(run)`
2. `prepareRuntimeWorkspace(...)`
3. `strategy.materializeWorkspace(...)`
4. запуск агента
5. `restoreProjectView(...)` в `finally`

#### prepareRuntimeWorkspace

В текущем коде выполняет:

```java
String rulesPolicy = settingsService.getRuntimeAgentRulesPolicy(codingAgent);
agentWorkspaceQuarantineService.quarantineCurrentAgentWorkspace(run, projectRoot, rulesPolicy);
runWorkspaceBootstrap.materializeAgentSettingsJson(run, projectRoot);
```

То есть в runtime view переходят только AI-ноды.

#### restoreProjectView

После AI execution вызывается:

```java
agentWorkspaceQuarantineService.restoreForPublish(run, projectRoot);
```

Если restore невозможен, выбрасывается `NodeFailureException("AGENT_QUARANTINE_RESTORE_FAILED", ...)`.

### 3. Checkpoint

Класс: `CheckpointService`

Checkpoint больше не вызывает quarantine service для временного восстановления чистого git view. Он предполагает, что caller уже находится в `project view`.

Это согласовано с текущей orchestration-цепочкой:

- `RunWorkspaceBootstrap` не переводит workspace в runtime view
- `RunStepService` создаёт checkpoint до вызова AI execution
- только затем `AiNodeExecutionService` выполняет quarantine и runtime materialization

### 4. Publish

Класс: `RunPublishService`

Перед final git snapshot publish вызывает:

```java
agentWorkspaceQuarantineService.restoreForPublish(run, resolveProjectRoot(run));
```

Это гарантирует, что publish работает по восстановленному `project view`, а runtime agent files не попадают в финальный коммит.

### 5. Run failure cleanup

Класс: `RunStateTxService`

При общих failure-path runtime может вызвать:

```java
agentWorkspaceQuarantineService.restoreBestEffort(run, runWorkspacePaths.resolveProjectRoot(run));
```

Этот путь логирует исключения, но не гарантирует строгую остановку сам по себе; строгий контракт restore применяется в основном AI lifecycle и publish.

---

## Какие пути карантинятся

Логика задаётся в `AgentWorkspaceQuarantineService.resolveAgentPaths(...)`.

### Qwen

```text
.qwen
QWEN.md
AGENT.md
```

### Claude

```text
.claude
CLAUDE.md
AGENT.md
```

### GigaCode

```text
.gigacode
GIGACODE.md
AGENT.md
```

### Codex

```text
.codex
CODEX.md
AGENTS.md
AGENT.md
```

Root directory карантинится всегда. Markdown files карантинятся только если это разрешено `rules_policy`.

---

## Правила выбора markdown quarantine

Текущая функция:

```java
shouldQuarantineMarkdownRules(String rulesPolicy, boolean flowHasRules)
```

имеет следующее поведение:

- `flow_only` → `true`
- `project_only` → `false`
- `smart` → `flowHasRules`

Это означает:

- при `project_only` runtime скрывает только agent root directory, но оставляет project markdown rules на месте
- при `smart` markdown rules скрываются только когда runtime действительно собирается использовать flow-level rules

---

## Как устроен quarantine storage

Quarantine хранится внутри project workspace:

```text
.hgsdlc/quarantine/
  quarantine.json
  original/
    .qwen/...
    QWEN.md
    AGENT.md
```

Пути вычисляются так:

- root: `.hgsdlc/quarantine`
- original payloads: `.hgsdlc/quarantine/original/...`
- manifest: `.hgsdlc/quarantine/quarantine.json`

Project-owned files переносятся из project root в `original/...` копированием с последующим удалением original path.

---

## Manifest и фактическая модель

Текущий manifest ещё хранит записи вида:

- `TRACKED_ORIGINAL`
- `UNTRACKED_ORIGINAL`
- `RUNTIME_OWNED`

и состояния:

- `QUARANTINED`
- `RESTORED`
- `REGISTERED`

Но фактическое runtime-поведение после redesign такое:

1. `TRACKED_ORIGINAL` / `UNTRACKED_ORIGINAL` реально используются для restore
2. `RUNTIME_OWNED` больше не используется как рабочее состояние
3. `registerRuntimeOwnedPath(...)` и `registerRuntimeOwnedPaths(...)` являются no-op
4. runtime agent files удаляются/замещаются через restore original paths, а не через отдельную manifest-регистрацию runtime state

Это промежуточный дизайн: внешний контракт уже соответствует новой модели ownership switching, а внутренний формат manifest пока сохраняет совместимость со старой структурой.

---

## Алгоритм quarantine входа

Текущий алгоритм `quarantineCurrentAgentWorkspace(...)`:

```text
1. Определить coding agent из run.flowSnapshotJson или runtime settings
2. Нормализовать rules_policy
3. Определить, должны ли markdown rules карантиниться
4. Для каждого agent path:
   - если path существует в project root:
     - определить, tracked он в git или нет
     - перенести path в .hgsdlc/quarantine/original/<same-path>
     - записать manifest entry
```

Определение tracked/untracked выполняется через:

```bash
git -C <projectRoot> ls-files -- <path>
```

---

## Алгоритм restore

Ключевой метод:

```java
restoreForPublish(run, projectRoot)
```

внутри вызывает `restoreInternal(..., strict=true)`.

### Текущий restore flow

Для каждого quarantined original path:

1. вычислить:
   - `source = .hgsdlc/quarantine/original/...`
   - `target = <projectRoot>/<original path>`
2. если `target` существует, а `source` потерян:
   - бросить `ValidationException`
3. если `source` существует:
   - удалить текущий `target`
   - переместить `source` обратно в `target`
   - отметить manifest entry как `RESTORED`
4. если `source` не существует, но `target` уже существует:
   - считать path восстановленным
5. если strict-mode и restore невозможен:
   - бросить `ValidationException`

Эта логика и даёт фактический эффект “удали runtime tree и восстанови repo tree”.

---

## Почему `prepareRuntimeView()` сейчас no-op

В старой модели service умел:

- временно возвращать tracked originals в git-clean view
- потом снова убирать их обратно в quarantine для runtime view

После текущего redesign это больше не нужно, потому что:

- bootstrap не вызывает quarantine
- checkpoint делается до quarantine
- переход в runtime view делается один раз прямо перед AI execution

Поэтому `prepareRuntimeView()` сейчас ничего не делает и оставлен только как совместимый API.

---

## Связь с runtime materialization

После quarantine runtime materializes:

- agent settings JSON через `RunWorkspaceBootstrap.materializeAgentSettingsJson(...)`
- runtime rules и skills через `CodingAgentPort.materializeWorkspace(...)`

Последний метод очищает `.<agent>/skills` и заново записывает набор `skill_refs` текущей ноды, так что skills остаются node-scoped и не переносятся между AI-нодами.

---

## Инварианты текущей реализации

Текущее решение обеспечивает следующие свойства:

1. Bootstrap и checkpoint видят repository-owned agent files.
2. Только AI execution переводит workspace в runtime view.
3. Publish принудительно восстанавливает project view перед final git snapshot.
4. Command-ноды не используют quarantine lifecycle.
5. Repo-owned и runtime-owned content не должны одновременно жить под одним agent root path.

---

## Известные проектные решения

### Решение: Оставить manifest-файл, но убрать runtime-owned регистрацию из поведения

**Выбор:** Сохранить существующий формат `quarantine.json`, но превратить runtime registration APIs в no-op.  
**Обоснование:** Это позволяет быстро перейти на корректный ownership model без большого разрушительного рефакторинга формата данных.  
**Следствие:** Внутренний дизайн ещё содержит legacy-поля, но внешний runtime lifecycle уже соответствует новой модели.

### Решение: Перенести quarantine lifecycle из bootstrap в AI execution

**Выбор:** Вызывать quarantine только внутри `AiNodeExecutionService`.  
**Обоснование:** Иначе checkpoint неизбежно снимался бы уже по runtime view, что противоречит требованию фиксировать чистый project view.

### Решение: Restore использовать как единый путь и для post-AI cleanup, и для publish

**Выбор:** И после AI execution, и перед publish использовать `restoreForPublish(...)`.  
**Обоснование:** Оба случая требуют одного и того же результата: валидного `project view` без runtime artifacts.
