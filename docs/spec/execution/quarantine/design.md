---
version: "1.0"
last_updated: 2026-06-30
---

# Дизайн: Agent Quarantine (Карантин agent-файлов)

## Обзор

Текущая реализация quarantine строится вокруг простого переключения workspace между двумя представлениями:

- `project view` — в project root лежат repository-owned agent files
- `runtime view` — project-owned agent files скрыты в quarantine, а runtime материализует временный agent state для AI-ноды

Command-ноды этот механизм не используют.

Класс `AgentWorkspaceQuarantineService` хранит manifest с записями `kind/state`. Основу составляет карантин project-owned originals и их последующее восстановление. Дополнительно, если для quarantine-target пути в проекте **не было** оригинала (а runtime создаёт по нему свой agent state, например injected skills), quarantine помечает путь `RUNTIME_OWNED`, а restore удаляет созданный runtime-артефакт — так путь возвращается в исходное (отсутствующее) состояние независимо от `rules_policy`. Отдельного публичного API регистрации runtime-owned путей нет: запись `RUNTIME_OWNED` делает сам шаг quarantine.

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

Пост-AI restore (`restoreProjectView`) ловит исключение restore и логирует его (`Quarantine restore failed ... workspace may be dirty`), **не** прерывая flow отдельной ошибкой. Строгий контракт (`ValidationException` из `restoreInternal(strict=true)`) применяется уже в publish-пути `RunPublishService`.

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

Фактическое runtime-поведение:

1. `TRACKED_ORIGINAL` / `UNTRACKED_ORIGINAL` используются для восстановления project-owned originals.
2. `RUNTIME_OWNED` задействован для quarantine-target путей, которых **не было** в проекте: quarantine помечает такой путь `RUNTIME_OWNED` (`upsertRuntimeOwnedEntry(...)`), а restore удаляет то, что материализовал runtime (`deleteRuntimeOwnedPaths(...)`) — путь откатывается к отсутствию. `RUNTIME_OWNED` пишет сам `quarantineCurrentAgentWorkspace(...)`.
3. runtime agent files убираются двумя путями: (а) для путей **с** оригиналом — восстановлением original поверх runtime; (б) для путей **без** оригинала — удалением `RUNTIME_OWNED` записи. `deleteRuntimeOwnedPaths(...)` защищён guard'ом `hasRestoredOriginal(...)`, чтобы не удалить только что восстановленный оригинал.

Формат manifest сохраняет поля `kind/state`; `RUNTIME_OWNED` гарантирует, что флоу не оставляет своих изменений в agent-config директории при коммите, для любой `rules_policy`.

---

## Алгоритм quarantine входа

Текущий алгоритм `quarantineCurrentAgentWorkspace(...)`:

```text
1. Определить coding agent из run.flowSnapshotJson или runtime settings
2. Нормализовать rules_policy
3. Определить, должны ли markdown rules карантиниться
4. Для каждого quarantine-target path:
   - если path существует в project root:
     - определить, tracked он в git или нет
     - перенести path в .hgsdlc/quarantine/original/<same-path>
     - записать TRACKED_ORIGINAL / UNTRACKED_ORIGINAL manifest entry
   - если path НЕ существует в project root:
     - записать RUNTIME_OWNED manifest entry, чтобы restore удалил то,
       что runtime материализует по этому пути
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

**Фаза 1 — восстановление originals.** Для каждого quarantined original path (`TRACKED_ORIGINAL`, затем `UNTRACKED_ORIGINAL`):

1. вычислить:
   - `source = .hgsdlc/quarantine/original/...`
   - `target = <projectRoot>/<original path>`
2. если `target` существует, а `source` потерян:
   - strict-режим: бросить `ValidationException` («Runtime path exists but tracked original is missing»)
   - best-effort: залогировать и оставить runtime path на месте
3. если `source` существует:
   - удалить текущий `target`
   - переместить `source` обратно в `target`
   - отметить manifest entry как `RESTORED`
4. если ни `source`, ни `target` не существуют и strict-mode:
   - бросить `ValidationException`

**Фаза 2 — удаление runtime-owned путей** (`deleteRuntimeOwnedPaths(...)`). Для каждой `RUNTIME_OWNED` записи (путь, которого не было в проекте на момент quarantine):

1. если путь покрыт восстановленным оригиналом (`hasRestoredOriginal(...)`) — пропустить (не удалять восстановленное);
2. иначе, если путь существует в project root — удалить его рекурсивно;
3. отметить запись `RESTORED`.

Совокупный эффект: для путей **с** оригиналом — «удали runtime tree и восстанови repo tree»; для путей **без** оригинала — «удали runtime tree, оставь путь отсутствующим». Итог одинаков для любой `rules_policy`: agent-config путь возвращается в исходное состояние, и флоу не оставляет своих изменений в коммите. Обе фазы идемпотентны (повторный restore не воскрешает и не падает).

---

## Почему нет отдельного шага «prepare runtime view»

В старой модели service умел:

- временно возвращать tracked originals в git-clean view
- потом снова убирать их обратно в quarantine для runtime view

После текущего redesign это больше не нужно, потому что:

- bootstrap не вызывает quarantine
- checkpoint делается до quarantine
- переход в runtime view делается один раз прямо перед AI execution

Совместимые no-op API (`prepareRuntimeView(...)`, `registerRuntimeOwnedPath(...)` / `registerRuntimeOwnedPaths(...)`) удалены из `AgentWorkspaceQuarantineService`.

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

### Решение: Регистрацию `RUNTIME_OWNED` выполняет сам шаг quarantine, отдельного register-API нет

**Выбор:** Сохранить формат `quarantine.json`; запись `RUNTIME_OWNED` для путей без оригинала выполнять прямо в `quarantineCurrentAgentWorkspace(...)`, а удаление — в `restoreInternal(...)`. Бывшие публичные no-op методы `registerRuntimeOwnedPath(...)` / `registerRuntimeOwnedPaths(...)` удалены.  
**Обоснование:** Раннер всегда владеет agent-config директорией (пишет туда skills), но если в проекте этого пути не было, восстанавливать нечего — манифест без `RUNTIME_OWNED` записи оставлял бы runtime-созданную директорию в рабочем дереве, и она попадала бы в коммит. Привязка регистрации к шагу quarantine закрывает эту дыру детерминированно, не возвращая громоздкий register-API.  
**Следствие:** инвариант «runtime state не переживает AI-ноду» выполняется и когда в проекте не было agent-файлов.

### Решение: Runtime rules file исключается managed-блоком в `.git/info/exclude`, снимаемым при restore

**Выбор:** Когда flow-правила материализуются в rules file (`flow` source), запись об исключении добавляется в `.git/info/exclude` рабочей копии как managed-блок с маркерами (`RuntimeRulesGitExclude`), а не в `.gitignore` проекта. Блок удаляется в `restoreInternal(...)` при каждом возврате в `project view` (post-AI restore, publish, best-effort cleanup).  
**Обоснование:** `.gitignore` — файл пользователя: его мутация попадала бы в финальный publish-коммит. Но и постоянная запись в `.git/info/exclude` опасна: она пережила бы runtime view и молча прятала бы от `git status` и publish `git add -A` легитимный untracked rules file, созданный по тому же пути позже. Исключение должно жить ровно столько, сколько живёт runtime-файл правил.  
**Следствие:** исключение пишется только когда rules file реально создаётся, и только при наличии `.git` в workspace; повторная материализация перезаписывает блок (без дублей); в strict-restore невозможность снять блок — ошибка restore, в best-effort — warning.

### Решение: Rules file для Codex — `AGENTS.md`

**Выбор:** Имя markdown-файла правил задаётся переопределяемым методом `CodingAgentPort.rulesFileName()`; по умолчанию это `<AGENT>.md`, для Codex — `AGENTS.md`.  
**Обоснование:** Codex CLI читает `AGENTS.md` и никогда не читает `CODEX.md`; запись flow-правил в `CODEX.md` делала их невидимыми для агента, а проверка project-правил не находила существующий `AGENTS.md`.  
**Следствие:** для Codex flow-правила материализуются в `AGENTS.md`, `hasProjectRules(...)` проверяет `AGENTS.md`/`AGENT.md`; набор карантинных путей (`.codex`, `CODEX.md`, `AGENTS.md`, `AGENT.md`) не изменился.

### Решение: Перенести quarantine lifecycle из bootstrap в AI execution

**Выбор:** Вызывать quarantine только внутри `AiNodeExecutionService`.  
**Обоснование:** Иначе checkpoint неизбежно снимался бы уже по runtime view, что противоречит требованию фиксировать чистый project view.

### Решение: Restore использовать как единый путь и для post-AI cleanup, и для publish

**Выбор:** И после AI execution, и перед publish использовать `restoreForPublish(...)`.  
**Обоснование:** Оба случая требуют одного и того же результата: валидного `project view` без runtime artifacts.
