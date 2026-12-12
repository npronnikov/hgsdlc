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

**Run** — один запуск flow на конкретном проекте и выбранном наборе его репозиториев. Имеет статус, текущую ноду, историю выполнения, артефакты, snapshot MCP-конфигурации и repository-aware состояние публикации.

**Node (нода)** — один шаг в flow. Бывает пяти типов: `ai`, `human_approval`, `human_input`, `command`, `terminal`.

**Gate** — точка остановки в run, ожидающая действия человека. Создаётся нодами типа `human_approval` и `human_input`. Пока gate открыт — run не движется.

**Artifact (артефакт)** — файл, созданный или изменённый в ходе выполнения ноды. Бывает `scope=project` (файл в рабочей директории проекта) или `scope=run` (временный файл конкретного запуска).

**Checkpoint** — скрытый git-коммит/ref, автоматически создаваемый перед AI- и command-нодой в каждом выбранном репозитории. Позволяет откатить workspace к состоянию до попытки ноды.

**Catalog** — версионированное хранилище flow, skill и subagent. Глобальные публикации доставляются в catalog Git repository; team-scoped версии публикуются непосредственно в БД. Опубликованные версии иммутабельны.

**Project** — team-scoped контейнер разработки. Проект содержит один или несколько Git-репозиториев, project rules, настройки публикации и историю runs.

**Project Repository** — Git-репозиторий проекта с уникальным `alias`, URL и default branch. Alias используется в flow и при запуске, чтобы однозначно адресовать файлы и ветки.

**Run Repository** — snapshot выбранного Project Repository для конкретного run: alias, URL, target/work branch, base SHA и отдельные состояния commit/push/PR.

**SCM Provider** — управляемая конфигурация интеграции с GitHub, Bitbucket/Bitbucket Cloud, Gitea-совместимым GitVerse или Source Control: API base URL, пользователь и credentials. Проекты и каталог ссылаются на provider, а runtime использует его для push и pull request.

**MCP Server** — глобальная или проектная конфигурация Model Context Protocol server. Проектная запись имеет приоритет над одноимённой глобальной, даже если выключена. AI-нода подключает сервер через `mcp_refs`; runtime делает snapshot конфигурации и materialize provider-specific настройки в workspace.

**ACP Process / ACP Session** — ACP server process выбранного coding agent и логическая сессия внутри него. Process может обслуживать run между нодами и gate chat, а session создаётся через `newSession` или восстанавливается через `loadSession`.

### Как понятия связаны между собой

```
Catalog (versioned)
├── Flow@1.0  ─── node refs ──→ Skill@1.0 / Subagent@1.0 / MCP Server
├── global scope ── SCM Provider / PR ─→ catalog Git repository
└── team scope ────────────────────────→ database

Project (team-scoped)
├── Project Rules ── materialize ─→ AGENTS.md / CLAUDE.md / QWEN.md / GIGACODE.md
├── Repository alias=api ─────────→ git repository A
├── Repository alias=web ─────────→ git repository B
└── Run ── исполняет ─────────────→ Flow@1.0 (snapshot)
      ├── Run Repository api ─────→ target/work branch + publish state
      ├── Run Repository web ─────→ target/work branch + publish state
      ├── Node: ai ───────────────→ rules + skill_refs + subagent_refs + mcp_refs + ACP
      ├── Node: human_approval ───→ Gate Workbench: chat / review / takeover / approve / rework
      ├── Node: human_input ──────→ Gate Workbench: ввод и редактирование артефактов
      ├── Node: command ──────────→ shell/command_spec + checkpoint + Artifact
      └── Node: terminal ─────────→ commit / push / PR по каждому Run Repository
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
- mcp_refs             — какие MCP servers подключить к этой ноде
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

Пример фрагмента ноды (целевая нода `review` должна существовать в полном flow):

```yaml
- id: ai-clarifying-questions
  title: Генерация уточняющих вопросов
  type: ai
  routing_type: static
  model: GLM-5.2
  execution_context: []
  instruction: |
    Сформулируй уточняющие вопросы по запросу:
    ${run.feature_request}
  on_success:
    transition: review
```

Как это работает технически:
- при создании run backend открывает отдельную краткоживущую ACP-сессию и получает от coding agent упорядоченный список доступных моделей;
- первая доступная модель становится моделью run по умолчанию, если клиент не передал `run_model`;
- эта модель записывается во все AI-ноды без `model`; недоступные явно заданные `node.model` также заменяются ею в неизменяемом `flow_snapshot_json` конкретного run;
- Run Launch показывает список моделей и явно просит подтвердить найденные замены; scheduled, API и product launches считают замену подтверждённой неинтерактивно;
- выбранная модель, список defaulted nodes и замены сохраняются в `runs.model_resolution_json` и показываются в Run Console;
- runtime создаёт или восстанавливает ACP session через `newSession` / `loadSession`;
- если `node.model` задан, `AcpRuntimeAdapter` вызывает `setModel(sessionId, model)`;
- в `NodeExecutionEntity` сохраняются `requested_model` и `effective_model`; причина выбора/отката модели записывается в audit payload;
- executor получает уже разрешённую доступную модель из snapshot; legacy-run без `model_resolution_json` продолжает поддерживаться.

Launch-команда в `Settings -> Runtime` запускает **ACP server**, например `qwen --acp`, `opencode acp` или `npx -y @agentclientprotocol/codex-acp`. Model выбирается внутри ACP session, а не через placeholder launch-команды.

#### MCP servers для AI-ноды

`mcp_refs` содержит canonical names MCP servers из настроек проекта или глобальных `Settings -> MCP Servers`. Сервер проекта перекрывает одноимённый глобальный; если проектной записи нет, используется глобальная. Выключенная проектная запись блокирует fallback.

```yaml
- id: ai-use-team-tools
  title: Использование командных инструментов
  type: ai
  routing_type: static
  execution_context: []
  mcp_refs:
    - team-tools
  on_success:
    transition: review
```

До запуска `POST /api/runs/mcp-preflight` проверяет ссылки в контексте проекта и Flow; проблемы блокируют запуск в UI. При создании run runtime делает snapshot только реально используемых MCP definitions. Перед AI turn `McpWorkspaceMaterializer` разрешает secrets/environment bindings, формирует provider-specific config и дополнительные CLI arguments/environment. Неполная конфигурация попадает в run response как MCP warnings; secret values через REST обратно не выдаются.

**`human_approval`** — точка ревью. Останавливает run, оператор видит git-diff, артефакты, лог. Решает: принять или отправить на доработку.

```
Что задаётся:
- execution_context — обязательный массив контекста (может быть пустым)
- on_approve → нода при одобрении
- on_rework  → нода для повторного выполнения (через `transition`)
```

**`human_input`** — точка ввода данных оператором. Агент создаёт файл (например, список вопросов), оператор его редактирует и отправляет.

```
Что задаётся:
- instruction — инструкция оператору
- execution_context с modifiable=true — какие файлы оператор может редактировать
- on_submit → нода после отправки
- on_rework → нода, которая пересоздаёт или уточняет входные данные
```

Для `human_input` контекст не может быть пустым: это `artifact_ref` со `scope=run`, `node_id`, `required` и `modifiable`. Источник должен быть непосредственной предыдущей `ai`/`command`-нодой и объявлять тот же run-артефакт в `produced_artifacts`; хотя бы один артефакт должен иметь `modifiable=true`. `produced_artifacts` самой `human_input`-ноды зеркалит набор редактируемых артефактов.

**`command`** — выполнение детерминированной команды в рабочей директории. Например, запуск тестов, линтера или генератора.

```
Что задаётся:
- instruction         — команда fallback-режима (`bash -lc`)
- command_engine      — имя command engine
- command_spec        — структурированная команда (`shell` + `args`)
- success_exit_codes  — допустимые exit codes, по умолчанию `[0]`
- idempotent          — декларация идемпотентности ноды
- execution_context / produced_artifacts / expected_mutations
- on_success и dynamic `on_*` handlers

При ошибке command runtime выполняет implicit failure transition в `failure_node_id`. Command-нода, как и AI-нода, получает pre-attempt checkpoint.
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
- `by_value` — содержимое встраивается в промпт в пределах `runtime.max-inline-artifact-tokens` (по умолчанию 16384 приблизительных токена); при превышении runtime использует `by_ref`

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

### Multirepository flow и пути `alias:path`

Flow с `multirepository: true` может работать с несколькими репозиториями проекта. Для всех `scope=project` entries путь обязан начинаться с repository alias и двоеточия:

Фрагмент multirepository-настроек и AI-ноды:

```yaml
coding_agent: qwen
multirepository: true

nodes:
  - id: update-contract
    title: Обновление API-контракта
    type: ai
    routing_type: static
    execution_context:
      - type: artifact_ref
        scope: project
        path: api:openapi.yaml
        required: true
        transfer_mode: by_ref
    produced_artifacts:
      - scope: project
        path: web:src/generated/api.ts
        required: true
    on_success:
      transition: review
```

Правила:
- `api` и `web` — logical aliases flow, а не обязательно aliases проекта;
- при запуске `repository_alias_mapping` сопоставляет logical aliases flow с Project Repositories;
- `repository_aliases` фиксирует набор выбранных repositories;
- `flow_repository_alias` задаёт repository, который является основным рабочим root для flow;
- `repository_branch_overrides` переопределяет target branch отдельных repositories;
- для single-repository flow префикс `alias:` запрещён;
- checkpoints, changes, diff, takeover и publish группируются по фактическому repository alias.

### Пример минимального flow

```yaml
id: implement-and-review
version: "1.0"
canonical_name: implement-and-review@1.0
title: Реализация с ревью
status: published
coding_agent: qwen
start_node_id: implement
failure_node_id: done
fail_on_missing_declared_output: true
fail_on_missing_expected_mutation: false

nodes:

  - id: implement
    title: Реализация
    type: ai
    routing_type: static
    instruction: |
      Реализуй функцию согласно запросу:
      ${run.feature_request}
    execution_context: []
    produced_artifacts:
      - path: src/Foo.java
        scope: project
        required: true           # ошибка если файл не создан
    on_success:
      transition: review

  - id: review
    title: Ревью результата
    type: human_approval
    execution_context: []
    on_approve:
      transition: done
    on_rework:
      transition: implement       # повторить ноду implement

  - id: done
    title: Завершение
    type: terminal
    execution_context: []

```

Пустые `execution_context` здесь намеренны: схемы требуют само поле у `ai`, `human_approval` и `terminal`, но разрешают пустой массив. Тип `user_request` валидатор не поддерживает; запрос передаётся через FreeMarker-переменную в `instruction`. Одна terminal-нода используется для success и implicit failure: runtime определяет итоговый `COMPLETED`/`FAILED` по последнему transition audit event.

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
    APPROVED --> PUBLISHING : Publication job стартовал
    PUBLISHING --> PUBLISHED : PR merged\nили merge ждать не требуется
    PUBLISHING --> FAILED : push / PR / polling завершился ошибкой
    FAILED --> APPROVED : Retry publication
    PUBLISHED --> [*] : Иммутабелен, доступен в каталоге
```

Создание PR ещё не означает публикацию. Если SCM provider вернул `awaitingMerge=true`, request и версия остаются в `PUBLISHING`; `PublicationPrPollService` переводит их в `PUBLISHED` только после merge. Закрытый без merge PR или ошибка polling переводят публикацию в `FAILED`, после чего оператор может повторить её.

### Project Rules — bootstrap правил проекта

Project Rules — это Markdown bootstrap template проекта. Runtime создаёт root rules file выбранного coding agent (`AGENTS.md`, `CLAUDE.md`, `QWEN.md` или `GIGACODE.md`; OpenCode и Codex оба используют `AGENTS.md`), добавляет пользовательский template и системную секцию со ссылками на rule-файлы выбранных репозиториев. Template задаёт **общие ограничения и соглашения**: архитектурные паттерны, требования к безопасности, стиль кода, обязательные команды проверки.

**Данные Project Rules:**

| Поле | Обязательно | Описание |
|------|:-----------:|----------|
| `rules_bootstrap_markdown` | Нет | Редактируемый bootstrap template проекта |
| selected repositories run | Да | Определяют системную repository rules section |
| coding agent run | Да | Определяет root rules file: `AGENTS.md`, `CLAUDE.md`, `QWEN.md` или `GIGACODE.md` |

Как связывается с runtime: не через Flow YAML, а через секцию Rules на `/projects/:projectId/settings` (старый маршрут `/projects/:projectId/rules` перенаправляет туда). Пользователь редактирует только bootstrap template. Runtime всегда добавляет неизменяемую секцию repository rules, которая перечисляет `AGENTS.md` (Codex/OpenCode), `CLAUDE.md`, `QWEN.md` и `GIGACODE.md` внутри выбранных репозиториев конкретного run.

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

Редактор может загрузить provider-specific starter через `GET /api/skill-templates/{provider}`: endpoint возвращает шаблон и краткое описание frontmatter, но сохранённая версия Skill всё равно проходит обычный catalog lifecycle.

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

Справочная сводка полей flow YAML. Это намеренно неполный фрагмент: переходы `prev-step`, `next-step` и `failed-terminal` должны быть объявлены в полном flow.

```yaml
# ── ЗАГОЛОВОК ────────────────────────────────────────────────────
id: my-flow                      # Уникальный slug (без пробелов)
version: "1.0"                   # Semver
canonical_name: my-flow@1.0     # <id>@<version> — ключ для запуска
title: Моё описание
description: |
  Что делает этот flow.
status: published                # draft | published
coding_agent: qwen               # qwen | claude | gigacode | codex | opencode
multirepository: false           # true → project paths обязаны быть alias:path
response_schema: {}              # Опциональная JSON Schema результата flow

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
    routing_type: dynamic        # ai: static | dynamic

    execution_context:
      - type: artifact_ref       # Файл из workspace или другой ноды
        scope: project           # project (repository root) | run (output другой ноды)
        path: docs/spec.md
        # node_id: prev-step     # Добавить для scope=run: откуда брать артефакт
        required: false
        transfer_mode: by_ref    # by_ref (путь) | by_value (inline; при превышении лимита — by_ref)

    instruction: |               # ai/command; обязателен также для human_input
      Реализуй функцию...

    skill_refs:                  # Только для ai
      - write-unit-tests@1.0

    subagent_refs:               # Только для ai
      - reviewer@1.0

    mcp_refs:                    # Только для ai; canonical names проектных/глобальных MCP
      - team-tools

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

    # Пример дополнительного handler для routing_type=dynamic:
    on_rework:
      transition: first-step
      max_loop_count: 3
      keep_changes: true
      session_policy: resume_previous_session
```

Дополнительные поля по типам нод:

| Тип | Поля |
|-----|------|
| `ai` | `model`, `skill_refs`, `subagent_refs`, `mcp_refs`, `retry_policy`, `response_schema` |
| `command` | `command_engine`, `command_spec`, `success_exit_codes`, `idempotent`, `retry_policy`, `response_schema` |
| `human_input` | обязательные `instruction`, `execution_context`, `on_submit`, `on_rework`; также `input_artifact`, `output_artifact`, `allowed_roles`, `completion_policy`, `response_schema` |
| `human_approval` | обязательные `execution_context`, `on_approve`, `on_rework`; также `instruction`, `review_artifacts`, `allowed_roles`, `allowed_actions`, `response_schema` |
| `terminal` | `response_schema`; transitions запрещены |

`command_spec` позволяет не собирать shell string вручную:

```yaml
command_engine: shell
command_spec:
  shell: bash
  args: [-lc, "./gradlew test"]
success_exit_codes: [0]
idempotent: true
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
  title: Одобрение плана
  type: human_approval
  execution_context: []
  allowed_roles:
    - PRODUCT_OWNER
  on_approve:
    transition: implement
  on_rework:
    transition: prepare-plan
```

Если `allowed_roles` не указан, gate по умолчанию доступен роли `TEAM_MEMBER`. `ADMIN` и `FLOW_CONFIGURATOR` считаются platform operators и могут отвечать на gate независимо от `allowed_roles`.

### Каналы запуска Run

| Канал | Кто использует | Особенности |
|-------|----------------|-------------|
| **Product Pipeline / Idea to Dev** | `ADMIN`, `FLOW_CONFIGURATOR`, `PRODUCT_OWNER` | Product-oriented UI: проект, flow, repositories и запрос без доступа к operator console |
| **Run Launch / Run Console** | `ADMIN`, `FLOW_CONFIGURATOR`, `TEAM_MEMBER` | Полный operator UI: session/gate/publish modes, branches, env, hooks, debug |
| **External API** | API key | `POST /api/external/v1/runs/launch`, project allow-list и обязательный `Idempotency-Key` |
| **Schedule** | Platform operator или `TEAM_MEMBER` своей команды | Cron + timezone, overlap strategy и snapshot repository selection/mapping/branch overrides |

При любом способе создаётся один и тот же `RunEntity`. `launch_source` различает product UI и operator-style launch (`product_ui` / `run_console`; schedule и external API используют второй путь). Multirepository-параметры нормализуются до списка `RunRepositoryEntity`, поэтому дальнейший runtime не зависит от инициатора.

### Сквозной пример: «Добавь фичу с вопросами, требованиями и ревью»

Допустим, есть flow из 7 нод. Вот что видит и делает оператор на каждом шаге:

**Шаг 1. Запуск Run**

Оператор открывает **RunLaunch** — выбирает проект, flow, repository aliases и branch overrides, вводит feature request:
```
Добавь кнопку "Экспорт" в таблицу пользователей.
Кнопка должна скачивать CSV.
```
Нажимает «Запустить». Система создаёт Run и сразу начинает выполнение.

**Шаг 2. AI-нода: агент задаёт вопросы**

Агент анализирует запрос и создаёт файл `questions.md`. Run останавливается на gate `human_input`.

**Шаг 3. Gate: оператор отвечает на вопросы**

Оператор открывает **GatesInbox** → видит открытый gate → открывает **HumanGate / Gate Workbench**. Перед ним файл `questions.md` для редактирования:

```markdown
1. Нужна ли пагинация в CSV или весь список?
2. Какие колонки включать?
3. Нужна ли авторизация для скачивания?
```

Оператор заполняет ответы, нажимает «Отправить».

**Шаг 4–5. AI-ноды: требования и план**

Агент последовательно создаёт `requirements.md` и `plan.md`. Каждый файл виден в RunConsole по мере готовности.

**Шаг 6. Gate: оператор одобряет план**

Оператор видит план реализации. Если план нужно скорректировать — нажимает «Rework» и пишет инструкцию: _«Добавь в план шаг с unit-тестами для сервиса экспорта»_. Run возвращается к ноде плана; агент получает уточнение в промпте, если `instruction` целевой ноды явно использует `${step["<gate-id>"].rework_instruction}`.

**Шаг 7. AI-нода: реализация**

Агент реализует фичу. Перед этим автоматически создаётся **checkpoint** (git commit). Агент пишет код, тесты, меняет файлы.

**Шаг 8. Gate: ревью кода**

Оператор видит **полный git-diff** от checkpoint до текущего состояния:
- Группы изменений по repository alias
- Список изменённых файлов
- Построчный diff по каждому файлу

Если код устраивает — **Approve**. Если нет — **Rework (discard)**: workspace откатится к checkpoint, агент перезапустится с уточнением.

В Gate Workbench дополнительно доступны:
- **Ask Agent** — вопрос в ACP session последней AI-ноды; ответ может приходить NDJSON stream;
- выбор модели из списка, сообщённого ACP server;
- **Human Takeover (local)** — редактирование файлов во встроенном browser code editor;
- **Human Takeover (IDE)** — работа во внешней ветке с последующим `takeover/continue`;
- повторный repository-aware diff перед возвратом управления runtime.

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

    System_Ext(agent, "ACP Coding Agent", "ACP server выбранного coding agent\n(Claude Code / Qwen / Gigacode / Codex / OpenCode)")
    System_Ext(gitWorkspace, "Git Repositories", "Один или несколько Git-репозиториев проекта.\nОтдельные workspace, branches и publish state.")
    System_Ext(mcp, "MCP Servers", "Инструменты и данные, подключаемые\nк конкретным AI-нодам.")
    System_Ext(catalogRepo, "catalog-repo", "Git-каталог с опубликованными\nYAML-артефактами (flow/skill/subagent)")
    System_Ext(github, "Git hosting / SCM", "Хостинг PR для публикаций\nи финальных merge")

    Rel(operator, hgsdlc, "Web UI: runs, gates, артефакты")
    Rel(admin, hgsdlc, "Web UI: публикации, настройки")
    Rel(hgsdlc, agent, "ACP: process/session/model/prompt/cancel")
    Rel(hgsdlc, mcp, "Materialize config, env и CLI args")
    Rel(hgsdlc, gitWorkspace, "checkout, checkpoints, review, push по repository alias")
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
    Container(workspace, "Run Workspace", "Файловая система", "Run root с несколькими repository workspaces,\nnode outputs и provider config.")
    Container(catalogGit, "catalog-repo", "Git + YAML", "Иммутабельный каталог flow/skill/subagent")
    Container(agent, "ACP Coding Agent", "ACP server process", "AI coding agent. Поддерживает sessions, model selection, streaming и cancellation;\nчитает rules, skills, subagents и MCP config из workspace.")
    Container(mcp, "MCP Servers", "stdio / HTTP", "Node-scoped tools с secret/environment bindings.")
    Container(scm, "SCM Provider API", "GitHub / Bitbucket / Source Control", "Pull requests, PR state polling и repository credentials.")

    Rel(user, frontend, "HTTPS, браузер")
    Rel(frontend, backend, "REST /api/*, Bearer token")
    Rel(backend, db, "JPA / JDBC (Hibernate + Liquibase)")
    Rel(backend, workspace, "WorkspacePort → DefaultWorkspaceAdapter (NIO)")
    Rel(backend, agent, "AcpRuntimePort → ACP process/session/prompt")
    Rel(agent, mcp, "Provider-specific MCP config")
    Rel(backend, scm, "SCM provider credentials, create/fetch PR")
    Rel(backend, catalogGit, "git clone / commit / push")
```

### Уровень 3 — Component: Runtime

```mermaid
graph TB
    subgraph api["API Layer"]
        RC["RuntimeController\n30+ endpoints"]
    end

    subgraph ports["Application input ports"]
        ECU["ExecutionCommandUseCase"]
        EQU["ExecutionQueryUseCase"]
    end

    subgraph facade["Application facades"]
        RCS["RuntimeCommandService"]
        RQS["RuntimeQueryService"]
    end

    subgraph lifecycle["Lifecycle"]
        RLS["RunLifecycleService\ncreate / start / resume / cancel / recover"]
        RSS["RunStepService\nprocessRunStep()"]
    end

    subgraph engine["Execution Engine — bounded loop"]
        NER["NodeExecutionRouter\ndispatch by node_kind"]
        NEP["NodeExecutorPort"]
        EXE["AI / Command / Human gates / Terminal executors"]
        AIES["AiNodeExecutionService"]
        CNES["CommandNodeExecutionService"]
        RGOS["RunGateOrchestrationService"]
    end

    subgraph agent["ACP Agent Runtime"]
        CAP["CodingAgentPort\nabstract provider conventions"]
        QAS["Claude / Qwen / Gigacode /\nCodex / OpenCode strategies"]
        ACP["AcpRuntimePort / AcpRuntimeAdapter\nsession + model + prompt"]
        APM["AcpProcessManager\nlifecycle + capacity"]
        ACS["AcpCapacityScheduler\nresume queued runs"]
        APB["AgentPromptBuilder\nbuild prompt package"]
    end

    subgraph context["Workspace Context"]
        RWB["RunWorkspaceBootstrap\nprepare run root"]
        RWS["RunRepositoryWorkspaceService\nrepository-aware paths"]
        MRS["McpRunSnapshotService\nsnapshot definitions"]
        MWM["McpWorkspaceMaterializer\nagent-specific config"]
    end

    subgraph gates["Gate Management"]
        GDS["GateDecisionService\napprove / rework / submit-input"]
        GRS["GitReviewService\ngit diff / PR comments"]
        GAS["GateAskService\nACP chat / stream"]
        HTS["HumanTakeoverService\nlocal / IDE takeover"]
        RCV["RunCodeViewService / RunCodeEditService\nbrowser code editor"]
    end

    subgraph publish["Publish Pipeline"]
        RPS["RunPublishService\ncommit / push / PR"]
    end

    subgraph tx["Audit & TX"]
        RTS["AuditTxService\naudit events — REQUIRES_NEW"]
    end

    RC --> ECU & EQU
    RCS -. implements .-> ECU
    RQS -. implements .-> EQU
    RCS --> RLS & RSS & GDS & GAS & RCV & RPS
    RQS --> GRS & RCV
    RSS --> NER
    NER --> NEP --> EXE
    EXE --> AIES & CNES & RGOS
    AIES --> QAS --> CAP --> APB
    AIES --> ACP --> APM
    ACS --> RSS
    AIES --> RWB --> RWS
    AIES --> MWM --> MRS
    RGOS --> RPS
    GDS --> HTS
    AIES & CNES & RGOS --> RTS
```

**Гексагональная архитектура backend:**

```
ru.hgd.sdlc/
├── domain/        # JPA-сущности, value objects (без Spring/Jackson)
│   ├── catalog/   # skill/, subagent/, workflow/ (FlowVersion и др.)
│   ├── execution/ # Run, Gate, Artifact, AuditLog, NodeExecution
│   ├── auth/  project/  publication/  settings/  webhook/  ...
│
├── application/   # Use cases, порты (port/in, port/out), команды, результаты
│   ├── execution/
│   │   ├── service/   # lifecycle, node execution, gates, takeover, code view/edit
│   │   ├── acp/       # ACP contracts, model/session selection
│   │   ├── mcp/       # MCP snapshot, resolution, materialization
│   │   ├── support/   # repository workspaces, checkpoints, paths
│   │   └── ...        # AgentPromptBuilder, AuditTxService, NodeExecutionTxService, ...
│   ├── catalog/  auth/  publication/  settings/  webhook/  ...
│
├── adapters/
│   ├── rest/          # REST-контроллеры (по доменам)
│   ├── persistence/   # JPA-репозитории и persistence-адаптеры
│   └── plugin/
│       ├── executor/  # AiNodeExecutor, CommandNodeExecutor, HumanApprovalNodeExecutor, ...
│       ├── agent/     # provider-specific CodingAgentPort implementations
│       │   ├── acp/   # AcpRuntimeAdapter, process manager/sweeper/capacity scheduler
│       │   └── mcp/   # provider-specific MCP config renderers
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

### Общий ACP runtime

Все поддерживаемые coding agents запускаются как ACP server processes. `AcpProcessManager` держит process на уровне run, `AcpRuntimeAdapter` управляет sessions/model/prompt/cancellation, а `AcpCapacityScheduler` возобновляет runs из `QUEUED`, когда освобождается slot.

Runtime не парсит бизнес-ответ агента напрямую из обычного terminal stdout. ACP notifications пишутся в node log, итог шага читается из `step-summary.json`, а provider-specific token usage capture дополняет run/node metadata. Один и тот же ACP process используется для AI nodes и Ask Agent в gate, пока не истечёт соответствующий idle timeout.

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
    RUNNING --> RUNNING : processRunStep() — executor-нода выполнена\nпереход применён сервисом исполнения
    RUNNING --> QUEUED : нет ACP capacity
    QUEUED --> RUNNING : AcpCapacityScheduler освободил slot
    RUNNING --> WAITING_GATE : processRunStep() — gate-нода открылась
    WAITING_GATE --> RUNNING : approve / submit-input / rework
    WAITING_GATE --> HUMAN_TAKEOVER : takeover/start
    HUMAN_TAKEOVER --> RUNNING : takeover/continue
    RUNNING --> WAITING_PUBLISH : terminal-нода (success-ветка)
    WAITING_PUBLISH --> COMPLETED : publish succeeded
    WAITING_PUBLISH --> PUBLISH_FAILED : publish error
    PUBLISH_FAILED --> WAITING_PUBLISH : POST /api/runs/{runId}/publish/retry
    RUNNING --> FAILED : terminal (failure-ветка)\nили unrecoverable error
    RUNNING --> CRASHED : backend restart reconciliation
    CRASHED --> RUNNING : POST /api/runs/{runId}/recover
    FAILED --> RUNNING : POST /api/runs/{runId}/retry\nconfigurable retryable error + rollback
    RUNNING --> CANCELLED : user cancel
    QUEUED --> CANCELLED : user cancel
    WAITING_GATE --> CANCELLED : user cancel
    HUMAN_TAKEOVER --> CANCELLED : user cancel
```

`QUEUED` — не ошибка: AI-нода ждёт свободного ACP process slot, ограниченного `acp_max_live_processes`. `AcpCapacityScheduler` возобновляет самые старые queued runs. `AcpProcessSweeper` освобождает idle processes по `acp_idle_timeout_seconds`; для открытого gate используется отдельный `acp_gate_idle_timeout_seconds`.

> **Manual retry** (`POST /api/runs/{runId}/retry`): доступен для `FAILED`, если `run.error_code` входит в `runtime.retryable-node-error-codes`. Стандартный список включает validation/agent/session/ACP/summary/loop/command failures. Runtime находит последнюю failed execution, откатывает каждый repository к её `pre_attempt_sha` и создаёт новую попытку без изменения `run_id`. Flow-level автоматический retry настраивается отдельно через `retry_policy` AI-ноды.

> **Снимок ошибки** (`POST /api/runs/{runId}/failure-snapshots`, `FailureSnapshotService.capture`): ручное сохранение Git-отслеживаемых и новых неигнорируемых файлов в отдельной удалённой ветке `failure/<runId>`. Условия доступности: `status == FAILED`, `publish_mode != LOCAL`, `cleared_at == null`, каталог Run существует, хотя бы у одного выбранного репозитория есть `repoUrl`. `error_code`, статус публикации, failed-нода и checkpoint не участвуют в проверке; перед захватом каждого репозитория дополнительно проверяются его checkout и remote. Для UI доступность отдаёт `RunResponse.failure_snapshot_available`. Снимок использует отдельный Git index, не переключает рабочую ветку, не меняет её index и не делает force push. Ответ содержит статус и SHA по alias; при частичном результате `POST /api/runs/{runId}/failure-snapshots/{operationId}/retry-push` повторяет отправку закреплённого SHA без нового чтения рабочего дерева. `Idempotency-Key` позволяет восстановить результат исходного подтверждения через `GET /api/runs/{runId}/failure-snapshots/by-request/{requestKey}`. Повторный снимок дописывает удалённую ветку с сохранением достижимости прежних коммитов. Статус Run, состояние обычной публикации/PR и правила Retry не меняются.

> **Хранение снимка**: `RunWorkspaceCleanupService` применяет обычные сроки и политику нехватки места к `FAILED`-workspace даже при неотправленном локальном SHA. Перед удалением он фиксирует причину и SHA в `failure_snapshot_local_discarded`, а повтор push становится недоступным. Удалённая ветка остаётся в Git и после обычной очистки, и после явного purge Run. `RUNNING`-workspace сохраняет прежнюю защиту. Блокировка `RunWorkflowLockService` сериализует снимок с Retry и очисткой только внутри одной JVM; для нескольких backend-инстансов с общим workspace необходима общая lease или маршрутизация к единственному владельцу.

**Ключевые поля RunEntity:**

| Поле | Тип | Описание |
|------|-----|----------|
| `id` | UUID | Идентификатор run |
| `flow_snapshot_json` | TEXT | Слепок YAML flow на момент создания (иммутабелен) |
| `mcp_snapshot_json` | TEXT | Snapshot MCP definitions/secrets metadata, используемый run |
| `status` | RunStatus | Текущий статус state machine |
| `current_node_id` | String | ID текущей ноды |
| `feature_request` | TEXT | Исходный запрос пользователя; доступен шаблону инструкции как `${run.feature_request}` |
| `work_branch` | String | Ветка где работает агент |
| `target_branch` | String | Целевая ветка для финального PR |
| `publish_mode` | Enum | LOCAL (только commit) / PR (commit + push + PR) |
| `workspace_root` | String | Путь к рабочей директории проекта |
| `launch_source` | Enum | `PRODUCT_UI` или `RUN_CONSOLE`; schedule/external используют operator path |
| `ai_session_mode`, `run_session_id` | String | Политика ACP sessions и shared session id |
| `acp_process_*` | поля process metadata | status, PID, command, started/last-seen timestamps |
| `queued_reason`, `queued_at` | String / Instant | Причина и время ожидания capacity |
| `environment_json` | TEXT | Run-scoped runtime variables |
| `token_usage_json` | TEXT | Накопленное использование токенов |
| `debug_mode`, `gate_mode` | boolean / Enum | Debug launch и политика пропуска/обязательности gates |
| `resource_version` | long | Optimistic locking (@Version) |

`RunEntity` сохраняет aggregate/primary-repository поля `target_branch`, `work_branch` и publication metadata для обратной совместимости. Авторитетное repository-aware состояние — target/work branches, base SHA, commit/push/PR status и PR URL — хранится в `RunRepositoryEntity`, по одной строке на выбранный repository.

### Tick-loop — основной цикл движка

```
processRunStep(runId):
  while iterations < runtime.max-tick-iterations (по умолчанию 128):
    1. Загрузить RunEntity; выйти, если status != RUNNING
    2. Парсить flow_snapshot_json и найти NodeModel по current_node_id
    3. Для AI проверить ACP capacity; при нехватке перевести run в QUEUED
    4. Создать NodeExecutionEntity и pre-attempt checkpoint
    5. NodeExecutionRouter.execute(stepService, run, node, execution, nodeKind)
       → найти NodeExecutorPort во внутренней Map<String, NodeExecutorPort>
       → executor.execute(...) возвращает boolean continueLoop
    6. Executor/сервис исполнения сам фиксирует результат и применяет переход
    7. continueLoop=false → выйти; true → выполнить следующую итерацию

  При исчерпании лимита: failRun(..., "RUNTIME_TICK_OVERFLOW", ...)
```

`NodeExecutorPort.execute(RunStepService, RunEntity, NodeModel, NodeExecutionEntity) → boolean` — фактический контракт адаптеров. Отдельных типов `NodeExecutor` и `NodeTransition`, а также метода `NodeExecutionRouter.route(...)` в runtime нет.

### Как клеится промпт

Промпт для AI-ноды собирается `AgentPromptBuilder` по шаблону `prompt-template.md` с локализацией из `prompt-texts.ru.yaml`.

`AgentPromptBuilder` не добавляет `feature_request` или rework-текст отдельными секциями. Поле `node.instruction` сначала рендерится FreeMarker-шаблонизатором; поэтому исходный запрос и результат gate нужно включать явно, например `${run.feature_request}` и `${step["review"].rework_instruction}`.

**Структура промпта (что и откуда):**

```
┌────────────────────────────────────────────────────────┐
│ [SYSTEM INTRO]  — всегда первым                        │
│ Ты — автоматизированная система...  ← system_intro    │
│ Термины (Инструкция узла, Входные/Выходные файлы,      │
│ Изменения в проекте, Итог шага)                        │
│ Правила выполнения (5 пунктов)                         │
│                                                        │
│ [WORKFLOW PROGRESS]  — если есть завершённые AI-шаги   │
│ Прогресс флоу — вы на шаге N (step-id):  ← summaries  │
│ - Шаг 1 — step-id: краткое резюме шага                 │
│                                                        │
│ [TASK] — если instruction непустая                      │
│ Инструкция узла:               ← rendered node.instruction │
│ Реализуй запрос ${run.feature_request}...               │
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
│   route (только для dynamic routing) }                 │
│                                                        │
│ [FOOTER] — только при skill_refs/subagent_refs          │
│ Списки подключённых skills и subagents.                │
└────────────────────────────────────────────────────────┘
```

**Алгоритм сборки:**

```
AiNodeExecutionService.execute()
  │
  ├─ 1. InstructionTemplateRenderer рендерит node.instruction
  │       run.* + step["node-id"].* + env.*
  │
  ├─ 2. resolveExecutionContext(run, node)
  │       artifact_ref, scope=project → файл из выбранного repository root
  │       artifact_ref, scope=run     → файл из последнего SUCCEEDED attempt node_id
  │       transfer_mode=by_ref   → путь в промпт
  │       transfer_mode=by_value → inline content; при превышении лимита fallback на by_ref
  │
  ├─ 3. RunWorkspaceBootstrap.ensureWorkspacePrepared()
  │       a. RunRepositoryWorkspaceService → готовит workspace каждого repository alias
  │       b. bootstrap rules → пишет AGENTS.md / CLAUDE.md / QWEN.md / GIGACODE.md в working root
  │          audit: bootstrap_rules_materialized
  │       c. agent settings json → пишет .<agent>/settings.json или opencode.json для OpenCode (если включено)
  │          audit: agent_settings_json_materialized
  │
  ├─ 4. McpWorkspaceMaterializer.materialize()
  │       mcp_snapshot_json + mcp_refs → provider config / CLI args / environment
  │       missing bindings → MCP warnings или validation error
  │
  ├─ 5. CodingAgentPort.materializeWorkspace()
  │       a. skill_refs ноды → читает SkillVersion files → пишет .<agent>/skills/<canonical_name>/*
  │          audit: skills_materialized
  │       b. subagent_refs ноды → пишет .<agent>/agents/* или эквивалентную директорию провайдера
  │          audit: subagents_materialized
  │       c. AgentPromptBuilder.build(AgentInput) → итоговый промпт
  │       Реализации: Claude / Qwen / Gigacode / Codex / OpenCode CodingAgentPort
  │
  ├─ 6. AcpRuntimePort.executeNodeTurn()
  │       AcpProcessManager.ensureRunProcess()
  │       → newSession/loadSession → setModel → prompt → streaming notifications
  │       → stdout log + session/model metadata + token usage
  │
  └─ 7. validateNodeOutputs()
          required produced_artifacts → проверить наличие
          required expected_mutations → проверить checksum изменился
          → ArtifactVersionEntity в БД
          audit: artifact_recorded
```

`backend/worker/src/main/resources/runtime/prompt-template.md` задаёт порядок секций, а `prompt-texts.ru.yaml` в том же каталоге — системный текст, заголовки, structured output и шаблоны inputs. Изменение этих файлов влияет на все AI-ноды без правки flow YAML.

### Checkpoint и git-флоу

**Полный git-путь run:**

```
[Создание Run]
  ├─ выбрать Project Repositories и сохранить RunRepository snapshots
  └─ для каждого alias: clone/fetch + checkout <work_branch>

[Перед AI/Command attempt]
  └─ для каждого repository alias:
       git add -A + hidden checkpoint commit/ref
       → per-repository pre_attempt_sha в checkpoint metadata

[AI/Command execution]
  └─ агент/команда меняет один или несколько repository workspaces

[Human Approval Gate]
  ├─ GitReviewService: diff каждого repository от checkpoint/base SHA
  └─ repository-grouped payload → Gate Workbench

[Approve]
  └─ workspace не меняется

[Rework, keep_changes=false]
  └─ каждый затронутый repository:
       git reset --hard <preAttemptSha> + git clean -fd

[Rework, keep_changes=true]
  └─ workspace не меняется, агент продолжит поверх

[Terminal → Publish LOCAL]
  └─ каждый repository с изменениями:
       git add -A + final commit

[Terminal → Publish PR]
  └─ каждый repository с изменениями:
       final commit → push work_branch → create PR в target_branch
       → RunRepositoryEntity.publish/push/pr status + PR URL
```

**Ошибки при rework (discard):**

| Код | Причина |
|-----|---------|
| `REVISIT_WORKSPACE_RESET_FAILED` | Не удалось подготовить или сбросить repository workspace при revisit/rework |

### Rework — как инструкция попадает в промпт

```
POST /api/gates/{gateId}/request-rework
  body: {
    expected_gate_version: 3,
    instruction: "Кнопка должна быть красной",
    keep_changes: false,
    session_policy: "new_session"
  }
  │
  ├─ GateStepSummaryBuilder сохраняет в summary gate-ноды:
  │     decision=rework, keep_changes, session_policy, rework_instruction
  ├─ transition/audit payload получает те же параметры
  └─ чтобы инструкция вошла в prompt target-ноды, её instruction
       явно обращается к summary, например:
       ${step["review"].rework_instruction}

  → run.status = RUNNING
  → run.currentNodeId = on_rework.transition
  → dispatchProcessRunStep()
```

В `RunEntity` нет `pendingReworkInstruction`, а `AgentPromptBuilder` не создаёт секцию Clarification автоматически. Исходный запрос остаётся в `run.feature_request`; rework-инструкция живёт в step summary gate-ноды и включается в задачу только через шаблон `instruction`.

---

## 8. Каталог — техническая реализация

### Publication pipeline

```
[Operator сохраняет с status=published]
  └─ PublicationRequest(status=PENDING_APPROVAL)

[Admin делает approve через /api/publications/.../approve]
  └─ при достижении required_approvals → PublicationJob запускается

PublicationService → PublicationPipeline.publishFlow/publishSkill/publishSubagent:
  1. CatalogGitClient.syncMirror(<catalog-repo-url>, <default-branch>, <mirror-path>)
  2. Сформировать путь:
       flows/<id>/<version>/FLOW.yaml
       skills/<id>/<version>/SKILL.md
       subagents/<id>/<version>/<provider-file>
  3. Записать YAML или Markdown
  4. git add + git commit
  5. git push origin <publication-branch>
  6. Создать Pull Request через настроенный SCM API
  7. PublicationJob → COMPLETED, PR URL сохранён
  8. PublicationRequest:
       - PUBLISHED сразу, если merge ждать не требуется
       - PUBLISHING, если PR ожидает merge

PublicationPrPollService (для PUBLISHING):
  - PR merged → request и catalog version становятся PUBLISHED
  - PR closed без merge / polling error → FAILED
  - retry переводит FAILED обратно в APPROVED и запускает новый job
```

`PublicationJob=COMPLETED` означает, что техническая доставка в SCM выполнена, но не обязательно что версия уже доступна как `PUBLISHED`. Для сценария с обязательным PR merge источником истины остаётся `PublicationRequest.status`.

Для артефактов со `scope=team` `PublicationPipeline` публикует запись непосредственно в БД (`source_ref=db`, `awaitingMerge=false`) без catalog Git и PR. Описанный выше SCM pipeline применяется к глобальному каталогу.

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
<workspace_root>/<run_id>/                  ← run root / ACP working directory
├── AGENTS.md                               ← root rules для Codex/OpenCode
├── main/                                   ← Run Repository alias=main
│   ├── .git/
│   └── <project source code>
├── api/                                    ← другой repository alias
│   ├── .git/
│   └── <project source code>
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
│               ├── prompt.md
│               ├── step-summary.json
│               ├── agent.stdout.log
│               └── agent.stderr.log
└── <другие repository aliases>/
```

`scope=run` всегда разрешается внутри `<run root>/.hgsdlc`. `scope=project` разрешается в конкретном repository root: для single-repository flow это `main/`, для multirepository flow repository выбирается префиксом `alias:`. Root rules и provider-specific runtime assets находятся в run root, потому что он же является ACP working directory. Для обратной совместимости runtime умеет читать legacy single-repository workspace, где `.git` находится непосредственно в run root.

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
        +String mcpSnapshotJson
        +RunStatus status
        +String currentNodeId
        +String featureRequest
        +String targetBranch
        +String workBranch
        +RunPublishMode publishMode
        +String runSessionId
        +AcpProcessStatus acpProcessStatus
        +String queuedReason
        +String tokenUsageJson
        +long resourceVersion
    }

    class RunRepositoryEntity {
        +UUID runId
        +String alias
        +String repoUrl
        +String targetBranch
        +String workBranch
        +String baseHeadSha
        +RunPublishStatus publishStatus
        +String prUrl
    }

    class NodeExecutionEntity {
        +UUID id
        +UUID runId
        +String nodeId
        +String nodeKind
        +int attemptNo
        +NodeExecutionStatus status
        +String preAttemptSha
        +String checkpointRef
        +Instant preAttemptCreatedAt
        +String agentSessionId
        +String requestedModel
        +String effectiveModel
        +String stepSummaryJson
        +String tokenUsageJson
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
        +UUID nodeExecutionId
        +UUID gateId
        +String eventType
        +long sequenceNo
        +ActorType actorType
        +String actorId
        +String payloadJson
        +Instant eventTime
    }

    class RunLifecycleService {
        +createRun(CreateRunCommand, User) RunEntity
        +startRun(UUID runId)
        +resumeRun(UUID runId) RunEntity
        +cancelRun(UUID runId, User) RunEntity
        +recoverActiveRuns()
    }

    class RunStepService {
        +processRunStep(UUID runId)
        +executeAiNode(RunEntity, NodeModel, NodeExecutionEntity) boolean
        +executeCommandNode(RunEntity, NodeModel, NodeExecutionEntity) boolean
        +skipOrOpenGate(...) boolean
        +completeTerminalNode(...) boolean
    }

    class NodeExecutionRouter {
        -Map~String,NodeExecutorPort~ executorsByKind
        +execute(RunStepService, RunEntity, NodeModel, NodeExecutionEntity, String nodeKind) boolean
    }

    class NodeExecutorPort {
        <<interface>>
        +nodeKind() String
        +execute(RunStepService, RunEntity, NodeModel, NodeExecutionEntity) boolean
    }

    class AiNodeExecutor {
        +execute(RunStepService, RunEntity, NodeModel, NodeExecutionEntity) boolean
    }

    class AiNodeExecutionService {
        +execute(RunStepService, RunEntity, NodeModel, NodeExecutionEntity) boolean
    }

    class NodeExecutionSupportService {
        +resolveExecutionContext(RunEntity, NodeModel) List
        +validateNodeOutputs(...)
    }

    class CodingAgentPort {
        <<abstract>>
        +codingAgent() String
        +materializeWorkspace(MaterializationRequest) AgentInvocationContext
    }

    class AcpRuntimePort {
        <<interface>>
        +executeNodeTurn(NodeTurnRequest) AcpTurnResult
        +executeAskTurn(AskTurnRequest, Listener) AcpTurnResult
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
    RunEntity "1" --> "*" RunRepositoryEntity : repositories
    RunEntity "1" --> "*" GateInstanceEntity : runId
    RunEntity "1" --> "*" AuditEventEntity : runId
    RunStepService --> NodeExecutionRouter
    NodeExecutionRouter --> NodeExecutorPort
    AiNodeExecutor ..|> NodeExecutorPort
    AiNodeExecutor --> RunStepService : delegates
    RunStepService --> AiNodeExecutionService
    AiNodeExecutionService --> NodeExecutionSupportService
    AiNodeExecutionService --> CodingAgentPort
    AiNodeExecutionService --> AcpRuntimePort
    ClaudeCodingAgentStrategy --|> CodingAgentPort
    QwenCodingAgentStrategy --|> CodingAgentPort
    GigacodeCodingAgentStrategy --|> CodingAgentPort
    CodexCodingAgentStrategy --|> CodingAgentPort
    OpenCodeCodingAgentStrategy --|> CodingAgentPort
    RunLifecycleService --> RunEntity
```

### Управление транзакциями и идемпотентностью

```mermaid
classDiagram
    class NodeExecutionTxService {
        +createNodeExecution(runId, nodeId, nodeKind, attemptNo) NodeExecutionEntity
        +markNodeExecutionPreAttempt(...)
        +markNodeExecutionSucceeded(...)
        +markNodeExecutionFailed(...)
        +markNodeExecutionCancelled(runId, executionId, reason)
        +assignAgentSessionAndModel(...)
    }
    note for NodeExecutionTxService "Короткие транзакции состояния node execution;\naudit фиксирует AuditTxService"

    class IdempotencyService {
        +hashPayload(Map payload) String
        +execute(key, scope, requestHash, responseType, supplier) T
    }
    note for IdempotencyService "Scopes: flows.save, skills.save, subagents.save,\nruns.create, runs.project.create, runs.external.launch\nHeader: Idempotency-Key"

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
        +boolean exists(Path path)
        +boolean isDirectory(Path path)
        +void createDirectories(Path path)
        +void write(Path path, byte[] content)
        +void writeString(Path path, String content, Charset charset, OpenOption... options)
        +String readString(Path path, Charset charset)
        +byte[] readAllBytes(Path path)
        +List~Path~ glob(Path base, String pattern)
        +ReadChunkResult readChunk(Path path, long offset, int maxBytes)
    }

    class ProcessExecutionPort {
        <<interface>>
        +ProcessExecutionResult execute(ProcessExecutionRequest request)
    }

    class GitReviewService {
        +GateChangesResult collectGateChanges(UUID gateId, User user)
        +GateDiffResult buildGateDiff(UUID gateId, String path, String reviewHeadSha, User user)
        +List~GitChangeEntry~ listGitChanges(RunEntity run)
    }

    class RunGitReviewCore {
        +listChanges(...)
        +buildFileDiff(...)
    }

    class RunPublishService {
        +void dispatchPublish(UUID runId)
        +RunEntity retryPublish(UUID runId, String actorId)
        +RunEntity markInterruptedPublishFailed(UUID runId)
        +void publishRun(UUID runId)
    }

    class CodingAgentPort {
        +AgentInvocationContext materializeWorkspace(MaterializationRequest)
        note: Claude / Qwen / Gigacode / Codex / OpenCode реализации
    }

    class AcpRuntimePort {
        +AcpTurnResult executeNodeTurn(NodeTurnRequest)
        +AcpTurnResult executeAskTurn(AskTurnRequest)
    }

    class RunRepositoryWorkspaceService {
        +List~RunRepositoryWorkspace~ repositoriesForRun(RunEntity)
    }

    class AiNodeExecutionService {
        +boolean execute(...)
    }

    CodingAgentPort --> WorkspacePort : пишет runtime skills/subagents в .<agent>/
    AiNodeExecutionService --> CodingAgentPort : materialize provider workspace
    AiNodeExecutionService --> AcpRuntimePort : запускает ACP turn
    GitReviewService --> RunGitReviewCore
    RunGitReviewCore --> ProcessExecutionPort : git diff, git status
    GitReviewService --> RunRepositoryWorkspaceService : группирует по alias
    RunPublishService --> ProcessExecutionPort : git add, commit, push
    RunPublishService --> RunRepositoryWorkspaceService : publish каждого repository
```

---

## 10. Дополнительные модули

### Overview, observability и debug

`/overview` агрегирует доступные пользователю active/recent runs, ожидающие gates, catalog counters, audit/failed-run метрики и health indicator. Это team-scoped представление: backend `/api/overview` применяет authorization текущего пользователя.

Для расследования конкретного run доступны несколько проекций одной runtime-модели:

- **Runtime Audit / Agent Audit / Review Audit** читают `/api/runs/{runId}/audit`; UI показывает весь журнал, agent events или только `gate_approved`/`gate_rework_requested`;
- **Artifacts** показывает версии артефактов run и загружает содержимое выбранной версии;
- **Delta Summary** совместно показывает run, node executions и artifacts;
- **Flow Debugger** редактирует draft YAML, запускает `debug_mode=true` с локальной финальной публикацией, показывает graph/timeline/logs и позволяет retry/cancel/recover. Для новых Run поддерживает продолжение с checkpoint конкретной попытки после ошибки или остановки до публикации, совместимые изменения инструкций/Skills/Subagents и новую AI-сессию; [сценарий и ограничения](../user-guide/flow-authoring/validation-and-debug.md);
- **Run tree, changes, diff, node log и file endpoints** питают Run Console, Gate Workbench и debugger.

`/prompt-package` сейчас является статической демонстрационной страницей с примером `system_header`; фактический rendered prompt сохраняется в `.hgsdlc/nodes/<nodeId>/attempt-<n>/prompt.md` и в payload события `prompt_package_built`. Не следует воспринимать этот экран как live preview конкретного run.

### Бенчмарки

В 2.4 конфигурация бенчмарка (`benchmarks`) отделена от его прогонов (`benchmark_runs`). API `/api/benchmark` обслуживает корзины исходных Run, конфигурации, запуск кандидатов и отчёты Final Judge. Кейсы используют завершённые рабочие Run с доступным workspace; конфигурация и состав корзины фиксируются для каждого прогона. Процессные метрики и оценки судьи хранятся отдельно; решение пользователя связано с версией рекомендации.

Начните с [руководства](../user-guide/benchmarks/benchmark-runs.md) и [описания миграции](../releases/benchmark-migration.md). Ключевые сервисы: `BenchmarkDefinitionService`, `BenchmarkRunService`, `BenchmarkBasketService`, `BenchmarkJudgeService`, `BenchmarkReportService`. Старые suites/tasks и `projects.bench_tasks_dir` удалены.

### Platform Settings

Страница Settings объединяет эксплуатационные настройки платформы:

- **Runtime** — coding agent, язык, launch command/settings, лимит параллельных runs, ACP process capacity и idle timeouts;
- **Catalog** — URL/ref/credentials каталога, ветки публикации и repair/import;
- **SCM Providers** — именованные API connections (`github`, `bitbucket`, `bitbucket-cloud`, `gitea`, `source-control`) для создания и отслеживания PR;
- **MCP Servers** — canonical name, enabled flag и provider-neutral config, на которую ссылается `mcp_refs`;
- **API Keys** — machine access; исходящие webhooks настраиваются отдельно для каждого проекта;
- **Настройки сервера** — параметры сбора метрик и очистки воркспейсов runs; **Мониторинг** — график CPU/RAM, свободное место и журналы.

Просмотр настроек доступен platform operators, а изменение защищено отдельными authorization checks. Глобальную MCP-конфигурацию изменяет только `ADMIN`; проектную — пользователь с правом редактировать проект, кроме `PRODUCT_OWNER` без платформенной роли (`requireProjectMcpManage`). Preview показывает, как конфигурация будет материализована для выбранного coding agent.

### SCM Providers и публикационные шаблоны проекта

SCM provider хранит API base URL, username и token, используемые для PR-операций. Проект ссылается на provider из своих repository definitions; это позволяет одному project содержать несколько Git repositories с собственными `alias`, URL и default branch.

Тип SCM доступен только при явном `scm.providers.<type>.enabled: true` (`github`, `gitea`, `bitbucket`, `bitbucket-cloud`, `source-control`). `false` или отсутствие настройки отключает тип. В штатном `application.yml` все пять типов явно включены. Отключённые типы и подключения не предлагаются в выпадающих списках. Сохранённые подключения остаются в разделе управления с пометкой «Тип отключён»: их можно удалить или перевести на включённый тип, но использовать для run, Git-операций и PR нельзя. Настройки применяются после перезапуска. Если все типы отключены, список доступных SCM пуст.

Общий таймаут каждого HTTP-запроса создания, поиска или чтения PR задаётся через `scm.request-timeout` в `application.yml` (по умолчанию `30s`, переменная окружения `SCM_REQUEST_TIMEOUT`). Значение должно быть положительным; это лимит отдельного запроса, а не всей операции с несколькими запросами.

Отключённое подключение, уже выбранное для каталога, не блокирует сохранение локального Git-имени и email. При сохранении неизменной ссылки проверяется существование подключения; выбор другого подключения и фактическое использование требуют включённого типа.

Для Source Control карта `scm.providers.source-control.tenants-by-host` задаёт соответствия host → tenant ID. При поиске учитывается host из API base URL: регистр не важен, префикс `api.` удаляется, порт и путь не участвуют. Ключи карты нормализуются так же; пустые tenant ID и разные tenant ID для одного нормализованного host отклоняются при запуске. Tenant ID в карте и fallback допускает только латинские буквы, цифры и символы `-`, `.`, `_`, `~`; значения `.` и `..` запрещены.

Для неизвестного host запрос завершается ошибкой до обращения к SCM. Если несколько адресов действительно используют один tenant, можно явно задать `scm.providers.source-control.default-tenant-id` или `SCM_SOURCE_CONTROL_DEFAULT_TENANT_ID`. Пустое значение отключает fallback; запись в карте всегда имеет приоритет. API URL должен быть абсолютным HTTP(S)-адресом с корректным host, без query и fragment; явно указанный порт должен быть в диапазоне 1–65535. Некорректный API URL не использует fallback. Настройки читаются при запуске приложения, поэтому после изменения требуется перезапуск.

На проекте отдельно настраиваются шаблоны:

- commit при публикации результата run;
- title и body Pull Request;
- commit после решения `human_approval`;
- commit снимка рабочего дерева при старте перехвата (takeover), если в репозитории есть незакоммиченные изменения.

Шаблоны доступны через `/api/projects/{projectId}/publication-templates`. Фактическая публикация выполняется по каждому `Run Repository`: branch/commit/PR URL и ошибка хранятся repository-aware, а агрегированный статус run вычисляется поверх них.

### MCP Servers

Глобальный MCP server создаётся в `/api/settings/mcp-servers`, проектный — в `/api/projects/{projectId}/mcp-servers`, под устойчивым `canonical_name`. Проектный список содержит и глобальные записи с признаком перекрытия. Flow перечисляет нужные серверы в `node.mcp_refs`; при создании run `McpRunSnapshotService` фиксирует их конфигурацию, поэтому последующее редактирование Settings не меняет уже запущенный run. Перед AI turn `McpWorkspaceMaterializer` формирует agent-specific config в workspace. Disabled или неизвестная эффективная ссылка возвращает `MCP_REF_DISABLED` / `MCP_REF_NOT_FOUND` на preflight; секреты не следует помещать в Flow YAML.

### Webhooks

Исходящие HTTP-уведомления платформы о событиях запусков конкретного проекта.

**OutboundHook** — платформа отправляет HTTP-запрос на внешний URL при событиях run: `RUN_STARTED`, `RUN_COMPLETED`, `RUN_FAILED`, `GATE_WAITING`, `GATE_DECIDED`, `WAITING_PUBLISH` и др. Для каждого проекта есть свой каталог и переключатель, по умолчанию выключенный. Отправляются только хуки проекта запуска с совпадающим событием; каждый вызов пишется в `OutboundHookRecordEntity` (аудит).

Выключение уведомлений не меняет состояние ручных или внешних гейтов. При переходе с глобальных настроек миграция удаляет прежние хуки и историю их доставок.

Конфигурируется в настройках проекта пользователями с `project_settings_edit`. Домен: `domain/webhook/`, сервис: `application/webhook/`.

### API Keys

Долгоживущие machine-токены для доступа внешних систем (CI-пайплайны, скрипты).

- Токен показывается один раз при создании, хранится только bcrypt-хэш
- `key_prefix` (первые 8 hex-символов) — в открытом виде для быстрого lookup
- Обязательная привязка минимум к одному проекту (`allowed_project_ids`)
- Ежедневный job в 03:00 удаляет только одновременно отозванные и истёкшие более 30 дней назад ключи

Создание и revoke требуют права управления пользователями. Домен: `domain/auth/`, application ports/services: `application/auth/`, REST endpoints находятся в `SettingsController`.

### External API

`POST /api/external/v1/runs/launch` запускает run по API key. Обязательны `project_id`, доступ ключа к этому проекту, `flow_canonical_name` и заголовок `Idempotency-Key`; повтор запроса с тем же ключом не должен создавать второй run. Payload поддерживает feature request, publish/gate/session modes, env, debug и полный multirepository selection: `repository_aliases`, `repository_alias_mapping`, `flow_repository_alias`, `repository_branch_overrides`.

External endpoint создаёт тот же `CreateRunCommand`, что и UI, поэтому использует общие validation, snapshot и runtime pipeline. Внутренний `launch_source` для этого маршрута — `external_api`.

### Runtime Variables в инструкциях нод

Шаблонизация поля `instruction` у AI- и command-нод через FreeMarker.

Доступны три пространства имён:
- `run.*` — данные run: `id`, `flow`, `target_branch`, `feature_request`, `created_by`
- `step["node-id"].*` — поля из `step-summary.json` завершённых нод
- `env.*` — runtime-переменные окружения

Рендеринг выполняет `InstructionTemplateRenderer` перед каждой попыткой ноды, поэтому rework/retry получает актуальные step outputs и env.

### Run Schedule

Автоматический запуск runs по cron-расписанию.

- Расписание задаётся cron-выражением с timezone
- Стратегии при пересечении (overlap): `SKIP` / `QUEUE_ONE` / `START_ANYWAY`
- Dispatcher (`RunScheduleDispatchJob`) периодически опрашивает расписания и создаёт runs
- Ручной запуск вне расписания доступен через UI
- Snapshot расписания включает repository aliases/mapping, flow repository, branch overrides, env, hooks и режимы публикации/gates/sessions

### Product Pipeline / Idea to Dev

`/product-pipeline` — упрощённый product-oriented launch path. Backend `/api/product-pipeline/flows` отдаёт только опубликованные, активные и совместимые с текущим runtime agent flow. Пользователь выбирает проект, flow, repositories и формулирует запрос; дальше создаётся обычный run с `launch_source=product_ui`. Этот экран не является отдельным движком и не обходит Flow validation или authorization.

### Project Autonomy

`/projects/:projectId/autonomy` и `GET /api/projects/{projectId}/autonomy?period=...` показывают, насколько процессы проекта обходятся без ручных gates. Summary и разбивка по flow сравнивают текущий и предыдущий периоды: успешные runs, структурный autonomy index, фактическое число input/approval gates, время ожидания gate и количество rework. Метрики считаются по сохранённой истории runs, а не по статическому YAML.

### ACP процессы и token usage

Platform operator видит живые ACP processes через `GET /api/runtime/acp/processes`: run, agent, process state, capacity и idle information. `acp_max_live_processes` ограничивает число процессов; избыточные AI runs переходят в `QUEUED`, scheduler возобновляет их после освобождения slot, sweeper завершает idle processes.

Run и node execution сохраняют ACP session/model metadata и provider-specific token usage, когда adapter может её извлечь. Отсутствие usage от provider не должно ломать выполнение, поэтому потребители должны считать эти поля optional.

### Users и Teams

`ADMIN` управляет пользователями через `/api/admin/users`: создание, роли/team membership, блокировка/обновление, смена пароля и удаление. Команды создаются и архивируются через `/api/admin/teams`; `/api/teams` возвращает только доступные текущему пользователю команды. Team scope применяется к проектам, runs и gate authorization, а глобальные `ADMIN`/`FLOW_CONFIGURATOR` дают platform-level доступ согласно таблице ролей выше.

### Очистка runs и версия приложения

`POST /api/runs/purge` — API полного удаления запусков; доступен platform operators и принимает `delete_before` плюс `dry_run`. Кнопка «Очистить сейчас» в настройках вызывает его после предупреждения и выбора даты не позднее вчерашней; UI не делает предварительный просмотр. API preview (`dry_run=true`) возвращает число затрагиваемых runs/workspaces; реальное выполнение удаляет связанные gate/chat/audit/artifact/webhook/repository records, цепочку External Gate (callback, HTTP-обмены, исполнения, привязки) и workspace directories, а также очищает ссылки из schedules/projects. Данные БД удаляются одной транзакцией; каталоги удаляются после её коммита. CRASHED Run можно полностью удалить, только если его адаптер уже удалён и восстановление невозможно. После последней привязки физически удаляется строка адаптера с уже очищенным секретом. Это необратимая административная операция.

`GET /api/health` используется для health check. `GET /api/system/version` возвращает version/build/release-note metadata, которое frontend использует для отображения версии и release notes.

---

## Быстрый старт

Подготовьте PostgreSQL и загрузите переменные окружения standalone по [инструкции локальной установки](../user-guide/getting-started/local-installation.md#запустить-backend). Запустите backend в терминале с этим окружением. Frontend запустите в отдельном терминале из корня репозитория.

```bash
# Backend из каталога backend
./gradlew :standalone:bootRun

# Frontend из корня репозитория
cd frontend && npm ci && npm run dev
# → http://localhost:5173   (admin / admin)
```

Общие модели и контракты лежат в `:core`, публичное API — в `:api`, исполнение и workspace — в `:worker`. `:standalone` связывает обе роли и раздаёт SPA. Выполняйте эти команды из каталога `backend`.

| Команда | Назначение |
| --- | --- |
| `./gradlew test` | Тесты всех проектов |
| `./gradlew :standalone:test --tests '*ArchitectureTest'` | Выборка тестов по модулю. Для других модулей используйте `:api:test`, `:worker:test` или `:core:test` |
| `./gradlew :verifyBackendModuleGraph` | Проверка зависимостей core, API, worker и standalone |
| `./gradlew :standalone:postgresMigrationTest` | Миграционные тесты на PostgreSQL через Docker |
| `./gradlew :api:test --tests '*.ApiV2ModuleContextPostgresTest' :worker:test --tests '*.WorkerV2ModuleContextPostgresTest'` | Запуск обоих ролевых entrypoint на отдельных PostgreSQL через Docker |
| `./gradlew :standalone:bootJar` | Standalone JAR со SPA для хоста и CLI |
| `./gradlew :api:bootJar :worker:bootJar -PskipFrontend=true` | Исполняемые JAR раздельных ролей |

Playwright запускается из корня репозитория командой `testing/e2e/scripts/run-local.sh`. Установка зависимостей, изолированный стенд и параметры выборочного прогона описаны в [руководстве E2E](../../testing/e2e/README.md).

Для проверок образов и PostgreSQL в GitVerse требуется Linux self-hosted runner с меткой `docker`, доступом к Docker daemon, JDK 21 и Python 3. Проверка образов записывает в журнал задачи ревизию, версию приложения, версию Qwen и SHA-256 JAR. PostgreSQL-проверка требует выполненные тесты миграций и обеих ролей. В тесте worker процессный адаптер заменён фикстурой, а настоящий Linux supervisor проверяется отдельной задачей. [CI](../../.gitverse/workflows/ci.yml)

### Ключевые файлы для изучения

| Что изучить | Файл |
|-------------|------|
| Lifecycle Run | [WorkerRunControlService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/WorkerRunControlService.java) |
| Tick-loop | [RunStepService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java) |
| Транзакционная фиксация попытки ноды | [NodeExecutionTxService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/NodeExecutionTxService.java) |
| AI node orchestration | [AiNodeExecutionService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java) |
| Сборка промпта | [AgentPromptBuilder.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java) |
| Provider conventions агента (пример) | [ClaudeCodingAgentStrategy.java](../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategy.java) |
| ACP protocol adapter | [AcpRuntimeAdapter.java](../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapter.java) |
| ACP process lifecycle/capacity | [AcpProcessManager.java](../../backend/worker/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java) |
| MCP snapshot и materialization | [McpRunSnapshotService.java](../../backend/core/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpRunSnapshotService.java), [McpWorkspaceMaterializer.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializer.java) |
| Multirepository workspace | [RunRepositoryWorkspaceService.java](../../backend/core/src/main/java/ru/hgd/sdlc/application/execution/support/RunRepositoryWorkspaceService.java) |
| Исполнители нод прежнего runtime | [adapters/plugin/executor/](../../backend/standalone/src/test/java/ru/hgd/sdlc/adapters/plugin/executor/) |
| Gate decisions | [GateCommandController.java](../../backend/api/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/GateCommandController.java) |
| Gate chat / Ask Agent | [GateAskService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java) |
| Human Takeover | [HumanTakeoverService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java) |
| Browser code view/edit | [RunCodeViewService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeViewService.java), [RunCodeEditService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/RunCodeEditService.java) |
| Publish pipeline | [RunPublishService.java](../../backend/worker/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java) |
| Platform settings (runtime/catalog/MCP/SCM/API keys) | [SettingsController.java](../../backend/api/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java) |
| External run launch | [ExternalRuntimeController.java](../../backend/api/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java) |
| Реальный flow | [restore-architecture-flow/FLOW.yaml](../aidlc/flows/restore-architecture-flow/1.0/FLOW.yaml) |
