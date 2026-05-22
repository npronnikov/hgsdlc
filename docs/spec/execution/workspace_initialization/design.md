---
version: "2.0"
last_updated: 2026-07-09
---

# Дизайн: Workspace Initialization (Инициализация рабочего пространства)

## Обзор

Текущая реализация разделена на два уровня:

1. `RunWorkspaceBootstrap` готовит Run workspace один раз.
2. `AiNodeExecutionService` + `CodingAgentPort.materializeWorkspace(...)` materialize node-scoped runtime state для каждой AI-ноды.

Старая модель flow-level rules больше не используется.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `RunWorkspaceBootstrap` | checkout/worktree, context manifest, `.git/info/exclude`, runtime rules bootstrap |
| `AiNodeExecutionService` | orchestration AI execution, quarantine lifecycle, вызов materialization |
| `CodingAgentPort` | materialize skills/subagents/prompt package для конкретного coding agent |
| `AgentRulesFile` | mapping coding agent → rules filename |
| `WorkspacePort` | абстракция над файловой системой |

---

## Структура директорий

```text
<workspaceRoot>/
└── runs/
    └── <runId>/
        ├── AGENTS.md                   ← runtime bootstrap rules для Codex
        ├── CLAUDE.md / QWEN.md / GIGACODE.md
        ├── project/                    ← git checkout проекта
        │   ├── .git/
        │   ├── .<agent>/
        │   │   ├── settings.json       ← optional runtime settings
        │   │   ├── skills/
        │   │   │   └── <canonicalName>/
        │   │   └── agents/             ← provider-specific subagent directory
        │   └── <project source>
        └── .hgsdlc/
            ├── context/
            ├── nodes/
            │   └── <nodeId>/attempt-<n>/
            └── logs/
```

---

## Bootstrap Run workspace

Алгоритм `RunWorkspaceBootstrap.ensureWorkspacePrepared(run)`:

```text
1. resolve runWorkspaceRoot / projectRoot / runScopeRoot
2. если projectRoot/.git отсутствует:
   - checkout work branch
   - append audit checkout_started / checkout_finished
   - record base HEAD SHA
   - materialize runtime bootstrap rules
   - обновить .git/info/exclude и .gitignore для runtime metadata
3. создать:
   - .hgsdlc/context
   - .hgsdlc/nodes
   - .hgsdlc/logs
4. записать context-manifest.json
5. append audit workspace_prepared
```

---

## Materialization runtime bootstrap rules

Rules bootstrap выполняется в `RunWorkspaceBootstrap.materializeBootstrapRules(...)`.

Runtime всегда пишет root-файл, определяемый `AgentRulesFile.forAgent(...)`. Содержимое состоит из:

- `rules_bootstrap_markdown` проекта, если он непустой;
- системной секции repository rules, построенной по repositories, выбранным для конкретного run.

| Агент | Rules file |
|-------|------------|
| `claude` | `CLAUDE.md` |
| `qwen` | `QWEN.md` |
| `gigacode` | `GIGACODE.md` |
| `codex` | `AGENTS.md` |
| `opencode` | `AGENTS.md` |

Системная секция перечисляет `AGENTS.md` (Codex/OpenCode), `CLAUDE.md`, `QWEN.md` и `GIGACODE.md` внутри каждого выбранного repository alias. Repo-local files не перезаписываются bootstrap-логикой.

---

## Materialization agent settings JSON

Перед запуском AI-ноды `AiNodeExecutionService` вызывает:

```java
runWorkspaceBootstrap.materializeAgentSettingsJson(run, projectRoot);
```

Метод:

- проверяет, что coding agent поддерживается;
- читает флаги из `SettingsService`;
- при включённой опции пишет `.<agent>/settings.json`;
- добавляет audit `agent_settings_json_materialized`.

---

## Materialization AI node runtime state

Алгоритм `CodingAgentPort.materializeWorkspace(request)`:

```text
1. определить:
   - root = projectRoot/.<agent>
   - skillsRoot = root/skills
   - agentsRoot = root/<provider-agents-dir>
   - promptPath/stdoutPath/stderrPath
2. создать root и skillsRoot
3. очистить skillsRoot
4. resolve node.skill_refs
5. materialize skill packages в .<agent>/skills/<canonical_name>/*
6. resolve node.subagent_refs
7. materialize subagent definitions в provider-specific directory
8. построить prompt package через AgentPromptBuilder
9. записать prompt.md
10. собрать shell command для агента
```

Аудиты:

- `skills_materialized`
- `subagents_materialized`
- `prompt_package_built`

---

## Важные решения

### Решение: Project Rules bootstrap делается один раз на уровне Run

**Выбор:** global repo instructions materialize в bootstrap, а не при каждой AI-ноде.  
**Обоснование:** это project-owned state, а не node-scoped input.

### Решение: Skills и subagents остаются node-scoped

**Выбор:** каждый вход в AI-ноду полностью пересобирает runtime набор skills/subagents.  
**Обоснование:** это исключает протекание состояния между нодами и упрощает restore/quarantine.

### Решение: Codex читает `AGENTS.md`

**Выбор:** mapping для Codex жёстко указывает `AGENTS.md`.  
**Обоснование:** CLI Codex не использует `CODEX.md` как runtime rules file.
