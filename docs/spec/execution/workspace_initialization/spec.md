---
version: "2.0"
status: implemented
last_updated: 2026-07-09
---

# Спецификация: Workspace Initialization (Инициализация рабочего пространства)

## Назначение

Определяет, как runtime подготавливает рабочее пространство запуска и какие agent-артефакты materialize:

- один раз на уровне всего Run;
- заново на каждом входе в `ai`-ноду.

См. [design.md](design.md) для структуры директорий, mapping rules files и текущей реализации в коде.

---

## Участники

| Участник | Роль |
|---------|------|
| Система | Готовит checkout/workspace для Run, materialize project rules, settings JSON, skills и subagents |
| Редактор проекта | Настраивает `Project Rules` на `/projects/:projectId/rules` и policy materialization |
| Автор flow | Объявляет `skill_refs` и `subagent_refs` на AI-нодах |
| Admin | Настраивает runtime coding agent и optional agent settings JSON |

---

## Термины

| Термин | Определение |
|--------|-----------|
| **Project workspace** | Git-дерево проекта, в котором агент меняет код |
| **Run scope** | Приватная runtime-директория для контекста, логов и артефактов нод |
| **Project Rules** | Project-owned markdown-инструкции для конкретного coding agent |
| **Rules materialization policy** | Политика materialization project rules: `REPO_DEFINED` или `PROJECT_DEFINED` |
| **Skills** | Node-scoped инструкции, materialize из `skill_refs` текущей AI-ноды |
| **Subagents** | Node-scoped provider-specific definitions, materialize из `subagent_refs` текущей AI-ноды |

---

## Требования

### REQ-001: Рабочее пространство Run готовится один раз

Система ДОЛЖНА подготовить workspace до выполнения первой ноды Run.

#### Сценарий: Первый вход в workspace Run
- **КОГДА** project root ещё не содержит `.git`
- **ТОГДА** runtime делает checkout рабочей ветки проекта
- **И** сохраняет baseline SHA для diff/review
- **И** создаёт runtime-директории `.hgsdlc/...`

#### Сценарий: Повторный вход в уже подготовленный workspace
- **КОГДА** project root уже содержит `.git`
- **ТОГДА** повторный checkout не выполняется
- **И** runtime использует существующее подготовленное workspace

---

### REQ-002: Контекст Run materialize на уровне workspace bootstrap

Во время bootstrap runtime ДОЛЖЕН создать run-scoped служебные директории и manifest контекста.

#### Сценарий: Подготовка runtime metadata
- **КОГДА** workspace bootstrap завершён
- **ТОГДА** существуют директории `.hgsdlc/context`, `.hgsdlc/nodes`, `.hgsdlc/logs`
- **И** записан `context-manifest.json`

---

### REQ-003: Project Rules materialize только на уровне проекта

Глобальные инструкции ДОЛЖНЫ задаваться не во Flow, а на уровне проекта.

#### Сценарий: Policy `PROJECT_DEFINED`
- **КОГДА** у проекта заполнен `rules_markdown`
- **И** `rules_materialization_policy = PROJECT_DEFINED`
- **ТОГДА** runtime записывает rules markdown в agent-specific root file
- **И** файл выбирается по coding agent:
  - `codex` → `AGENTS.md`
  - `claude` → `CLAUDE.md`
  - `qwen` → `QWEN.md`
  - `gigacode` → `GIGACODE.md`

#### Сценарий: Policy `REPO_DEFINED`
- **КОГДА** `rules_materialization_policy = REPO_DEFINED`
- **ТОГДА** runtime не перезаписывает rules markdown file
- **И** если файл уже есть в репозитории, агент использует его как project-owned input

#### Сценарий: Пустой project rules markdown
- **КОГДА** `rules_markdown` пустой или состоит только из whitespace
- **ТОГДА** runtime не materialize rules file независимо от policy

---

### REQ-004: Agent settings JSON materialize перед AI execution

Runtime ДОЛЖЕН materialize optional `settings.json` только для поддерживаемых coding agents и только если это включено в настройках.

#### Сценарий: Settings JSON включён
- **КОГДА** runtime входит в AI-ноду
- **И** для текущего coding agent включён `agent_settings_json_enabled`
- **ТОГДА** runtime записывает `.<agent>/settings.json`

#### Сценарий: Settings JSON выключен
- **КОГДА** опция выключена
- **ТОГДА** runtime не пишет `settings.json`

---

### REQ-005: Skills пересоздаются для каждой AI-ноды

Skills имеют область видимости AI-ноды и ДОЛЖНЫ materialize заново при каждом входе в неё.

#### Сценарий: AI-нода с `skill_refs`
- **КОГДА** runtime начинает выполнение AI-ноды
- **ТОГДА** директория `.<agent>/skills/` очищается
- **И** materialize только skills из `skill_refs` этой ноды

#### Сценарий: AI-нода без `skill_refs`
- **КОГДА** список `skill_refs` пуст
- **ТОГДА** `.<agent>/skills/` остаётся пустой после очистки

---

### REQ-006: Subagents пересоздаются для каждой AI-ноды

Subagents имеют область видимости AI-ноды и ДОЛЖНЫ materialize заново при каждом входе в неё.

#### Сценарий: AI-нода с `subagent_refs`
- **КОГДА** runtime начинает выполнение AI-ноды
- **ТОГДА** provider-specific agents directory materialize заново
- **И** записываются только subagents из `subagent_refs` этой ноды

#### Сценарий: AI-нода без `subagent_refs`
- **КОГДА** список `subagent_refs` пуст
- **ТОГДА** runtime не создаёт лишний runtime-only subagent state

---

### REQ-007: Materialization runtime state применяется только к AI-нодам

Command, gate и terminal-ноды НЕ ДОЛЖНЫ materialize node-scoped agent state.

#### Сценарий: Command-нода
- **КОГДА** выполняется `command`-нода
- **ТОГДА** runtime не materialize skills, subagents или agent settings для node-scoped state

#### Сценарий: Human gate или terminal
- **КОГДА** выполняется `human_input`, `human_approval` или `terminal`
- **ТОГДА** node-scoped agent materialization не выполняется

---

## Ограничения и инварианты

1. `rule_refs` больше не является частью контракта Flow.
2. Глобальные инструкции задаются только через `Project Rules`.
3. `skill_refs` и `subagent_refs` допустимы только на `ai`-нодах.
4. Skills и subagents не переносятся между AI-нодами автоматически.
5. Codex rules file — `AGENTS.md`, а не `CODEX.md`.
