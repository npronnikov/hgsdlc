---
version: "2.1"
last_updated: 2026-12-12
---

# Дизайн: Workspace Initialization (Инициализация рабочего пространства)

## Обзор

Назначенный воркер подготавливает рабочий каталог Run и материализует настройки конкретной AI-ноды перед её исполнением. API сохраняет входы запуска и назначение, а Git и файловые операции выполняются на томе владельца. [Границы ролей](../run_lifecycle/design.md#роли-backend)

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `OwnedRunWorkspacePreparation` | Восстанавливает входные файлы из БД и запускает подготовку рабочего каталога |
| `RunWorkspaceBootstrap` | План checkout, подготовка репозиториев и файлов правил, проверка manifest |
| `OwnedRunWorkspaceTxService` | Проверяет поколение владельца, фиксирует baseline по alias и переводит Run в `QUEUED` |
| `AiNodeExecutionService` | orchestration AI execution, quarantine lifecycle, вызов materialization |
| `CodingAgentPort` | materialize skills/subagents/prompt package для конкретного coding agent |
| `AgentRulesFile` | mapping coding agent → rules filename |
| `WorkspacePort` | абстракция над файловой системой |

---

## Структура директорий

```text
<worker-workspace-root>/
└── <runId>/
    ├── AGENTS.md              # или root rules выбранного агента
    ├── <repository-alias>/   # Git checkout
    │   ├── .git/
    │   └── <project source>
    └── .hgsdlc/
        ├── context/
        ├── nodes/<nodeId>/attempt-<n>/
        └── logs/
```

Для подготовки ревью и снимка после ошибки worker создаёт отдельный временный каталог
в `.hgsdlc/` текущего Run. Git выполняется в каталоге выбранного репозитория.
Landlock разрешает ему доступ в пределах этого Run, включая временный индекс
и файлы коммита. После операции worker удаляет временный каталог. Если корень
Run совпадает с корнем репозитория, `git add` исключает служебный каталог
`.hgsdlc/` из снимка.

---

## Bootstrap Run workspace

1. Владелец получает назначенный ему `CREATED` Run и регистрирует работу с его каталогом.
2. `RunWorkspaceBootstrap` готовит план checkout по выбранным alias, подготавливает рабочие ветки и формирует manifest. `OwnedRunWorkspacePreparation` материализует сохранённые входные файлы.
3. `OwnedRunWorkspaceTxService` сверяет manifest с Run и его владельцем, сохраняет базовый SHA каждого репозитория и manifest контекста и ставит первую ноду в очередь. При временной ошибке подготовки используется тот же Run и сохранённый план. Исчерпание попыток переводит Run в `FAILED`.

---

## Materialization runtime bootstrap rules

Rules bootstrap выполняется в `RunWorkspaceBootstrap.materializeBootstrapRules(...)`.

Если шаблон проекта отсутствует, пуст или содержит только пробельные символы, Runtime пропускает создание файла правил и запись события `bootstrap_rules_materialized`. В остальных случаях Runtime выбирает имя файла через `AgentRulesFile.forAgent(...)` и включает хеш файла в manifest Run. При повторной проверке workspace Runtime сверяет файлы по сохранённым хешам. Содержимое файла состоит из:

- `rules_bootstrap_markdown` проекта;
- системной секции repository rules, построенной по repositories, выбранным для конкретного run.

| Агент | Rules file |
|-------|------------|
| `claude` | `CLAUDE.md` |
| `qwen` | `QWEN.md` |
| `gigacode` | `GIGACODE.md` |
| `codex` | `AGENTS.md` |

Системная секция перечисляет `AGENTS.md` (Codex), `CLAUDE.md`, `QWEN.md` и `GIGACODE.md` внутри каждого выбранного repository alias. Repo-local files не перезаписываются bootstrap-логикой.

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
