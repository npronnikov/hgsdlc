---
version: "2.0"
last_updated: 2026-07-09
---

# Дизайн: Agent Quarantine (Карантин agent-файлов)

## Обзор

Текущая реализация quarantine переключает workspace между двумя состояниями:

- `project view` — в project root лежит repository-owned `.<agent>/`, если он есть;
- `runtime view` — project-owned `.<agent>/` скрыт в quarantine, а runtime materialize временное содержимое для AI-ноды.

В отличие от старой модели, quarantine больше не принимает решений на основе `rules_policy` и не переключает markdown rules files.

---

## Точки интеграции

### 1. AI execution

Основной lifecycle живёт в `AiNodeExecutionService`:

```text
1. quarantineCurrentAgentWorkspace(run, projectRoot)
2. materializeAgentSettingsJson(run, projectRoot)
3. strategy.materializeWorkspace(...)
4. запуск агента
5. restoreBestEffort(...) / restoreForPublish(...)
```

Только `ai`-ноды переводят workspace в `runtime view`.

### 2. Publish

`RunPublishService` перед git snapshot вызывает:

```java
agentWorkspaceQuarantineService.restoreForPublish(run, projectRoot);
```

Это гарантирует publish из чистого `project view`.

### 3. Failure cleanup

Failure paths используют:

```java
agentWorkspaceQuarantineService.restoreBestEffort(run, projectRoot);
```

Этот путь логирует ошибку, но не маскирует исходную причину падения run.

---

## Какие пути карантинятся

Логика задаётся `resolveAgentPaths(...)` в `AgentWorkspaceQuarantineService`.

| Агент | Quarantine target |
|-------|-------------------|
| `qwen` | `.qwen` |
| `claude` | `.claude` |
| `gigacode` | `.gigacode` |
| `codex` | `.codex` |
| `opencode` | `.opencode` |

Важно:

- `AGENTS.md`, `CLAUDE.md`, `QWEN.md`, `GIGACODE.md`, `AGENT.md` не входят в quarantine targets;
- перегрузка `quarantineCurrentAgentWorkspace(run, projectRoot, rulesPolicy)` оставлена только для обратной совместимости тестов и делегирует в актуальный метод без использования policy.

---

## Quarantine storage

Quarantine хранится внутри project workspace:

```text
.hgsdlc/quarantine/
  quarantine.json
  original/
    .qwen/...
    .claude/...
    .gigacode/...
    .codex/...
```

Manifest path:

- root: `.hgsdlc/quarantine`
- originals: `.hgsdlc/quarantine/original/...`
- manifest: `.hgsdlc/quarantine/quarantine.json`

---

## Manifest model

Manifest содержит записи:

- `TRACKED_ORIGINAL`
- `UNTRACKED_ORIGINAL`
- `RUNTIME_OWNED`

и состояния:

- `QUARANTINED`
- `RESTORED`
- `REGISTERED`

Смысл:

1. `TRACKED_ORIGINAL` / `UNTRACKED_ORIGINAL` нужны для возврата repository-owned содержимого.
2. `RUNTIME_OWNED` нужен для путей, которых изначально не было в проекте: restore должен удалить то, что runtime materialize временно.

---

## Алгоритм quarantine

`quarantineCurrentAgentWorkspace(...)` делает следующее:

```text
1. определить coding agent из run snapshot или runtime settings
2. прочитать quarantine manifest
3. для каждого quarantine-target path:
   - если path существует:
     - определить tracked/untracked через git ls-files
     - переместить path в .hgsdlc/quarantine/original/<same-path>
     - записать manifest entry
     - best-effort очистить git index для quarantined path
   - если path отсутствует:
     - записать RUNTIME_OWNED entry
4. сохранить manifest
5. если запись manifest не удалась — откатить уже выполненные физические перемещения
```

---

## Алгоритм restore

`restoreForPublish(...)` и `restoreBestEffort(...)` используют общий `restoreInternal(...)`.

Фазы restore:

### Фаза 1 — restore originals

Для `TRACKED_ORIGINAL` и `UNTRACKED_ORIGINAL`:

1. найти source в `.hgsdlc/quarantine/original/...`;
2. удалить текущий runtime target;
3. вернуть original обратно в project root;
4. для tracked path вернуть path в git index через `git add -f`;
5. отметить запись `RESTORED`.

### Фаза 2 — delete runtime-owned paths

Для `RUNTIME_OWNED`:

1. если путь не перекрыт восстановленным original — удалить его;
2. отметить запись `RESTORED`.

Итог:

- если original был — он возвращается;
- если original не было — runtime path исчезает.

---

## Почему markdown rules не карантинятся

Project rules теперь живут как project-owned root files и materialize на этапе bootstrap, а не как flow-level overlay на AI-ноду. Поэтому quarantine работает только с `.<agent>/` directories, где runtime создаёт genuinely temporary state:

- `settings.json`
- `skills/...`
- `agents/...`

Это упрощает модель restore и убирает зависимость от legacy `rules_policy`.

---

## Инварианты текущей реализации

1. Bootstrap и checkpoint видят project-owned workspace.
2. Только AI execution переводит workspace в `runtime view`.
3. Runtime state живёт только внутри жизненного цикла AI-ноды.
4. Publish всегда работает после строгого restore.
