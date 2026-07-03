---
version: "1.0"
status: implemented
last_updated: 2026-06-30
---

# Спецификация: Agent Quarantine (Карантин agent-файлов)

## Назначение

Определяет механизм карантина agent-файлов в рабочем дереве проекта во время выполнения AI-ноды.

Цель карантина:

- не допустить одновременного существования repository-owned agent-файлов и runtime-owned agent-файлов по одному и тому же root path
- обеспечить, что checkpoint и publish работают только с `project view`
- гарантировать, что runtime agent state является одноразовым артефактом текущей AI-ноды

См. [design.md](design.md) для текущей реализации, путей файлов и точек интеграции в runtime.

---

## Участники

| Участник | Роль |
|---------|------|
| Система | Переключает workspace между `project view` и `runtime view` для AI-ноды |
| AI-нода | Работает только в `runtime view`, где доступны runtime agent files |
| Command-нода | Работает только в обычном `project view`, карантин не использует |
| Publish pipeline | Перед финальным git snapshot требует восстановленный `project view` |
| Checkpoint service | Создаёт pre-attempt checkpoint только в `project view` |

---

## Термины

| Термин | Определение |
|--------|-----------|
| **Project-owned agent files** | Файлы агента, пришедшие из репозитория проекта, например `.qwen`, `QWEN.md`, `AGENT.md` |
| **Runtime-owned agent files** | Временные agent-файлы, материализуемые runtime только для текущей AI-ноды |
| **Project view** | Состояние workspace, где видны только project-owned agent files |
| **Runtime view** | Состояние workspace, где project-owned agent files скрыты, а runtime agent files материализованы |
| **Quarantine** | Перемещение project-owned agent files из project root во внутреннюю runtime-директорию `.hgsdlc/quarantine/original/...` |
| **Rules policy** | Политика выбора markdown rules: `flow_only`, `project_only`, `smart` |

---

## Область применения

### REQ-001: Карантин применяется только к AI-нодам

Система ДОЛЖНА применять quarantine lifecycle только для AI-нод.

#### Сценарий: Вход в AI-ноду
- **КОГДА** runtime начинает выполнение AI-ноды
- **ТОГДА** workspace может быть переведён из `project view` в `runtime view`
- **И** после завершения AI-ноды должен быть восстановлен обратно в `project view`

#### Сценарий: Вход в command-ноду
- **КОГДА** runtime начинает выполнение command-ноды
- **ТОГДА** quarantine не выполняется
- **И** `.qwen`, `QWEN.md`, `AGENT.md` и аналогичные agent-файлы не переключаются
- **И** command-нода выполняется в обычном `project view`

---

## Поддерживаемые агенты

### REQ-002: Модель карантина едина для всех поддерживаемых coding agents

Одинаковый lifecycle quarantine ДОЛЖЕН применяться ко всем поддерживаемым coding agents.

#### Поддерживаемые наборы путей

| Агент | Root directory | Agent markdown | Shared markdown |
|------|----------------|----------------|-----------------|
| `qwen` | `.qwen` | `QWEN.md` | `AGENT.md` |
| `claude` | `.claude` | `CLAUDE.md` | `AGENT.md` |
| `gigacode` | `.gigacode` | `GIGACODE.md` | `AGENT.md` |
| `codex` | `.codex` | `CODEX.md` | `AGENTS.md`, `AGENT.md` |

#### Сценарий: Общий lifecycle для разных агентов
- **КОГДА** flow использует любой из поддерживаемых coding agents
- **ТОГДА** quarantine работает по одним и тем же инвариантам владения
- **И** отличаются только agent-specific root paths и markdown filenames

---

## Политика карантина markdown rules

### REQ-003: Root directory карантинится всегда, markdown rules карантинятся по rules policy

Для текущего coding agent его root directory ДОЛЖЕН карантиниться всегда. Markdown rules карантинятся согласно `rules_policy`.

#### Правила для markdown files

| `rules_policy` | Карантин markdown rules |
|---------------|-------------------------|
| `flow_only` | Да |
| `project_only` | Нет |
| `smart` | Да, только если flow имеет `rule_refs` |

#### Сценарий: `project_only`
- **КОГДА** `rules_policy = project_only`
- **ТОГДА** agent root directory переносится в quarantine
- **И** markdown rules проекта остаются в project root

#### Сценарий: `flow_only`
- **КОГДА** `rules_policy = flow_only`
- **ТОГДА** agent root directory и соответствующие markdown rules переносятся в quarantine

#### Сценарий: `smart` c flow rules
- **КОГДА** `rules_policy = smart`
- **И** flow содержит хотя бы один `rule_ref`
- **ТОГДА** markdown rules переносятся в quarantine вместе с agent root directory

#### Сценарий: `smart` без flow rules
- **КОГДА** `rules_policy = smart`
- **И** flow не содержит `rule_refs`
- **ТОГДА** markdown rules не переносятся в quarantine

---

## Lifecycle AI-ноды

### REQ-004: Checkpoint для AI-ноды создаётся только в project view

До любого quarantine-переключения AI-ноды система ДОЛЖНА иметь обычный `project view`.

#### Сценарий: Pre-attempt checkpoint
- **КОГДА** runtime готовится выполнить AI-ноду
- **ТОГДА** pre-attempt checkpoint создаётся до quarantine
- **И** checkpoint фиксирует project-owned agent files, если они есть в проекте

---

### REQ-005: Перед выполнением AI-ноды project-owned agent files скрываются

Перед materialize runtime agent files система ДОЛЖНА убрать project-owned agent files из project root и перенести их в quarantine.

#### Сценарий: Переход в runtime view
- **КОГДА** runtime начинает подготовку AI-ноды
- **ТОГДА** project-owned agent files переносятся в `.hgsdlc/quarantine/original/...`
- **И** в project root больше не остаётся этих project-owned agent paths

---

### REQ-006: Runtime agent state материализуется заново для каждого входа в AI-ноду

Runtime agent state ДОЛЖЕН создаваться заново для каждой AI-ноды и не переиспользоваться как постоянное состояние.

#### Сценарий: Новый вход в AI-ноду
- **КОГДА** AI-нода начинает выполнение
- **ТОГДА** runtime materializes agent settings, runtime rules и runtime skills для текущей ноды
- **И** эти runtime файлы существуют только в рамках текущего выполнения AI-ноды

#### Сценарий: Повторный вход после доработки
- **КОГДА** AI-нода выполняется повторно
- **ТОГДА** runtime снова материализует runtime agent state с нуля
- **И** результат не зависит от runtime state предыдущего прохода

---

### REQ-007: После AI-ноды project view должен быть восстановлен

После завершения AI-ноды runtime ДОЛЖЕН восстановить project-owned agent files в project root.

#### Сценарий: Успешное завершение AI-ноды
- **КОГДА** AI-нода завершилась успешно
- **ТОГДА** runtime agent files удаляются или перезаписываются восстановлением project-owned paths
- **И** workspace возвращается в `project view`

#### Сценарий: В проекте не было agent-файлов (rollback к отсутствию)
- **КОГДА** для quarantine-target пути (например `.gigacode`) в проекте **не было** оригинала
- **И** runtime материализовал по этому пути свой agent state (например injected skills)
- **ТОГДА** restore удаляет runtime-созданный путь
- **И** путь возвращается в исходное (отсутствующее) состояние независимо от `rules_policy`
- **И** флоу не оставляет своих изменений в agent-config директории в финальном коммите

#### Сценарий: Ошибка во время AI-ноды
- **КОГДА** materialization, execution или cleanup AI-ноды падают с ошибкой
- **ТОГДА** runtime делает best-effort восстановление `project view`
- **И** при невозможности restore выполнение завершается явной ошибкой quarantine/restore

---

## Publish и snapshot

### REQ-008: Publish и другие git-снимки должны работать только в project view

Любой git snapshot, который должен представлять проект, ДОЛЖЕН выполняться только после восстановления quarantine.

#### Сценарий: Final publish commit
- **КОГДА** publish pipeline создаёт финальный коммит
- **ТОГДА** перед `git add` и `git commit` project-owned agent files восстановлены
- **И** runtime-owned agent files не попадают в финальный diff

#### Сценарий: Проверка чистоты agent paths
- **КОГДА** система готовится делать git snapshot для agent paths
- **ТОГДА** agent paths не должны содержать runtime/project hybrid state

---

## Инварианты

### REQ-009: Repository-owned и runtime-owned agent files не смешиваются

Система ДОЛЖНА поддерживать следующие инварианты:

1. По одному agent root path в project root существует либо project-owned content, либо runtime-owned content, но не оба одновременно.
2. Runtime state не переживает завершение AI-ноды как валидное рабочее состояние.
3. Repo content внутри `.qwen/skills/...`, `.claude/skills/...` и аналогичных путей не смешивается с runtime skills.
4. Command-ноды никогда не требуют quarantine.
5. Checkpoint AI-ноды всегда снимается только в `project view`.

#### Сценарий: Repo skill и runtime skill имеют одинаковый root
- **КОГДА** в репозитории уже существует, например, `.qwen/skills/...`
- **И** runtime материализует свои skills для AI-ноды
- **ТОГДА** repo-owned `.qwen/skills/...` физически отсутствует из project root на время выполнения AI-ноды
- **И** после restore repo-owned содержимое возвращается как было

---

## Обработка ошибок

### REQ-010: Ошибка restore должна быть явной и диагностируемой

Если восстановление quarantined project files не удалось, runtime ДОЛЖЕН завершиться явной ошибкой.

#### Сценарий: Quarantine source потерян
- **КОГДА** для quarantined path отсутствует `quarantine_path` или отсутствует source в quarantine
- **ТОГДА** runtime завершает операцию ошибкой restore
- **И** failure path не маскируется как обычная ошибка agent execution

#### Сценарий: Best-effort restore
- **КОГДА** run already failing и runtime выполняет cleanup
- **ТОГДА** может использоваться best-effort restore
- **И** сбой best-effort restore логируется явно

---

## Ограничения и примечания

1. **Quarantine касается только agent paths** — `.hgsdlc`, node logs и прочие runtime metadata живут по своим правилам.
2. **Текущая реализация хранит manifest quarantine** — он используется и для восстановления project-owned originals (`TRACKED_ORIGINAL` / `UNTRACKED_ORIGINAL`), и для отката quarantine-target путей, которых не было в проекте: такие пути помечаются `RUNTIME_OWNED` на шаге quarantine и удаляются при restore. Отдельного публичного API регистрации runtime-owned путей нет — запись делает сам шаг quarantine.
3. **`restoreForPublish(...)` и post-AI restore используют один и тот же контракт** — восстановить `project view` и не допустить hybrid state.
4. **Runtime rules file для Codex — `AGENTS.md`** — Codex CLI не читает `CODEX.md`, поэтому flow-правила материализуются в `AGENTS.md` (см. `CodingAgentPort.rulesFileName()`).
