---
version: "2.0"
status: implemented
last_updated: 2026-07-09
---

# Спецификация: Agent Quarantine (Карантин agent-файлов)

## Назначение

Определяет механизм quarantine agent-specific runtime directories в project workspace во время выполнения AI-ноды.

Цели quarantine:

- не смешивать repository-owned и runtime-owned содержимое в `.<agent>/`;
- обеспечить git checkpoint/publish только из `project view`;
- гарантировать, что runtime skills/subagents/settings не переживают завершение AI-ноды как рабочее состояние проекта.

---

## Участники

| Участник | Роль |
|---------|------|
| Система | Переключает workspace между `project view` и `runtime view` |
| AI-нода | Работает только в `runtime view` |
| Command-нода | Работает в обычном `project view` |
| Publish pipeline | Требует восстановленный `project view` перед git snapshot |

---

## Термины

| Термин | Определение |
|--------|-----------|
| **Project-owned agent directory** | Agent-specific directory из репозитория, например `.qwen`, `.claude`, `.gigacode`, `.codex`, `.opencode` |
| **Runtime-owned agent state** | Временные `settings.json`, `skills`, `agents` и другие runtime-артефакты текущей AI-ноды |
| **Project view** | Состояние workspace, где виден только project-owned state |
| **Runtime view** | Состояние workspace, где project-owned `.<agent>/` скрыт в quarantine, а runtime materialize своё содержимое |
| **Quarantine** | Перемещение project-owned paths во внутреннюю директорию `.hgsdlc/quarantine/original/...` |

---

## Поддерживаемые агенты

| Агент | Quarantine target |
|------|-------------------|
| `qwen` | `.qwen` |
| `claude` | `.claude` |
| `gigacode` | `.gigacode` |
| `codex` | `.codex` |
| `opencode` | `.opencode` |

---

## Требования

### REQ-001: Quarantine применяется только к AI-нодам

#### Сценарий: Вход в AI-ноду
- **КОГДА** runtime начинает выполнение AI-ноды
- **ТОГДА** workspace переводится из `project view` в `runtime view`
- **И** после выполнения AI-ноды должен быть восстановлен обратно

#### Сценарий: Вход в command-ноду
- **КОГДА** runtime начинает выполнение command-ноды
- **ТОГДА** quarantine не выполняется

---

### REQ-002: Quarantine target — только agent root directory

Runtime ДОЛЖЕН карантинить только `.<agent>/` directory текущего coding agent.

#### Сценарий: Project-owned `.qwen` существует
- **КОГДА** AI-нода использует `qwen`
- **ТОГДА** `.qwen` переносится в quarantine перед materialization runtime state

#### Сценарий: Project-owned agent directory отсутствует
- **КОГДА** quarantine-target path изначально не существует
- **ТОГДА** runtime регистрирует его как `RUNTIME_OWNED`
- **И** после AI-ноды путь удаляется, если runtime его создал

---

### REQ-003: Markdown rules files не входят в quarantine targets

Root rules files (`AGENTS.md`, `CLAUDE.md`, `QWEN.md`, `GIGACODE.md`, `AGENT.md`) НЕ ДОЛЖНЫ карантиниться как часть текущей модели quarantine.

#### Сценарий: В проекте есть `AGENTS.md`
- **КОГДА** выполняется AI-нода Codex
- **ТОГДА** `AGENTS.md` остаётся в project root
- **И** quarantine переключает только `.codex`

---

### REQ-004: Checkpoint и publish работают только в project view

#### Сценарий: Pre-attempt checkpoint
- **КОГДА** runtime создаёт checkpoint перед AI execution
- **ТОГДА** workspace ещё находится в `project view`

#### Сценарий: Final publish commit
- **КОГДА** publish готовит git snapshot
- **ТОГДА** quarantine уже восстановлен
- **И** runtime-owned agent state не попадает в финальный коммит

---

### REQ-005: Runtime-owned agent state одноразовый

Runtime state текущей AI-ноды НЕ ДОЛЖЕН считаться постоянным project state.

#### Сценарий: Новый вход в AI-ноду
- **КОГДА** AI-нода начинает выполнение
- **ТОГДА** runtime materialize свежие `settings.json`, `skills`, `subagents`

#### Сценарий: Завершение AI-ноды
- **КОГДА** AI-нода завершена
- **ТОГДА** runtime-owned state удаляется или перекрывается восстановленным project-owned state

---

### REQ-006: Restore должен возвращать workspace к исходному виду

#### Сценарий: В проекте был original path
- **КОГДА** quarantine target существовал до AI-ноды
- **ТОГДА** restore возвращает оригинальное содержимое обратно в project root

#### Сценарий: Original path отсутствовал
- **КОГДА** runtime materialize path, которого не было в проекте
- **ТОГДА** restore удаляет этот path и возвращает состояние "path absent"

---

## Инварианты

1. В project root по одному agent path не существует одновременно project-owned и runtime-owned content.
2. Runtime state не должен переживать AI-ноду как валидное состояние проекта.
3. Publish и review видят только восстановленный `project view`.
4. Quarantine больше не зависит от `rules_policy`.
