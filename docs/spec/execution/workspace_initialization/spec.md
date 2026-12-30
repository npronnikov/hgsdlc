---
version: "2.1"
status: implemented
last_updated: 2026-12-12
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
| Система | Готовит checkout/workspace для Run, materialize runtime bootstrap rules, открытые настройки профиля агента, skills и subagents |
| Редактор проекта | Настраивает bootstrap template на `/projects/:projectId/rules` |
| Автор flow | Объявляет `skill_refs` и `subagent_refs` на AI-нодах |
| Admin | Настраивает агента и модель в Runtime |

---

## Термины

| Термин | Определение |
|--------|-----------|
| **Project workspace** | Git-дерево проекта, в котором агент меняет код |
| **Run scope** | Приватная runtime-директория для контекста, логов и артефактов нод |
| **Project Rules** | Project-owned bootstrap template плюс runtime-generated repository rules section |
| **Repository rules section** | Системная секция root rules file со ссылками на rule-файлы выбранных repositories |
| **Skills** | Node-scoped инструкции, materialize из `skill_refs` текущей AI-ноды |
| **Subagents** | Node-scoped provider-specific definitions, materialize из `subagent_refs` текущей AI-ноды |

---

## Требования

### REQ-001: Рабочее пространство Run готовится один раз

Владелец ДОЛЖЕН подготовить workspace до выполнения первой ноды Run. Назначение, входные файлы и параметры фиксируются при создании Run.

#### Сценарий: Первый вход в workspace Run
- **КОГДА** владелец получает Run в `CREATED`
- **ТОГДА** он готовит рабочую ветку каждого выбранного репозитория и фиксирует её базовый SHA
- **И** восстанавливает служебные файлы и вложения Run
- **И** после успешной подготовки переводит Run в `QUEUED`

#### Сценарий: Повторный вход в уже подготовленный workspace
- **КОГДА** воркер продолжает Run с подтверждённым workspace
- **ТОГДА** он использует существующие checkout и базовые SHA. При временной ошибке подготовки повтор опирается на сохранённые входы того же Run

---

### REQ-002: Контекст Run materialize на уровне workspace bootstrap

Во время bootstrap runtime ДОЛЖЕН создать run-scoped служебные директории и manifest контекста.

#### Сценарий: Подготовка runtime metadata
- **КОГДА** workspace bootstrap завершён
- **ТОГДА** существуют директории `.hgsdlc/context`, `.hgsdlc/nodes`, `.hgsdlc/logs`
- **И** записан `context-manifest.json`

---

### REQ-003: Runtime bootstrap rules materialize на уровне Run

Глобальные инструкции ДОЛЖНЫ задаваться не во Flow, а на уровне проекта.

#### Сценарий: Bootstrap rules file
- **КОГДА** runtime готовит workspace Run с непустым шаблоном правил проекта
- **ТОГДА** runtime записывает root rules file
- **И** файл выбирается по coding agent:
  - `codex` → `AGENTS.md`
  - `claude` → `CLAUDE.md`
  - `qwen` → `QWEN.md`
  - `gigacode` → `GIGACODE.md`
- **И** файл содержит `rules_bootstrap_markdown` проекта
- **И** файл содержит generated repository rules section

#### Сценарий: Repository rules section
- **КОГДА** Run запущен с выбранными repositories и непустым шаблоном правил
- **ТОГДА** generated section перечисляет только selected repository aliases
- **И** для каждого alias перечислены `AGENTS.md` (Codex), `CLAUDE.md`, `QWEN.md` и `GIGACODE.md`
- **И** repo-local rules files не перезаписываются

#### Сценарий: Пустой bootstrap template
- **КОГДА** `rules_bootstrap_markdown` пустой или состоит только из whitespace
- **ТОГДА** для любого агента runtime пропускает создание файла правил в корне Run и событие `bootstrap_rules_materialized`
- **И** workspace готов к запуску без этого файла

---

### REQ-004: Публичные настройки выбранного агента

Worker ДОЛЖЕН выбирать секцию по идентификатору фактически запускаемого агента. Вход агента подготавливается отдельно перед созданием процесса.

#### Сценарий: В YAML задан объект settings
- **КОГДА** worker подготавливает рабочую область для AI-ноды
- **И** в профиле выбранного агента задан объект `settings`
- **ТОГДА** worker записывает его в `.<agent>/settings.json`, сохраняя приоритет модели из ноды
- **И** в этот JSON, артефакты и журнал не попадают данные из `auth`

#### Сценарий: Секция не содержит settings
- **КОГДА** в секции задан только источник входа
- **ТОГДА** worker применяет его без создания управляемого проектного JSON

#### Сценарий: Источник недоступен
- **КОГДА** в режиме `profile` отсутствует секция агента, файл входа или необходимые данные
- **ТОГДА** worker отклоняет этот запуск до создания процесса CLI и сохраняет готовность для других агентов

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
