# Погружение в Human Guided SDLC

---

## Содержание

**Часть I — Концепция**

1. [Зачем это нужно: проблема и решение](#1-зачем-это-нужно-проблема-и-решение)
2. [Основные понятия системы](#2-основные-понятия-системы)
3. [Flow — программируемый сценарий для агента](#3-flow--программируемый-сценарий-для-агента)
4. [Каталог и проектные правила: как хранятся и управляются Flow, Skill, Subagent и Project Rules](#4-каталог-и-проектные-правила-как-хранятся-и-управляются-flow-skill-subagent-и-project-rules)
5. [Клиентский путь: от задачи до результата](#5-клиентский-путь-от-задачи-до-результата)

**Часть II — Реализация**

6. [C4 Архитектура системы](#6-c4-архитектура-системы)
7. [Runtime — движок исполнения](#7-runtime--движок-исполнения)
8. [Каталог — техническая реализация](#8-каталог--техническая-реализация)
9. [Ключевые классы](#9-ключевые-классы)
10. [Дополнительные модули](#10-дополнительные-модули)

---

# Часть I — Концепция

---

## 1. Зачем это нужно: проблема и решение

### Проблема с обычным coding-агентом

Когда разработчик работает с AI coding-агентом напрямую — через IDE или CLI — он получает мощный инструмент, но только для себя и только здесь и сейчас. Это создаёт несколько проблем для команды или организации:

**Непредсказуемость поведения.** Агент каждый раз получает разный промпт, руководствуется разными правилами (или не руководствуется никакими). Один разработчик настроил агент одним образом, другой — иначе. Результаты несравнимы.

**Нет точек контроля.** Агент делает изменения в коде, и либо человек принимает всё сразу, либо разбирается самостоятельно. Нет структурированного момента «стоп, проверь вот это».

**Невозможно делегировать.** Личная сессия с агентом не передаётся команде. Нельзя сказать «возьми мой сценарий работы и повтори его на другом проекте» или «Аня запускает, Борис проверяет».

**Нет аудита.** Что агент сделал, почему принял то или иное решение, что было до и после — всё это теряется.

### Что даёт HGD SDLC

**Human Guided SDLC** — это управляемый рантайм для AI coding-агентов. Не просто «добавить человека в процесс», а построить **контролируемую систему**, в которой:

| Свойство | Что это значит на практике |
|----------|---------------------------|
| **Управляемость поведения** | Project Rules задаются как bootstrap template проекта; runtime создаёт root rules file выбранного coding agent и добавляет системную секцию со ссылками на rule-файлы выбранных репозиториев. Skills и subagents подключаются к конкретным AI-нодам. Один и тот же запуск получает воспроизводимый набор инструкций |
| **Структурированный контроль результата** | После каждой значимой ноды — точка проверки (Gate). Человек видит git-diff, артефакты, логи. Принимает или отправляет на доработку с конкретной инструкцией |
| **Воспроизводимость** | Flow — это повторяемый сценарий. Запущенный сегодня и через месяц даст сопоставимый результат, потому что сценарий, skills, subagents и project rules фиксируются на уровне run |
| **Командная работа** | Роли разделены: кто-то пишет flow, кто-то запускает, кто-то проверяет. Сценарий живёт в каталоге, а не в голове одного человека |
| **Наблюдаемость** | Каждое действие агента, каждое решение оператора пишется в аудит-лог с монотонной последовательностью |

> **Суть:** HGD SDLC позволяет «запрограммировать» то, как агент решает задачу, зафиксировать это в виде flow, передать команде и при этом оставаться полностью в контроле на каждом шаге.

---

## 2. Основные понятия системы

Прежде чем идти дальше, важно усвоить несколько ключевых понятий.

### Глоссарий

**Flow** — декларативный YAML-сценарий: граф нод, описывающий что должен делать агент и где нужна проверка человека. Это центральная сущность системы — «программа» для агента.

**Project Rules** — Markdown bootstrap template проекта. Runtime создаёт файл, который реально читает агент (`AGENTS.md` для Codex/OpenCode, `CLAUDE.md` для Claude, `QWEN.md` для Qwen, `GIGACODE.md` для Gigacode), вставляет туда template и добавляет неизменяемую секцию repository rules для выбранных репозиториев run. Это не часть Flow YAML.

**Skill** — Markdown-документ с инструкцией для конкретной задачи. Например: «как строить C4-диаграммы», «как писать unit-тесты в этом проекте». Подключается к отдельной ноде.

**Subagent** — provider-specific описание вспомогательного агента. Подключается к отдельной AI-ноде через `subagent_refs` и materialize в директорию выбранного coding agent.

**Run** — один запуск flow на конкретном проекте. Имеет статус, текущую ноду, историю выполнения, артефакты.

**Node (нода)** — один шаг в flow. Бывает пяти типов: `ai`, `human_approval`, `human_input`, `command`, `terminal`.

**Gate** — точка остановки в run, ожидающая действия человека. Создаётся нодами типа `human_approval` и `human_input`. Пока gate открыт — run не движется.

**Artifact (артефакт)** — файл, созданный или изменённый в ходе выполнения ноды. Бывает `scope=project` (файл в рабочей директории проекта) или `scope=run` (временный файл конкретного запуска).

**Checkpoint** — git-коммит, автоматически создаваемый перед запуском AI-ноды. Позволяет откатить workspace к состоянию «до агента» если результат не устроил.

**Catalog** — git-репозиторий с опубликованными версиями flow, skill и subagent. Артефакты в каталоге иммутабельны и версионированы.

**Project** — проект (git-репозиторий) в котором будет весить разработка с применением данной системы.

### Как понятия связаны между собой

```
Catalog (git-repo)
├── Flow@1.0  ──── node refs ──→  Skill@1.0
│                                  Subagent@1.0
│
Project (git-repo с кодом)
├── Project Rules ── materialize ──→ AGENTS.md / CLAUDE.md / QWEN.md / GIGACODE.md
└── Run  ──── исполняет ──→  Flow@1.0 (слепок на момент создания)
      │
      ├── Node: ai  ──→ project rules + skill_refs + subagent_refs + checkpoint + агент → Artifact
      ├── Node: human_approval  ──→ Gate  ← оператор: approve / rework
      ├── Node: human_input     ──→ Gate  ← оператор: вводит данные
      └── Node: terminal  ──→  commit / PR
```

---

## 3. Flow — программируемый сценарий для агента

Flow — это не просто «список шагов». Это способ зафиксировать **как именно** нужно решать конкретный тип задачи, и сделать это решение воспроизводимым.

### Почему flow, а не просто промпт

Один большой промпт «реализуй фичу» — это чёрный ящик: агент получает всё сразу и делает что захочет. Flow разбивает процесс на управляемые шаги:

- Сначала агент **задаёт уточняющие вопросы** → человек **отвечает** (human_input)
- Потом агент **пишет требования** → человек **проверяет** (human_approval, с rework если нужно)
- Потом агент **пишет план** → человек **одобряет** (human_approval)
- Потом агент **реализует** → человек **ревьюит код** (human_approval)

На каждом шаге человек видит ровно то, что сделал агент, и принимает осознанное решение. Если что-то не так — отправляет на доработку с конкретной инструкцией.

### Типы нод

**`ai`** — запуск coding-агента. Агент получает промпт, project rules, node-specific skills/subagents и execution context, затем работает в рабочей директории проекта.

```
Что задаётся:
- instruction          — что конкретно нужно сделать на этом шаге
- model                — опциональная модель для конкретной AI-ноды
- skill_refs           — какие инструкции дать агенту дополнительно
- subagent_refs        — каких вспомогательных агентов materialize для этой ноды
- execution_context    — какие файлы/данные передать в контекст
- produced_artifacts   — что агент должен создать
- expected_mutations   — какие файлы должен изменить

Переходы:
- routing_type=static:
  - on_success → переход при успехе (единственный handler)
- routing_type=dynamic:
  - route в step-summary.json обязателен
  - route должен совпасть с объявленным on_* handler
- on_rework для ai/command:
  - transition                   — целевая нода для revisit
  - keep_changes                 — сохранить изменения или откатить
  - session_policy               — new_session | resume_previous_session
  - max_loop_count               — лимит циклов (обязателен для циклических переходов)

Авто-retry при транзиентных ошибках (опционально):
- retry_policy:
    attempts   — число дополнительных попыток после первого фейла
    on_errors  — коды ошибок для авто-retry (AGENT_EXECUTION_FAILED,
                 AGENT_SESSION_RESUME_FAILED, NODE_VALIDATION_FAILED)

Важно: `on_failure` для `ai`/`command` не используется. При ошибке runtime переходит в `failure_node_id` (implicit failure transition).
```

#### Переопределение модели для конкретной AI-ноды

У AI-ноды можно задать поле `model`, если конкретный шаг flow должен запускаться не на дефолтной модели агента, а на другой.

Где это задаётся:
- в редакторе flow, в панели AI-ноды есть поле `Model (optional)`;
- в YAML это сохраняется как `model: <model-id>` внутри ноды;
- в runtime это поле попадает в `flow_snapshot` и отображается в `Run Console` / `Flow Debugger` во вкладке `Info`.

Пример:

```yaml
- id: ai-clarifying-questions
  title: Генерация уточняющих вопросов
  type: ai
  model: GLM-5.2
  instruction: |
    Сформулируй уточняющие вопросы по запросу пользователя.
```

Как это работает технически:
- значение `node.model` не меняет поведение агента само по себе;
- runtime только подставляет его в шаблон launch/init-команды как `{{MODEL}}`;
- значит в `Settings -> Runtime` команда запуска агента должна содержать placeholder `{{MODEL}}`.

Например:
- `qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}`
- `claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}`

Ограничение текущей реализации:
- если у ноды `model` пустой, `{{MODEL}}` подставляется как пустая строка;
- поэтому администратор runtime должен сам следить, чтобы шаблон launch-команды корректно переживал отсутствие значения или чтобы модель задавалась на уровне ноды явно.

**`human_approval`** — точка ревью. Останавливает run, оператор видит git-diff, артефакты, лог. Решает: принять или отправить на доработку.

```
Что задаётся:
- on_approve → нода при одобрении
- on_rework  → нода для повторного выполнения (через `transition`)
```

**`human_input`** — точка ввода данных оператором. Агент создаёт файл (например, список вопросов), оператор его редактирует и отправляет.

```
Что задаётся:
- execution_context с modifiable=true — какие файлы оператор может редактировать
- on_submit → нода после отправки
```

**`command`** — выполнение shell-команды в рабочей директории. Например, запуск тестов или линтера.

```
Что задаётся:
- instruction — команда (выполняется в bash -lc)
- on_success  → нода при успехе (ошибка → run FAILED)
```

**`terminal`** — завершение flow. При обычном завершении run публикует результаты (commit или PR) и завершается COMPLETED. При ошибках executor-нод runtime идёт в `failure_node_id` (это terminal), и run завершается FAILED.

### Как данные передаются между нодами — артефакты

Каждая нода может **создавать** файлы (`produced_artifacts`) и **принимать** файлы из других нод через `execution_context`.

```
Нода A: ai
  → produced_artifact: scope=run, path=questions.md
         ↓
Нода B: human_input
  → execution_context: artifact_ref(scope=run, node_id=A, path=questions.md, modifiable=true)
  → оператор редактирует questions.md
         ↓
Нода C: ai
  → execution_context: artifact_ref(scope=run, node_id=B, path=questions.md, transfer_mode=by_value)
  → агент видит answers в промпте inline
```

`transfer_mode` управляет тем, как артефакт попадает к агенту:
- `by_ref` — агент получает путь к файлу и читает его сам
- `by_value` — содержимое файла встраивается прямо в промпт (лимит 64KB)

### Важный нюанс про glob и множественные файлы

`artifact_ref` в runtime — **скалярная ссылка на один файл**, а не контейнер для списка файлов.

Это значит:
- literal `path` без glob разрешается напрямую в один путь;
- glob `path` с `node_id` ищет совпадения среди `produced_artifacts` этой ноды;
- если совпадение ровно одно — ссылка разрешается;
- если совпадений несколько — нода падает с `MISSING_EXECUTION_CONTEXT`.

Следствие для проектирования flow:
- если одна нода создаёт **набор файлов** одного logical artifact set, downstream-нода не должна
  ссылаться на этот набор одним `artifact_ref` на glob;
- вместо этого upstream-нода должна создать **агрегирующий manifest/index-артефакт**, который
  перечисляет все файлы набора;
- downstream получает именно этот manifest как scalar input и уже по нему читает нужные файлы.

Типичный пример:
- `specs/<capability>/spec.md` может быть несколько;
- значит в `execution_context` лучше передавать не `specs/*/spec.md`, а `specs-index.md`,
  который перечисляет активные spec-файлы текущего change.

### Пример минимального flow

```yaml
id: implement-and-review
version: "1.0"
canonical_name: implement-and-review@1.0
title: Реализация с ревью
start_node_id: implement
failure_node_id: failed
fail_on_missing_declared_output: true
fail_on_missing_expected_mutation: false

nodes:

  - id: implement
    title: Реализация
    type: ai
    routing_type: static
    instruction: |
      Реализуй функцию согласно запросу пользователя.
    skill_refs:
      - write-unit-tests@1.0     # инструкция: как писать тесты в этом проекте
    execution_context:
      - type: user_request       # запрос пользователя → секция Task промпта
    produced_artifacts:
      - path: src/Foo.java
        scope: project
        required: true           # ошибка если файл не создан
    on_success:
      transition: review

  - id: review
    title: Ревью результата
    type: human_approval
    on_approve:
      transition: done
    on_rework:
      transition: implement       # повторить ноду implement

  - id: done
    title: Завершение
    type: terminal

  - id: failed
    title: Ошибка
    type: terminal
```

Глобальные репозиторные инструкции больше не задаются через `rule_refs` в Flow. Они живут на уровне проекта в `Project Rules` и materialize в rules file выбранного coding agent. Во Flow остаются только node-specific `skill_refs` и `subagent_refs`.

### Матрица переходов

| Событие | Результат |
|---------|-----------|
| AI-нода — успех | → `on_success` |
| AI static — есть `route` в step-summary | route игнорируется, выполняется `on_success` |
| AI dynamic — нет `route` в step-summary | ошибка выполнения, переход в `failure_node_id` |
| AI-нода — ошибка | implicit failure transition → `failure_node_id` |
| Command — успех | → `on_success` |
| Command — ошибка | implicit failure transition → `failure_node_id` |
| Human input — валидные данные | → `on_submit` |
| Human input — невалидные данные | gate остаётся открытым |
| Human approval — approve | → `on_approve` |
| Human approval — rework (keep) | → `on_rework`, workspace не меняется |
| Human approval — rework (discard) | `git reset --hard` + `git clean -fd`, → `on_rework` |
| AI/Command dynamic — route=`on_rework` | `rework_instruction` сохраняется, выполняется revisit по `on_rework.transition` |
| AI/Command dynamic — превышен `max_loop_count` | переход в `failure_node_id` |
| Terminal через success-ветку | run → WAITING\_PUBLISH → COMPLETED |
| Terminal через `failure_node_id` | run FAILED |

---

## 4. Каталог и проектные правила: как хранятся и управляются Flow, Skill, Subagent и Project Rules

### Зачем нужен каталог

Каталог — это библиотека проверенных сценариев. Вместо того чтобы каждый разработчик писал свои промпты, команда поддерживает набор версионированных flow, skills и subagents, которые можно использовать повторно.

Ключевые свойства:
- **Версионирование:** `my-flow@1.0` и `my-flow@2.0` — разные артефакты, оба доступны
- **Иммутабельность:** опубликованная версия никогда не изменяется
- **Approval workflow:** перед публикацией артефакт проходит ревью

### Жизненный цикл артефакта

```mermaid
stateDiagram-v2
    [*] --> DRAFT : Создать / редактировать в UI
    DRAFT --> PENDING_APPROVAL : Сохранить с status=published
    PENDING_APPROVAL --> APPROVED : Admin делает approve
    PENDING_APPROVAL --> REJECTED : Admin отклоняет
    REJECTED --> DRAFT : Разблокировать для правок
    APPROVED --> PUBLISHED : Publication pipeline завершён\n(git push + PR создан)
    PUBLISHED --> [*] : Иммутабелен, доступен в каталоге
```

### Project Rules — bootstrap правил проекта

Project Rules — это Markdown bootstrap template проекта. Runtime создаёт root rules file выбранного coding agent (`AGENTS.md`, `CLAUDE.md`, `QWEN.md` или `GIGACODE.md`; OpenCode и Codex оба используют `AGENTS.md`), добавляет пользовательский template и системную секцию со ссылками на rule-файлы выбранных репозиториев. Template задаёт **общие ограничения и соглашения**: архитектурные паттерны, требования к безопасности, стиль кода, обязательные команды проверки.

**Данные Project Rules:**

| Поле | Обязательно | Описание |
|------|:-----------:|----------|
| `rules_bootstrap_markdown` | Нет | Редактируемый bootstrap template проекта |
| selected repositories run | Да | Определяют системную repository rules section |
| coding agent run | Да | Определяет root rules file: `AGENTS.md`, `CLAUDE.md`, `QWEN.md` или `GIGACODE.md` |

Как связывается с runtime: не через Flow YAML, а через страницу проекта `/projects/:projectId/rules`. Пользователь редактирует только bootstrap template. Runtime всегда добавляет неизменяемую секцию repository rules, которая перечисляет `AGENTS.md` (Codex/OpenCode), `CLAUDE.md`, `QWEN.md` и `GIGACODE.md` внутри выбранных репозиториев конкретного run.

### Skill — инструкция для конкретной задачи

Skill — Markdown-документ с узкоспециализированной инструкцией. Если Project Rules отвечают на вопрос «как вообще нужно писать код в этом проекте», то Skill — «как конкретно выполнять эту задачу».

**Параметры Skill:**

| Поле | Обязательно | Описание |
|------|:-----------:|----------|
| `canonical_name` | Да | Уникальный ключ: `имя@версия` |
| `version` | Да | Semver строка |
| `kind` | Да | Всегда `skill` |
| `tags` | Нет | Теги для поиска в каталоге |
| `description` | Нет | Краткое описание |
| `status` | Да | `draft` / `published` |
| тело (Markdown) | Да | Инструкции |
| дополнительные файлы | Нет | Skill может иметь несколько файлов (primary + attachments) |

Как связывается с flow: `skill_refs: [write-unit-tests@1.0]` в конкретной ноде. Агент получает skill как отдельный файл рядом с промптом.

### Subagent — вспомогательный агент для конкретной AI-ноды

Subagent — provider-specific определение вспомогательного агента. Он нужен, когда AI-нода должна передать часть работы специализированному помощнику: ревьюеру, архитектору, тестировщику, аналитику.

**Параметры Subagent:**

| Поле | Обязательно | Описание |
|------|:-----------:|----------|
| `canonical_name` | Да | Уникальный ключ: `имя@версия` |
| `version` | Да | Semver строка |
| `provider` | Да | Целевой coding agent/provider |
| `status` | Да | `draft` / `published` |
| provider-specific файл | Да | Конфигурация subagent в формате выбранного provider |

Как связывается с flow: `subagent_refs: [reviewer@1.0]` в конкретной AI-ноде. Runtime пересоздаёт node-scoped subagents при каждом входе в AI-ноду, поэтому subagents не протекают между шагами flow.

### Flow — параметры YAML

Полный разбор всех полей flow YAML:

```yaml
# ── ЗАГОЛОВОК ────────────────────────────────────────────────────
id: my-flow                      # Уникальный slug (без пробелов)
version: "1.0"                   # Semver
canonical_name: my-flow@1.0     # <id>@<version> — ключ для запуска
title: Моё описание
description: |
  Что делает этот flow.
status: published                # draft | published

# ── СТАРТОВАЯ НОДА ───────────────────────────────────────────────
start_node_id: first-step
failure_node_id: failed-terminal   # terminal-нода для implicit failure transition

# ── PROJECT RULES ────────────────────────────────────────────────
# В Flow не указываются.
# Repo-wide инструкции задаются на уровне проекта и materialize
# в AGENTS.md / CLAUDE.md / QWEN.md / GIGACODE.md

# ── ГЛОБАЛЬНАЯ ПОЛИТИКА ВАЛИДАЦИИ ────────────────────────────────
fail_on_missing_declared_output: true   # Ошибка если required artifact не создан
fail_on_missing_expected_mutation: false # Ошибка если required mutation не изменилась

# ── НОДЫ ─────────────────────────────────────────────────────────
nodes:
  - id: first-step
    title: Первый шаг
    type: ai                     # ai | human_approval | human_input | terminal | command
    routing_type: static         # ai: static | dynamic

    execution_context:
      - type: artifact_ref       # Файл из workspace или другой ноды
        scope: project           # project (workspace root) | run (output другой ноды)
        path: docs/spec.md
        node_id: prev-step       # Только для scope=run: откуда брать артефакт
        required: false
        transfer_mode: by_ref    # by_ref (путь) | by_value (inline content, лимит 64KB)

    instruction: |               # Только для ai/command
      Реализуй функцию...

    skill_refs:                  # Только для ai
      - write-unit-tests@1.0

    subagent_refs:               # Только для ai
      - reviewer@1.0

    produced_artifacts:          # Что нода создаёт
      - path: src/Foo.java
        scope: project           # project | run
        required: true

    expected_mutations:          # Файлы которые нода должна изменить
      - path: README.md
        scope: project
        required: true


    on_success:
      transition: next-step      # Переходы задаются только объектом

    # Для ai/command dynamic handlers доступны атрибуты:
    on_rework:
      transition: first-step
      max_loop_count: 3
      keep_changes: true
      session_policy: resume_previous_session
```

Атрибуты dynamic routing (полный перечень для handler):
- `transition` — целевая нода (обязательно)
- `max_loop_count` — лимит циклов (обязательно для циклических переходов)
- `keep_changes` — для `on_rework` у `ai/command` (обязательно)
- `session_policy` — `new_session` или `resume_previous_session` (для `on_rework` у `ai/command` обязательно)

---

## 5. Клиентский путь: от задачи до результата

### Роли в системе

В системе есть две группы ролей.

**Глобальные роли:**

| Роль | Назначение |
|------|------------|
| `ADMIN` | Управляет пользователями, настройками, публикациями и всеми проектами |
| `FLOW_CONFIGURATOR` | Настраивает каталог, проекты, project rules, runtime и может работать как платформенный оператор |

**Командные роли:**

| Роль | Назначение |
|------|------------|
| `PRODUCT_OWNER` | Работает с проектами и runs своей команды через product UI, но не редактирует project rules и не управляет run console |
| `TEAM_MEMBER` | Работает с runs и gates своей команды, обычно является исполнителем gate-решений |

`TECH_APPROVER` — устаревшая legacy-роль. В текущей модели она нормализуется в `TEAM_MEMBER` и не должна использоваться в новых flow.

### Доступ к ключевым действиям

| Действие | ADMIN | FLOW_CONFIGURATOR | PRODUCT_OWNER | TEAM_MEMBER |
|----------|:-----:|:-----------------:|:-------------:|:-----------:|
| Overview, runs, open gates | ✓ | ✓ | своя команда | своя команда |
| Создание проекта | ✓ | ✓ | своя команда | своя команда |
| Редактирование проекта | ✓ | ✓ | своя команда | своя команда |
| Project Rules | ✓ | ✓ | просмотр | просмотр |
| Flows / Skills / Subagents: просмотр | ✓ | ✓ | ✓ | ✓ |
| Flows / Skills / Subagents: редактирование и публикация | ✓ | ✓ | — | — |
| Runtime Settings | ✓ | ✓ | просмотр | просмотр |
| Publication queue | ✓ | ✓ | — | — |
| Users | ✓ | — | — | — |
| Product run launch | ✓ | ✓ | своя команда | — |
| Run Console launch / operate | ✓ | ✓ | — | своя команда |

Для `human_approval` и `human_input` нод доступ к решению задаётся в Flow через `allowed_roles`.

```yaml
- id: approve-plan
  type: human_approval
  allowed_roles:
    - PRODUCT_OWNER
  on_approve:
    transition: implement
```

Если `allowed_roles` не указан, gate по умолчанию доступен роли `TEAM_MEMBER`. `ADMIN` и `FLOW_CONFIGURATOR` считаются platform operators и могут отвечать на gate независимо от `allowed_roles`.

### Сквозной пример: «Добавь фичу с вопросами, требованиями и ревью»

Допустим, есть flow из 7 нод. Вот что видит и делает оператор на каждом шаге:

**Шаг 1. Запуск Run**

Оператор открывает **RunLaunch** — выбирает проект, flow, вводит feature request:
```
Добавь кнопку "Экспорт" в таблицу пользователей.
Кнопка должна скачивать CSV.
```
Нажимает «Запустить». Система создаёт Run и сразу начинает выполнение.

**Шаг 2. AI-нода: агент задаёт вопросы**

Агент анализирует запрос и создаёт файл `questions.md`. Run останавливается на gate `human_input`.

**Шаг 3. Gate: оператор отвечает на вопросы**

Оператор открывает **GatesInbox** → видит открытый gate → открывает **HumanGate**. Перед ним файл `questions.md` для редактирования:

```markdown
1. Нужна ли пагинация в CSV или весь список?
2. Какие колонки включать?
3. Нужна ли авторизация для скачивания?
```

Оператор заполняет ответы, нажимает «Отправить».

**Шаг 4–5. AI-ноды: требования и план**

Агент последовательно создаёт `requirements.md` и `plan.md`. Каждый файл виден в RunConsole по мере готовности.

**Шаг 6. Gate: оператор одобряет план**

Оператор видит план реализации. Если план нужно скорректировать — нажимает «Rework» и пишет инструкцию: _«Добавь в план шаг с unit-тестами для сервиса экспорта»_. Run возвращается к ноде плана, агент получает уточнение в промпте.

**Шаг 7. AI-нода: реализация**

Агент реализует фичу. Перед этим автоматически создаётся **checkpoint** (git commit). Агент пишет код, тесты, меняет файлы.

**Шаг 8. Gate: ревью кода**

Оператор видит **полный git-diff** от checkpoint до текущего состояния:
- Список изменённых файлов
- Построчный diff по каждому файлу

Если код устраивает — **Approve**. Если нет — **Rework (discard)**: workspace откатится к checkpoint, агент перезапустится с уточнением.

**Шаг 9. Завершение**

Terminal-нода делает финальный commit и, если выбран режим `PR`, создаёт pull request в целевую ветку. Run становится **COMPLETED**, PR-ссылка доступна в UI.

```
RunConsole показывает:
  ✓ ai-analyze-request    [SUCCEEDED, 23s]
  ✓ human-answer-questions [GATE_APPROVED]
  ✓ ai-write-requirements [SUCCEEDED, 41s]
  ✓ ai-build-plan         [SUCCEEDED, 35s]
  ✓ approve-plan          [GATE_APPROVED, rework x1]
  ✓ ai-implement          [SUCCEEDED, 2m 14s]
  ✓ approve-implementation[GATE_APPROVED]
  ✓ terminal              → PR #47 создан
```

---

# Часть II — Реализация

---

## 6. C4 Архитектура системы

### Уровень 1 — Context

```mermaid
C4Context
    title System Context — Human Guided SDLC

    Person(operator, "Operator / Reviewer", "Запускает runs, работает с gates, проверяет результаты")
    Person(admin, "Admin", "Утверждает публикации, управляет настройками")

    System(hgsdlc, "Human Guided SDLC", "Управляемый рантайм для AI coding-агентов.\nВерсионирует flow/skill/subagent, materialize project rules,\nобеспечивает человеческий контроль и аудит.")

    System_Ext(agent, "Coding Agent", "AI coding agent — запускается как subprocess\n(Claude Code / Qwen / Gigacode / Codex / OpenCode)")
    System_Ext(gitWorkspace, "Git Workspace", "Проектный git-репозиторий.\nРабочая директория агента.")
    System_Ext(catalogRepo, "catalog-repo", "Git-каталог с опубликованными\nYAML-артефактами (flow/skill/subagent)")
    System_Ext(github, "GitHub / GitLab", "Хостинг PR для публикаций\nи финальных merge")

    Rel(operator, hgsdlc, "Web UI: runs, gates, артефакты")
    Rel(admin, hgsdlc, "Web UI: публикации, настройки")
    Rel(hgsdlc, agent, "Запускает subprocess с промптом и workspace")
    Rel(hgsdlc, gitWorkspace, "checkout, checkpoint commits, push")
    Rel(hgsdlc, catalogRepo, "clone, write YAML, commit, push")
    Rel(hgsdlc, github, "Создаёт Pull Requests")
```

### Уровень 2 — Container

```mermaid
C4Container
    title Container Diagram — Human Guided SDLC

    Person(user, "Operator / Admin")

    Container(frontend, "Frontend SPA", "React 18 + Vite + Ant Design", "Runs, flows, каталог, gates, публикации, аудит")
    Container(backend, "Backend API", "Java 21 + Spring Boot 3.3", "REST API, runtime-движок, publication pipeline, аутентификация")
    ContainerDb(db, "PostgreSQL 16", "База данных", "Runs, артефакты, gate instances, audit events, publication jobs, catalog versions")
    Container(workspace, "Git Workspace", "Файловая система", "Проектный git-репозиторий.\nАгент пишет сюда код.")
    Container(catalogGit, "catalog-repo", "Git + YAML", "Иммутабельный каталог flow/skill/subagent")
    Container(agent, "Coding Agent", "CLI subprocess", "AI coding agent (Claude Code / Qwen / Gigacode / Codex / OpenCode).\nЧитает AGENTS.md/CLAUDE.md/QWEN.md/GIGACODE.md и .<agent>/skills/")

    Rel(user, frontend, "HTTPS, браузер")
    Rel(frontend, backend, "REST /api/*, Bearer token")
    Rel(backend, db, "JPA / JDBC (Hibernate + Liquibase)")
    Rel(backend, workspace, "WorkspacePort → DefaultWorkspaceAdapter (NIO)")
    Rel(backend, agent, "ProcessExecutionPort → subprocess (stdin/stdout)")
    Rel(backend, catalogGit, "git clone / commit / push")
```

### Уровень 3 — Component: Runtime

```mermaid
graph TB
    subgraph api["API Layer"]
        RC["RuntimeController\n30+ endpoints"]
    end

    subgraph facade["Facade"]
        RS["RuntimeService\nthin facade"]
    end

    subgraph lifecycle["Lifecycle"]
        RLS["RunLifecycleService\ncreate / start / resume / cancel / recover"]
    end

    subgraph engine["Execution Engine — tick loop"]
        RSS["RunStepService\ntick()"]
        NER["NodeExecutionRouter\ndispatch by node_kind"]
        AIN["AiNodeExecutor"]
        HAN["HumanApprovalNodeExecutor"]
        HIN["HumanInputNodeExecutor"]
        CMN["CommandNodeExecutor"]
        TRN["TerminalNodeExecutor"]
    end

    subgraph agent["Agent Strategy"]
        CAS["CodingAgentStrategy\ninterface — точка расширения"]
        QAS["ClaudeCodingAgentStrategy\nQwenCodingAgentStrategy\nGigacodeCodingAgentStrategy\nCodexCodingAgentStrategy\nOpenCodeCodingAgentStrategy"]
        APB["AgentPromptBuilder\nbuild prompt from template"]
    end

    subgraph gates["Gate Management"]
        GDS["GateDecisionService\napprove / rework / submit-input"]
        GRS["GitReviewService\ngit diff / PR comments"]
    end

    subgraph publish["Publish Pipeline"]
        RPS["RunPublishService\ncommit / push / PR"]
    end

    subgraph tx["Audit & TX"]
        RTS["RuntimeStepTxService\naudit events — REQUIRES_NEW"]
    end

    RC --> RS
    RS --> RLS & RSS
    RSS --> NER
    NER --> AIN & HAN & HIN & CMN & TRN
    AIN --> CAS --> QAS --> APB
    TRN --> RPS
    RC --> GDS
    GDS --> GRS
    AIN & HAN & HIN --> RTS
```

**Гексагональная архитектура backend:**

```
ru.hgd.sdlc/
├── domain/        # JPA-сущности, value objects (без Spring/Jackson)
│   ├── catalog/   # skill/, subagent/, workflow/ (FlowVersion и др.)
│   ├── execution/ # Run, Gate, Artifact, AuditLog, NodeExecution
│   ├── auth/  benchmark/  project/  publication/  settings/  webhook/  ...
│
├── application/   # Use cases, порты (port/in, port/out), команды, результаты
│   ├── execution/
│   │   ├── service/   # RunStepService, RunLifecycleService, GateDecisionService, ...
│   │   └── ...        # AgentPromptBuilder, AuditTxService, NodeExecutionTxService, ...
│   ├── catalog/  auth/  benchmark/  publication/  settings/  webhook/  ...
│
├── adapters/
│   ├── rest/          # REST-контроллеры (по доменам)
│   ├── persistence/   # JPA-репозитории и persistence-адаптеры
│   └── plugin/
│       ├── executor/  # AiNodeExecutor, CommandNodeExecutor, HumanApprovalNodeExecutor, ...
│       ├── agent/     # ClaudeCodingAgentStrategy, QwenCodingAgentStrategy,
│       │              # GigacodeCodingAgentStrategy, CodexCodingAgentStrategy,
│       │              # OpenCodeCodingAgentStrategy
│       └── shared/    # DefaultWorkspaceAdapter, DefaultProcessExecutionAdapter
│
└── bootstrap/     # Инициализация приложения, seed-данные
```

Слоёвые правила принудительно проверяются тестом `ArchitectureTest` (ArchUnit):
- `domain` не зависит от Spring / Jackson / application / adapters
- `application` не зависит от adapters / jakarta.persistence / spring.web
- `adapters.rest` не зависит от `adapters.persistence`

---

## 7. Runtime — движок исполнения

### OpenCode runtime

Для `coding_agent=opencode` runtime использует общий ACP execution path и запускает агент командой `opencode acp`. На runtime host должен быть установлен `opencode` CLI и доступен в `PATH`.

OpenCode читает root rules file `AGENTS.md`, поэтому отдельный `OPENCODE.md` не создаётся. Skills materialize в `.opencode/skills/<canonical_name>/SKILL.md`, subagents — в `.opencode/agents/<subagent_id>.md`. Если включён Agent Settings JSON, runtime пишет OpenCode config в `opencode.json` в project root, а не в `.opencode/settings.json`.

### Codex runtime

Для `coding_agent=codex` runtime использует тот же общий ACP execution path, что и другие ACP-совместимые агенты. Runtime запускает настроенную ACP server command, например `npx -y @agentclientprotocol/codex-acp`, а prompt, model selection, session creation/resume и cancellation передаёт через ACP.

Для Codex не должно быть отдельного lifecycle-механизма или fake `agent_session_id`. Ограничения старого headless CLI-подхода без ACP не являются целевой runtime-моделью.

Codex-specific часть ограничивается provider conventions:

- Codex читает root rules file `AGENTS.md`; runtime materialize этот файл так же, как для OpenCode.
- Skills и subagents materialize в provider-specific директории, если они поддержаны выбранной Codex ACP-интеграцией.
- Возможности вроде `loadSession`, `shared_run_session`, model switching и cancellation должны описываться как capability выбранного ACP server, а не как отдельная ветка `if codex`.

Следствие для session lifecycle:

- `agent_session_id` должен быть реальным ACP session id, возвращённым `newSession`.
- `session_policy=resume_previous_session` должен работать через ACP `loadSession(sessionId)`.
- `ai_session_mode=shared_run_session` допустим для Codex, если выбранный Codex ACP server поддерживает `loadSession` для сохранённой run session.
- Если конкретная версия Codex ACP server не поддерживает нужную capability, runtime должен отказать через явную validation/capability error, а не переходить на отдельный Codex-specific execution path.

### Жизненный цикл Run

```mermaid
stateDiagram-v2
    [*] --> CREATED : POST /api/runs
    CREATED --> RUNNING : startRun() — async after commit\ngit checkout work_branch
    RUNNING --> RUNNING : tick() — executor-нода выполнена\nadvance currentNodeId
    RUNNING --> WAITING_GATE : tick() — gate-нода открылась
    WAITING_GATE --> RUNNING : approve / submit-input / rework
    RUNNING --> WAITING_PUBLISH : terminal-нода (success-ветка)
    WAITING_PUBLISH --> COMPLETED : publish succeeded
    WAITING_PUBLISH --> PUBLISH_FAILED : publish error
    PUBLISH_FAILED --> WAITING_PUBLISH : POST /api/runs/{runId}/publish/retry
    RUNNING --> FAILED : terminal (failure-ветка)\nили unrecoverable error
    FAILED --> RUNNING : POST /api/runs/{runId}/retry\nnote: only for retryable AI failures\nwith rollback to pre-attempt checkpoint
    RUNNING --> CANCELLED : user cancel
    WAITING_GATE --> CANCELLED : user cancel
```

> **Retry AI node** (`POST /api/runs/{runId}/retry`): доступен только когда `run.status=FAILED`, `run.error_code` равен `NODE_VALIDATION_FAILED`, `AGENT_EXECUTION_FAILED` или `AGENT_SESSION_RESUME_FAILED`, и последняя failed нода имеет `node_kind=ai`. Перед новой попыткой runtime делает rollback workspace к `pre_attempt_sha` этой ноды, затем создаёт новый `node_execution` с `attempt_no = previous + 1`. `run_id` не меняется.

**Ключевые поля RunEntity:**

| Поле | Тип | Описание |
|------|-----|----------|
| `id` | UUID | Идентификатор run |
| `flow_snapshot_json` | TEXT | Слепок YAML flow на момент создания (иммутабелен) |
| `status` | RunStatus | Текущий статус state machine |
| `current_node_id` | String | ID текущей ноды |
| `feature_request` | TEXT | Запрос пользователя — секция Task в промпте |
| `pending_rework_instruction` | TEXT | Инструкция к доработке — секция Clarification |
| `work_branch` | String | Ветка где работает агент |
| `target_branch` | String | Целевая ветка для финального PR |
| `publish_mode` | Enum | LOCAL (только commit) / PR (commit + push + PR) |
| `workspace_root` | String | Путь к рабочей директории проекта |
| `resource_version` | long | Optimistic locking (@Version) |

### Tick-loop — основной цикл движка

```
tick(runId):
  1. Загрузить RunEntity из БД
  2. Парсить flow_snapshot_json → FlowModel
  3. Найти NodeModel по current_node_id
  4. NodeExecutionRouter.route(nodeKind) → NodeExecutor
  5. executor.execute(run, node, execution) → NodeTransition
  6. run.currentNodeId = transition.targetNodeId
  7. Если не gate и не terminal → tick() снова (async)
```

### Как клеится промпт

Промпт для AI-ноды собирается `AgentPromptBuilder` по шаблону `prompt-template.md` с локализацией из `prompt-texts.ru.yaml`.

**Структура промпта (что и откуда):**

```
┌────────────────────────────────────────────────────────┐
│ [SYSTEM INTRO]  — всегда первым                        │
│ Ты — автоматизированная система...  ← system_intro    │
│ Термины (Запрос пользователя, Инструкция узла,         │
│ Задача на переработку, Входные файлы, Итог шага...)    │
│ Правила выполнения (7 пунктов)                         │
│                                                        │
│ [WORKFLOW PROGRESS]  — если есть завершённые AI-шаги   │
│ Прогресс флоу — вы на шаге N (step-id):  ← summaries  │
│ - Шаг 1 — step-id: краткое резюме шага                 │
│                                                        │
│ [USER REQUEST]  — если задан featureRequest            │
│ Запрос пользователя:           ← run.featureRequest    │
│ Добавь кнопку "Экспорт"...                             │
│                                                        │
│ [TASK]  — переключается в зависимости от режима        │
│  Обычный режим:                                        │
│   Инструкция узла:             ← node.instruction     │
│   Реализуй согласно требованиям...                     │
│  Rework-режим:                                         │
│   Задача на переработку:       ← run.pendingReworkInstruction │
│   Кнопка должна быть красной...                        │
│   Инструкция узла (контекст):  ← node.instruction     │
│   Реализуй согласно требованиям...                     │
│                                                        │
│ [INPUTS]  — только если есть artifact_ref контекст     │
│ Входные файлы:                 ← resolved execution_context │
│ - docs/spec.md                 by_ref: путь к файлу    │
│ - [inline 2048 bytes]          by_value: контент       │
│                                                        │
│ [EXPECTED RESULTS]                                     │
│ Выходные файлы:                ← produced_artifacts    │
│ - questions.md                   (scope=run)           │
│ Ожидаемые файлы для создания:  ← expected_mutations +  │
│ - src/Foo.java (required)        produced_artifacts    │
│                                  (scope=project)       │
│                                                        │
│ [STRUCTURED OUTPUT]  — всегда перед footer             │
│ Сохрани итог шага в JSON:      ← structured_output    │
│ { step_id, attempt, status, actions,                   │
│   route (для dynamic routing), rework_instruction }    │
│                                                        │
│ [FOOTER]  — всегда                                     │
│ Используй правила репозитория и навыки.                │
└────────────────────────────────────────────────────────┘
```

**Алгоритм сборки:**

```
AiNodeExecutor.execute()
  │
  ├─ 1. resolveExecutionContext(run, node)
  │       artifact_ref, scope=project → файл из workspace root
  │       artifact_ref, scope=run     → файл из последнего SUCCEEDED attempt node_id
  │       transfer_mode=by_ref   → путь в промпт
  │       transfer_mode=by_value → inline content в промпт (лимит 64KB)
  │
  ├─ 2. RunWorkspaceBootstrap.ensureWorkspacePrepared()
  │       a. bootstrap rules → пишет AGENTS.md / CLAUDE.md / QWEN.md / GIGACODE.md в run root
  │          audit: bootstrap_rules_materialized
  │       b. agent settings json → пишет .<agent>/settings.json или opencode.json для OpenCode (если включено)
  │          audit: agent_settings_json_materialized
  │
  ├─ 3. CodingAgentStrategy.materializeWorkspace()
  │       a. skill_refs ноды → читает SkillVersion.content → пишет .<agent>/skills/<canonical_name>/*
  │          audit: skills_materialized
  │       b. subagent_refs ноды → пишет .<agent>/agents/* или эквивалентную директорию провайдера
  │          audit: subagents_materialized
  │       c. AgentPromptBuilder.build(AgentInput) → итоговый промпт
  │       Реализации: ClaudeCodingAgentStrategy / QwenCodingAgentStrategy /
  │                   GigacodeCodingAgentStrategy / CodexCodingAgentStrategy /
  │                   OpenCodeCodingAgentStrategy
  │
  ├─ 4. DefaultProcessExecutionAdapter.execute(["qwen", ...], workDir)
  │       stdout/stderr → .hgsdlc/nodes/<nodeId>/attempt-<n>/agent.*.log
  │
  └─ 5. validateNodeOutputs()
          required produced_artifacts → проверить наличие
          required expected_mutations → проверить checksum изменился
          → ArtifactVersionEntity в БД
          audit: artifact_recorded
```

**Что меняет промпт глобально:** `backend/src/main/resources/runtime/prompt-texts.ru.yaml` — заголовки секций, footer, шаблоны для inputs/expected_results. Изменение этого файла влияет на все AI-ноды без правки flow YAML.

### Checkpoint и git-флоу

**Полный git-путь run:**

```
[Создание Run]
  └─ git checkout <work_branch>

  ├─ git add -A
  ├─ git commit -m "checkpoint: before <nodeId> attempt-<n>"
  │     → NodeExecutionEntity.checkpointCommitSha = "abc123"
  └─ запуск агента → агент меняет файлы

[Human Approval Gate]
  ├─ GitReviewService: git diff <checkpointSha>..HEAD
  └─ payload с diff → HumanGate.jsx (оператор видит изменения)

[Approve]
  └─ workspace не меняется

[Rework, keepChanges=false]
  ├─ git reset --hard <checkpointCommitSha>
  └─ git clean -fd     → workspace чистый, агент запустится заново

[Rework, keepChanges=true]
  └─ workspace не меняется, агент продолжит поверх

[Terminal → Publish LOCAL]
  ├─ git add -A
  └─ git commit -m "hgsdlc: complete run <runId>"

[Terminal → Publish PR]
  ├─ git add -A
  ├─ git commit -m "hgsdlc: complete run <runId>"
  ├─ git push origin <work_branch>
  └─ create PR: work_branch → target_branch
```

**Ошибки при rework (discard):**

| Код | Причина |
|-----|---------|
| `REWORK_RESET_FAILED` | SHA не найден в git-истории |

### Rework — как инструкция попадает в промпт

```
POST /gates/{gateId}/rework
  body: { instruction: "Кнопка должна быть красной", keepChanges: false }
  │
  ├─ если target == start_node_id:
  │       run.featureRequest += "\n---\n" + instruction
  │       → попадает в секцию Task
  │
  └─ иначе:
          run.pendingReworkInstruction = instruction
          → попадает в секцию Clarification (отдельно от Task)

  → run.status = RUNNING
  → run.currentNodeId = on_rework.transition
  → tick()
```

Разделение Task / Clarification позволяет агенту понять: что была **изначальная задача**, а что **уточнение после ревью**.

---

## 8. Каталог — техническая реализация

### Publication pipeline

```
[Operator сохраняет с status=published]
  └─ PublicationRequest(status=PENDING_APPROVAL)

[Admin делает approve через /api/publications/.../approve]
  └─ при достижении required_approvals → PublicationJob запускается

PublicationService.dispatchPublish():
  1. git clone <catalog-repo-url>
  2. Сформировать путь:
       flows/<id>/<version>/FLOW.yaml
       skills/<id>/<version>/SKILL.md
       subagents/<id>/<version>/<provider-file>
  3. Записать YAML или Markdown
  4. git add + git commit
  5. git push origin <publication-branch>
  6. Создать Pull Request (GitHub/GitLab API)
  7. PublicationJob → status=COMPLETED, PR URL сохранён
```

Структура catalog-repo после публикации:
```
catalog-repo/
├── flows/
│   └── restore-architecture-flow/
│       └── 1.0/
│           ├── FLOW.yaml
│           └── metadata.yaml
├── skills/
│   └── restore-c4-architecture/
│       └── 1.0/
│           └── SKILL.md
└── subagents/
    └── reviewer/
        └── 1.0/
            └── reviewer.toml
```

### Workspace artifact paths

```
<workspace_root>/<project_id>/              ← project root
├── AGENTS.md                               ← runtime bootstrap rules для Codex/OpenCode
├── .codex/
│   ├── skills/
│   │   └── restore-c4-architecture@1.0/
│   │       └── SKILL.md
│   └── agents/
│       └── reviewer.toml
├── opencode.json                           ← OpenCode project config, если включён settings JSON
├── .opencode/
│   ├── skills/
│   │   └── restore-c4-architecture@1.0/
│   │       └── SKILL.md
│   └── agents/
│       └── reviewer.md
├── .hgsdlc/
│   └── nodes/
│       └── <nodeId>/
│           └── attempt-<n>/                ← scope=run артефакты
│               ├── questions.md
│               ├── agent.stdout.log
│               └── agent.stderr.log
└── <project source code>                   ← scope=project артефакты
```

---

## 9. Ключевые классы

### Движок воркфлоу

```mermaid
classDiagram
    class RunEntity {
        +UUID id
        +UUID projectId
        +String flowCanonicalName
        +String flowSnapshotJson
        +RunStatus status
        +String currentNodeId
        +String featureRequest
        +String pendingReworkInstruction
        +String workBranch
        +RunPublishMode publishMode
        +long resourceVersion
    }

    class NodeExecutionEntity {
        +UUID id
        +UUID runId
        +String nodeId
        +String nodeKind
        +int attemptNo
        +NodeExecutionStatus status
        +boolean checkpointEnabled
        +String checkpointCommitSha
        +String stepSummaryJson
        +long resourceVersion
    }

    class GateInstanceEntity {
        +UUID id
        +UUID runId
        +UUID nodeExecutionId
        +GateKind gateKind
        +GateStatus status
        +String payloadJson
        +long resourceVersion
    }

    class AuditEventEntity {
        +UUID id
        +UUID runId
        +String eventType
        +long sequenceNo
        +String payload
        +Instant occurredAt
    }

    class RunLifecycleService {
        +createRun(CreateRunCommand) RunEntity
        +startRun(UUID runId)
        +cancelRun(UUID runId)
        +recoverStuckRuns()
    }

    class RunStepService {
        +tick(UUID runId)
        -resolveCurrentNode(RunEntity, FlowModel) NodeModel
        -advanceToNextNode(RunEntity, String nextNodeId)
    }

    class NodeExecutionRouter {
        +route(String nodeKind) NodeExecutor
    }

    class NodeExecutor {
        <<interface>>
        +execute(RunEntity, NodeModel, NodeExecutionEntity) NodeTransition
    }

    class AiNodeExecutor {
        +execute(RunEntity, NodeModel, NodeExecutionEntity) NodeTransition
        -resolveExecutionContext()
        -validateNodeOutputs()
    }

    class CodingAgentStrategy {
        <<interface>>
        +codingAgent() String
        +materializeWorkspace(MaterializationRequest) AgentInvocationContext
    }

    class ClaudeCodingAgentStrategy {
        +materializeWorkspace(MaterializationRequest) AgentInvocationContext
    }
    class QwenCodingAgentStrategy {
        +materializeWorkspace(MaterializationRequest) AgentInvocationContext
    }
    class GigacodeCodingAgentStrategy {
        +materializeWorkspace(MaterializationRequest) AgentInvocationContext
    }
    class CodexCodingAgentStrategy {
        +materializeWorkspace(MaterializationRequest) AgentInvocationContext
    }
    class OpenCodeCodingAgentStrategy {
        +materializeWorkspace(MaterializationRequest) AgentInvocationContext
    }

    RunEntity "1" --> "*" NodeExecutionEntity : runId
    RunEntity "1" --> "*" GateInstanceEntity : runId
    RunEntity "1" --> "*" AuditEventEntity : runId
    RunStepService --> NodeExecutionRouter
    NodeExecutionRouter --> NodeExecutor
    AiNodeExecutor ..|> NodeExecutor
    AiNodeExecutor --> CodingAgentStrategy
    ClaudeCodingAgentStrategy ..|> CodingAgentStrategy
    QwenCodingAgentStrategy ..|> CodingAgentStrategy
    GigacodeCodingAgentStrategy ..|> CodingAgentStrategy
    CodexCodingAgentStrategy ..|> CodingAgentStrategy
    OpenCodeCodingAgentStrategy ..|> CodingAgentStrategy
    RunLifecycleService --> RunEntity
```

### Управление транзакциями и идемпотентностью

```mermaid
classDiagram
    class RuntimeStepTxService {
        +markNodeExecutionStarted(runId, nodeId, attemptNo) NodeExecutionEntity
        +markNodeExecutionSucceeded(executionId, summary)
        +markNodeExecutionFailed(executionId, errorCode, message)
        +recordArtifact(runId, executionId, path, scope, kind, hash)
        +recordAuditEvent(runId, eventType, payload)
    }
    note for RuntimeStepTxService "@Transactional(REQUIRES_NEW)\nКаждый audit-event фиксируется\nнезависимо от основной Tx"

    class IdempotencyService {
        +executeIdempotent(key, requestHash, supplier) Response
        +isAlreadyProcessed(key) boolean
    }
    note for IdempotencyService "Защищает: flows.save, skills.save\nsubagents.save, project-rules.save, runs.create\nHeader: Idempotency-Key: UUID"

    class RunEntity {
        +long resourceVersion
    }
    note for RunEntity "@Version — optimistic locking\nПредотвращает гонки при\nпараллельных gate-решениях"
```

### Взаимодействие с Git и файлами

```mermaid
classDiagram
    class WorkspacePort {
        <<interface>>
        +Path resolveProjectRoot(String workspaceRoot, UUID projectId)
        +Path resolveNodeExecutionRoot(Path projectRoot, String nodeId, int attemptNo)
        +void writeFile(Path path, String content)
        +String readFile(Path path)
        +boolean fileExists(Path path)
        +String computeChecksum(Path path)
    }

    class ProcessExecutionPort {
        <<interface>>
        +CommandResult execute(List~String~ command, Path workDir, Map~String,String~ env)
    }

    class GitReviewService {
        +GateChangesResult getChanges(RunEntity run)
        +GateDiffResult getDiff(UUID runId, String filePath)
        -String runGitCommand(Path workDir, String... args)
    }

    class RunPublishService {
        +void dispatchPublish(UUID runId)
        +void retryPublish(UUID runId)
        -String createFinalCommit(Path workDir)
        -void pushBranch(Path workDir, String branch)
        -String createPullRequest(RunEntity run, String commitSha)
    }

    class CodingAgentStrategyImpl {
        +AgentInvocationContext materializeWorkspace(MaterializationRequest)
        note: Claude / Qwen / Gigacode / Codex / OpenCode реализации
    }

    CodingAgentStrategyImpl --> WorkspacePort : пишет runtime skills/subagents в .<agent>/
    CodingAgentStrategyImpl --> ProcessExecutionPort : запускает agent subprocess
    GitReviewService --> ProcessExecutionPort : git diff, git status
    RunPublishService --> ProcessExecutionPort : git add, commit, push
    RunPublishService --> WorkspacePort : resolve paths
```

---

## 10. Дополнительные модули

### Webhooks

Двунаправленная HTTP-интеграция платформы с внешними системами.

**OutboundHook** — платформа отправляет HTTP-запрос на внешний URL при событиях run: `RUN_STARTED`, `RUN_COMPLETED`, `RUN_FAILED`, `GATE_WAITING`, `GATE_DECIDED`, `WAITING_PUBLISH` и др. Оператор выбирает хуки при запуске run; каждый вызов пишется в `OutboundHookRecord` (аудит).

**InboundHook** — платформа открывает именованный HTTP-endpoint, который внешняя система вызывает для разблокировки ожидающей ноды или передачи результата.

Конфигурируется в Settings (роль Admin). Домен: `domain/webhook/`, сервис: `application/webhook/`.

### API Keys

Долгоживущие machine-токены для доступа внешних систем (CI-пайплайны, скрипты).

- Токен показывается один раз при создании, хранится только bcrypt-хэш
- `key_prefix` (первые 16 hex-символов) — в открытом виде для быстрого lookup
- Опциональная привязка к списку проектов (`allowed_project_ids`)
- Ежедневный cleanup job удаляет истёкшие ключи

Управление: роль Admin. Домен: `domain/settings/` (или отдельный пакет), REST: `adapters/rest/`.

### Runtime Variables в инструкциях нод

Шаблонизация поля `instruction` у AI-нод через FreeMarker.

Доступны три пространства имён:
- `run.*` — данные run (featureRequest и др.)
- `step[nodeId].*` — поля из `step-summary.json` завершённых нод
- `env.*` — runtime-переменные окружения

Рендеринг выполняет `InstructionTemplateRenderer` перед каждым запуском AI-ноды.

### Run Schedule

Автоматический запуск runs по cron-расписанию.

- Расписание задаётся cron-выражением с timezone
- Стратегии при пересечении (overlap): `SKIP` / `QUEUE_ONE` / `START_ANYWAY`
- Dispatcher (`RunScheduleDispatchJob`) периодически опрашивает расписания и создаёт runs
- Ручной запуск вне расписания доступен через UI

### Benchmark

Инструмент A/B-сравнения запусков агентов для оценки качества flow/skill/агента.

**BenchmarkCase** — задача: инструкция + проект + два артефакта для сравнения (A и B).

**BenchmarkRun** — запускает flow два раза с разными конфигурациями. После завершения:
- вычисляет `diff_of_diffs` — разницу между git-diff A и git-diff B
- AI-судья выставляет автоматическую оценку (`judgeResult`)
- Оператор выставляет `humanVerdict`: `A_BETTER` / `B_BETTER` / `TIE` с комментарием

UI: страницы `Benchmark.jsx` и `BenchmarkLab.jsx`.

---

## Быстрый старт

```bash
# Backend
cd backend && ./gradlew bootRun

# Frontend
cd frontend && npm install && npm run dev
# → http://localhost:5173   (admin / admin)
```

### Ключевые файлы для изучения

| Что изучить | Файл |
|-------------|------|
| Lifecycle Run | [RunLifecycleService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java) |
| Tick-loop | [RunStepService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java) |
| Сборка промпта | [AgentPromptBuilder.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java) |
| Стратегия агента (пример) | [ClaudeCodingAgentStrategy.java](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategy.java) |
| Исполнители нод | [adapters/plugin/executor/](../../backend/src/main/java/ru/hgd/sdlc/adapters/plugin/executor/) |
| Gate decisions | [GateDecisionService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java) |
| Publish pipeline | [RunPublishService.java](../../backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java) |
| Реальный flow | [restore-architecture-flow/FLOW.yaml](../aidlc/flows/restore-architecture-flow/1.0/FLOW.yaml) |
