# Инструкция для coding-агента: как делать Flow, Skill и Subagent в Human Guided SDLC

Документ собран по текущему проекту и рабочим примерам из `docs/aidlc`.

## 1. Что есть что

- `Flow` — сценарий выполнения задачи (YAML-граф из нод).
- `Project Rules` — проектные инструкции для конкретного coding agent; задаются вне flow и materialize в runtime rules file (`AGENTS.md` для Codex/OpenCode, `CLAUDE.md`, `QWEN.md`, `GIGACODE.md`).
- `Skill` — узкоспециализированная инструкция для конкретной AI-ноды.
- `Subagent` — специализированный помощник, которого AI-нода может materialize и использовать локально.

Принцип:
- Project Rules отвечают на вопрос "как работать в проекте вообще".
- Skill отвечает на вопрос "как выполнить конкретный шаг".
- Subagent отвечает на вопрос "кому делегировать специализированную подзадачу".

## Важно про feature_request

- Runtime больше не добавляет `feature_request` в системный prompt автоматически.
- Если в конкретной AI-ноде нужен исходный запрос пользователя, добавь его явно в `instruction` через FTL:

```ftl
<#if (run.feature_request)?? && run.feature_request?has_content>
Запрос пользователя:
${run.feature_request}
</#if>
```

## 2. Где хранить артефакты

Используй структуру как в `docs/aidlc`:

```text
flows/<flow-id>/<version>/
  FLOW.yaml
  metadata.yaml

skills/<skill-id>/<version>/
  SKILL.md
  metadata.yaml

subagents/<subagent-id>/<version>/
  <provider-file>
  metadata.yaml
```

Примеры в репозитории:
- `docs/aidlc/flows/hgdlc-light-development-flow-codex/1.0/FLOW.yaml`
- `docs/aidlc/skills/hgdlc-implementation-plan-codex/1.0/SKILL.md`
- `docs/aidlc/subagents/aidlc-codex-code-reviewer/1.0/aidlc-codex-code-reviewer.toml`

## 3. Как создавать Flow: рабочий алгоритм

## Шаг 1. Определи тип сценария

Обычно есть 3 паттерна:

1. "Уточнить и реализовать" (AI -> human_input -> AI -> human_approval)
2. "Полный цикл" (вопросы -> требования -> план -> реализация -> ревью)
3. "Аналитика/документация" (AI -> human_approval -> terminal)

## Шаг 2. Собери скелет FLOW.yaml

Минимальные обязательные поля верхнего уровня:

- `id`
- `version`
- `canonical_name`
- `title`
- `start_node_id`
- `failure_node_id`
- `nodes`

Рекомендуется всегда добавлять:

- `description`
- `fail_on_missing_declared_output`
- `fail_on_missing_expected_mutation`

Пример скелета:

```yaml
id: my-feature-flow
version: "1.0"
canonical_name: my-feature-flow@1.0
title: Реализация фичи с проверкой
description: >
  Агент уточняет требования, реализует и проходит ревью.
start_node_id: ai-analyze
failure_node_id: terminal-fail
fail_on_missing_declared_output: true
fail_on_missing_expected_mutation: false

nodes: []
```

Важно:

- `rule_refs` больше не поддерживается в Flow.
- Репозиторные инструкции задаются на уровне проекта через `Project Rules` (`/projects/:projectId/rules`).
- Для локальных инструкций AI-ноды используй `skill_refs`.
- Для делегирования специализированным агентам используй `subagent_refs`.

## Шаг 3. Спроектируй ноды и переходы

Поддерживаемые типы:

- `ai`
- `command`
- `human_input`
- `human_approval`
- `terminal`

### Обязательные handlers по типу ноды

Все handlers задаются **только в объектной форме** `{transition: node-id}`. Строковая форма `on_success: node-id` **не поддерживается** и упадёт при создании flow.

| Тип ноды | Обязательные handlers |
|-----------------|-------------------------------------|
| `ai` + `routing_type: static` | только `on_success` |
| `ai` + `routing_type: dynamic` | минимум один route-handler (`on_success`, `on_rework` или любой `on_*`) |
| `command` | `on_success` |
| `human_input` | `on_submit`, `on_rework` |
| `human_approval` | `on_approve`, `on_rework` |
| `terminal` | нет |

Минимальный пример AI-ноды:

```yaml
- id: ai-implement
  title: Реализация
  type: ai
  routing_type: static
  execution_context: []
  instruction: |
    Реализуй задачу.
  skill_refs: []
  produced_artifacts: []
  expected_mutations: []
  on_success:
    transition: terminal-done
```

Минимальный пример command-ноды:

```yaml
- id: run-tests
  title: Запустить тесты
  type: command
  execution_context: []
  instruction: ./gradlew test
  produced_artifacts: []
  expected_mutations: []
  on_success:
    transition: terminal-done
```

Минимальный пример human_input:

```yaml
- id: human-answer
  title: Ответить на вопросы
  type: human_input
  execution_context:
    - type: artifact_ref
      node_id: ai-ask
      path: questions.md
      scope: run
      required: true
      modifiable: true
      transfer_mode: by_ref
  instruction: |
    Заполни ответы и нажми Submit.
  produced_artifacts:
    - scope: run
      path: questions.md
      required: true
  expected_mutations: []
  on_submit:
    transition: ai-implement
  on_rework:
    transition: ai-ask
  allowed_roles:
    - FLOW_CONFIGURATOR
```

Минимальный пример human_approval:

```yaml
- id: approve-impl
  title: Проверка реализации
  type: human_approval
  execution_context: []
  instruction: |
    Проверь изменения и прими решение.
  produced_artifacts: []
  expected_mutations: []
  on_approve:
    transition: terminal-done
  on_rework:
    transition: ai-implement
  assignee: DEV
  reviewers: [QA, SA]
```

### Роли human_approval и breaking contract

`assignee` — одна командная роль: `PRODUCT_OWNER`, `TEAM_MEMBER`, `DEV`, `QA` или `SA`. Если поле отсутствует, действует `TEAM_MEMBER`. Это роль, а не UUID/логин назначенного человека. У командного пользователя одна роль и одна команда; специализаций нет. `PRODUCT_OWNER` сохраняется.

`reviewers` необязателен. Если поле указано, оно должно быть непустым массивом уникальных командных ролей без эффективной роли assignee. Регистр нормализуется до проверки дублей. `ADMIN` и `FLOW_CONFIGURATOR` нельзя задавать в этих полях: они имеют операторский override assignee в допустимой фазе, но не reviewer-слотов.

`allowed_roles` у `human_approval` запрещён даже при `null` или `[]`. Исправляй YAML вручную и публикуй новую версию flow; старые flow/run/gate/snapshots и inline-запросы не конвертируются и не читаются через fallback. У `human_input` остаётся самостоятельный контракт с `allowed_roles` и прежней input validation.

Assignee может выбрать прямой Approve/Rework либо, при наличии reviewers, Approve/Rework с отправкой на ревью. На один gate допускается один review cycle. Первый комментарий или вердикт атомарно закрепляет слот за пользователем; освобождения/переназначения и изменения финального вердикта нет. Агрегация ждёт все слоты и закрывает gate автоматически только если каждый вердикт совпадает с исходным. Иначе окончательный Approve/Rework выбирает assignee/operator. Во время review он может комментировать, но не закрывать gate и не включать takeover. Takeover доступен в initial/final фазах и возвращает в исходную фазу.

Inline-комментарий сохраняется на сервере сразу при Save, независимо от последующего решения. Backend собирает итоговый Rework из общей инструкции и всех комментариев gate в порядке `created_at, id`, включая repository/path/side/range/snippet. Reviewer не задаёт keep/discard/session policy; эти параметры сохраняются с исходным Rework либо выбираются assignee при финальном Rework. Повторный проход по `on_rework` создаёт новый gate, прежняя история остаётся read-only.

При `require_po_gates_only` approval ожидает человека только при эффективном `assignee: PRODUCT_OWNER`; PO лишь в reviewers не удерживает такой gate. Для human input режим по-прежнему проверяет `allowed_roles`. При `skip_all_gates` review cycle не создаётся. Ручной и плановый запуск сохраняют роли в snapshot без персонального назначения.

### max_loop_count — только для ai/command нод с циклическими handlers

`max_loop_count` применяется **только к ai и command нодам**. Для `human_input` и `human_approval` это поле не поддерживается и игнорируется.

Если кастомный handler AI-ноды создаёт обратный переход (возврат к предыдущей ноде или петлю), `max_loop_count` **обязателен**:

```yaml
on_rework:
  transition: ai-implement   # возврат назад — цикл!
  max_loop_count: 5          # обязателен для ai/command, иначе ошибка валидации
```

Для `human_input` / `human_approval` — `max_loop_count` не нужен и не указывается.

### Дополнительные (кастомные) handlers для AI-ноды

AI-нода может иметь произвольные `on_*`-handlers (для dynamic routing). Например:

```yaml
- id: ai-critic
  type: ai
  routing_type: dynamic
  ...
  on_success:
    transition: terminal-done
  on_rework:
    transition: ai-write
    max_loop_count: 3
    keep_changes: true
    session_policy: resume_previous_session
```

Правила выбора handler:
- Для `ai` с `routing_type: static` runtime всегда использует `on_success` (даже если в `step-summary.json` есть `route`).
- Для `ai` с `routing_type: dynamic` поле `route` в `step-summary.json` обязательно и должно совпасть с объявленным handler.
- Для `command`: если `step-summary.json` не создан, используется `on_success`; если создан, поле `route` обязательно и должно совпасть с handler.

### Полный перечень атрибутов handler для dynamic routing

```yaml
on_rework:
  transition: ai-write                        # обязательно
  max_loop_count: 3                           # обязателен для циклического перехода
  keep_changes: true                          # обязательно для ai/command on_rework
  session_policy: resume_previous_session     # обязательно для ai/command on_rework
```

Допустимые значения `session_policy`:
- `new_session`
- `resume_previous_session`

### retry_policy для AI-ноды (опционально)

```yaml
retry_policy:
  attempts: 3
  on_errors:
    - AGENT_EXECUTION_FAILED
    - AGENT_SESSION_RESUME_FAILED
    - NODE_VALIDATION_FAILED
```

Семантика:
- `attempts` — дополнительные попытки после первого фейла (не общий total).
- Если ошибка не входит в `on_errors`, runtime идёт по implicit failure transition в `failure_node_id`.
- Если лимит исчерпан, runtime тоже идёт в `failure_node_id`.

## Шаг 4. Правильно опиши execution_context

Общее правило:
- Для AI/approval можно использовать `artifact_ref`.
- Для `human_input` только `artifact_ref` со строгими ограничениями:
  - `scope: run`
  - `transfer_mode: by_ref`
  - обязательно `node_id`
  - обязательно `modifiable`

Для AI:
- `transfer_mode: by_value` допустим только на AI-нодах.

### Важное ограничение: `artifact_ref` скалярный

`artifact_ref` должен разрешаться в **ровно один файл**. Если `path` с glob-паттерном и `node_id`
совпадёт с несколькими `produced_artifacts` одной ноды, runtime завершит шаг ошибкой
`MISSING_EXECUTION_CONTEXT`.

Практическое правило:
- если downstream-нода должна работать с **набором файлов**, не передавай этот набор одним
  `artifact_ref` на glob вроде `specs/*/spec.md`;
- вместо этого создай **агрегирующий артефакт-индекс** (`specs-index.md`, `files-index.md`,
  `manifest.md`), перечисли в нём нужные файлы и передавай уже его как единый scalar input;
- сами файлы при этом всё равно объявляй в `produced_artifacts`, если они должны быть
  зааудированы и доступны по отдельности.

Хорошо:

```yaml
produced_artifacts:
  - scope: project
    path: "openspec/changes/*/specs-index.md"
    required: true
  - scope: project
    path: "openspec/changes/*/specs/*/spec.md"
    required: true

execution_context:
  - type: artifact_ref
    node_id: ai-propose
    path: "openspec/changes/*/specs-index.md"
    scope: project
    required: true
    modifiable: false
    transfer_mode: by_ref
```

Плохо:

```yaml
execution_context:
  - type: artifact_ref
    node_id: ai-propose
    path: "openspec/changes/*/specs/*/spec.md"
    scope: project
    required: true
    modifiable: false
    transfer_mode: by_ref
```

## Шаг 5. Объяви артефакты

- `produced_artifacts` — что нода должна создать.
- `expected_mutations` — какие файлы должны быть изменены.

Практика:
- Для AI, создающих документы (`questions.md`, `requirements.md`, `plan.md`), всегда ставь `required: true`.
- Для `human_input` в `produced_artifacts` должен быть тот же набор редактируемых артефактов, который пришёл из predecessor (иначе будет ошибка валидации).

## Шаг 6. Добавь контрольные точки

Для AI/command обычно ставь:

```yaml
```

Это даёт безопасный rework с откатом изменений.

## Шаг 6.1. (Опционально) Добавь AI critic loop с авто-возвратом на доработку

Если нужен сценарий `writer -> critic -> writer`, используй кастомный handler `on_rework` на AI-критике.

Минимальная конфигурация критика:

```yaml
- id: ai-critic
  title: AI Critic
  type: ai
  routing_type: dynamic
  execution_context: []
  instruction: |
    Проведи ревью результата writer-ноды.
    Сохрани step-summary.json с полем route:
    - route: "on_rework" — если есть замечания
    - route: "on_success" — если всё принято
  skill_refs: []
  produced_artifacts: []
  expected_mutations: []
  on_success:
    transition: terminal-done
  on_rework:
    transition: ai-write
    max_loop_count: 3
    keep_changes: true
    session_policy: resume_previous_session
```

Контракт step-summary критика:

- Runtime читает поле `route` из `step-summary.json`.
- Если `route == "on_rework"` — выполняется переход по `on_rework`.
- Если `route == "on_success"` — выполняется переход по `on_success`.
- Если handler `on_rework` вызывается больше `max_loop_count` раз — runtime идёт по `failure_node_id` (implicit failure transition).
- Поле `rework_instruction` в AI step-summary обрабатывается runtime и передаётся в revisit.

Минимальные поля `step-summary.json` для AI:

```json
{
  "step_id": "ai-critic",
  "attempt": 1,
  "status": "done",
  "route": "on_rework",
  "actions": ["описание выполненных действий"],
  "rework_instruction": "что исправить на следующем проходе"
}
```

## Шаг 6.2. (Опционально) Добавь auto-retry для AI-ноды

Если ноду нужно автоматически повторять только на транзиентных ошибках агента, задай `retry_policy`:

```yaml
retry_policy:
  attempts: 3
  on_errors:
    - AGENT_EXECUTION_FAILED
    - AGENT_SESSION_RESUME_FAILED
    - NODE_VALIDATION_FAILED
```

## Шаг 7. Добавь metadata.yaml

Пример (flow):

```yaml
entity_type: flow
id: my-feature-flow
version: "1.0"
canonical_name: my-feature-flow@1.0
display_name: "Реализация фичи с проверкой"
description: >
  Полный цикл реализации: уточнение, выполнение, ревью.
coding_agent: qwen
team_code: Demo
platform_code: BACK
tags:
  - full-cycle
  - backend
flow_kind: delivery
risk_level: medium
scope: organization
approval_status: published
lifecycle_status: active
source_ref: main
source_path: "flows/my-feature-flow/1.0"
```

## 4. Полный пример Flow

Пример на основе рабочих паттернов из `docs/aidlc/flows/*`:

```yaml
id: feature-with-clarification
version: "1.0"
canonical_name: feature-with-clarification@1.0
title: Уточнение и реализация фичи
description: >
  Агент сначала задаёт вопросы, затем реализует фичу по ответам.
start_node_id: ai-ask
failure_node_id: terminal-fail
fail_on_missing_declared_output: true
fail_on_missing_expected_mutation: false

nodes:
  - id: ai-ask
    title: Сформировать уточняющие вопросы
    type: ai
    routing_type: static
    execution_context: []
    instruction: |
      Изучи запрос пользователя и подготовь вопросы.
      Сохрани questions.md.
    skill_refs:
      - analyze-and-ask-clarifying-questions@1.0
    produced_artifacts:
      - scope: run
        path: questions.md
        required: true
        modifiable: false
    expected_mutations: []
    on_success:
      transition: human-answer

  - id: human-answer
    title: Ответить на вопросы
    type: human_input
    execution_context:
      - type: artifact_ref
        node_id: ai-ask
        path: questions.md
        scope: run
        required: true
        modifiable: true
        transfer_mode: by_ref
    instruction: |
      Заполни ответы в questions.md и нажми Submit.
    produced_artifacts:
      - scope: run
        path: questions.md
        required: true
    expected_mutations: []
    on_submit:
      transition: ai-implement
    on_rework:
      transition: ai-ask
    allowed_roles:
      - FLOW_CONFIGURATOR

  - id: ai-implement
    title: Реализовать по ответам
    type: ai
    routing_type: static
    execution_context:
      - type: artifact_ref
        node_id: human-answer
        path: questions.md
        scope: run
        required: true
        transfer_mode: by_value
    instruction: |
      Реализуй задачу по запросу пользователя и заполненным ответам.
      Обнови тесты.
    skill_refs: []
    produced_artifacts: []
    expected_mutations: []
    on_success:
      transition: approve-impl

  - id: approve-impl
    title: Проверка реализации
    type: human_approval
    execution_context: []
    instruction: |
      Проверь изменения и прими решение.
    produced_artifacts: []
    expected_mutations: []
    on_approve:
      transition: terminal-complete
    on_rework:
      transition: ai-implement
    assignee: DEV
    reviewers: [QA, SA]

  - id: terminal-complete
    title: Завершение
    type: terminal
    execution_context: []
    produced_artifacts: []
    expected_mutations: []

  - id: terminal-fail
    title: Ошибка
    type: terminal
    execution_context: []
    produced_artifacts: []
    expected_mutations: []
```

### Дополнительный пример: AI writer/critic loop

```yaml
id: writer-critic-loop
version: "1.0"
canonical_name: writer-critic-loop@1.0
title: Цикл AI writer/critic
description: >
  Writer реализует изменения, critic проверяет и при необходимости
  возвращает на доработку.
start_node_id: ai-write
failure_node_id: terminal-fail
fail_on_missing_declared_output: true
fail_on_missing_expected_mutation: true

nodes:
  - id: ai-write
    title: AI Writer
    type: ai
    routing_type: static
    execution_context: []
    instruction: |
      Реализуй изменение и подготовь код к ревью.
    skill_refs: []
    produced_artifacts: []
    expected_mutations: []
    on_success:
      transition: ai-critic

  - id: ai-critic
    title: AI Critic
    type: ai
    routing_type: dynamic
    execution_context: []
    instruction: |
      Проведи ревью кода writer-ноды.
      Сохрани step-summary.json с полем route:
      - route: "on_rework" — если есть критичные замечания
      - route: "on_success" — если всё принято
    skill_refs: []
    produced_artifacts: []
    expected_mutations: []
    on_success:
      transition: terminal-done
    on_rework:
      transition: ai-write
      max_loop_count: 3
      keep_changes: true
      session_policy: resume_previous_session

  - id: terminal-done
    title: Завершено
    type: terminal
    execution_context: []
    produced_artifacts: []
    expected_mutations: []

  - id: terminal-fail
    title: Ошибка
    type: terminal
    execution_context: []
    produced_artifacts: []
    expected_mutations: []
```

## 5. Как создавать Skill: рабочий алгоритм

## Шаг 1. Определи назначение skill

Хороший skill:
- узкий;
- с конкретной целью;
- с четким форматом результата;
- с ограничениями (что не делать).

Плохой skill:
- "сделай всё как надо";
- без формата output;
- без проверки и ограничений.

## Шаг 2. Создай SKILL.md с frontmatter

Для Qwen/Gigacode обязательно наличие frontmatter и полей:
- `name`
- `description`

Если frontmatter отсутствует, публикация будет падать с ошибкой.

Базовый шаблон:

```markdown
---
name: build-implementation-plan
description: >
  По утвержденным требованиям построить пошаговый план реализации с
  файлами, рисками и критериями приемки.
---

# Build implementation plan

## Goal
...

## Steps
1. ...
2. ...

## Output format
...

## Constraints
...
```

## Шаг 3. Структура skill должна быть детерминированной

Рекомендуемая структура (по действующим примерам):

1. `Goal` / `Цель`
2. Пошаговый workflow (`Шаг 1`, `Шаг 2`, ...)
3. `Формат вывода` с шаблоном файла
4. `Ограничения`

## Шаг 4. Привязывай skill к конкретному output-файлу

Примеры из проекта:
- `questions.md`
- `questions.html` + `answers.md`
- `requirements.md`
- `plan.md`
- `docs/architecture.md`

Если skill не фиксирует output, AI будет давать разнородный результат.

## Шаг 5. Добавь metadata.yaml

Пример (skill):

```yaml
entity_type: skill
id: build-implementation-plan
version: "1.0"
canonical_name: build-implementation-plan@1.0
display_name: "Построение плана реализации"
description: >
  По требованиям формирует детальный план реализации.
coding_agent: qwen
team_code: Demo
platform_code: BACK
tags:
  - planning
  - requirements
skill_kind: analysis
scope: organization
approval_status: published
lifecycle_status: active
source_ref: main
source_path: "skills/build-implementation-plan/1.0"
```

## 6. Полный пример Skill

Ниже пример в стиле текущего каталога:

```markdown
---
name: Generate API requirements
description: >
  Проанализируй кодовую базу и запрос пользователя, сформируй требования к API,
  модели данных, авторизации и тестам. Сохрани в requirements.md.
---

# Generate API requirements

## Goal
Сформировать верифицируемые требования с привязкой к конкретным файлам и классам.

## Шаг 1 — Анализ текущего состояния
1. Найди релевантные контроллеры, сервисы, репозитории.
2. Определи текущие API-контракты.
3. Зафиксируй затрагиваемые файлы.

## Шаг 2 — Формирование требований
Для каждого требования укажи:
- что нужно сделать;
- где именно в коде;
- как проверить;
- какие риски.

## Формат вывода
Сохрани строго в `requirements.md`:
- Контекст запроса
- Список затрагиваемых файлов
- FR-* требования
- API-* требования
- DM-* требования
- AUTH-* требования
- TEST-* требования
- Критерии приемки

## Ограничения
- Не писать код.
- Не ссылаться на несуществующие файлы.
- Не добавлять требования, не вытекающие из запроса.
```

## 7. Как связать Flow и Skill правильно

Паттерн:

1. Skill создаёт артефакт `X` в AI-ноде.
2. Следующая нода получает `X` через `execution_context`.
3. Human gate редактирует `X` (если это `human_input`).
4. Следующая AI-нода забирает `X` через `transfer_mode: by_value`.

Пример связки:

- `ai-analyze-and-ask` + skill `analyze-and-ask-questions-html@1.0`
  -> produced: `questions.html`, `answers.md`
- `human-answer-questions`
  -> модифицирует `answers.md`
- `ai-implement`
  -> использует `answers.md` как `by_value`

## 8. Частые ошибки и как избежать

1. Handlers задаются строкой: `on_success: terminal`.
- Исправление: всегда объектная форма: `on_success: {transition: terminal}`.

2. У `ai`/`command` добавлен `on_failure`.
- Исправление: для executor-нод `on_failure` запрещён; fallback на ошибках идёт через `failure_node_id` (implicit failure).

3. Нет `on_rework` у `human_approval` или `human_input`.
- Исправление: `on_rework` обязателен для `human_approval` и `human_input`.

4. Циклический handler AI/command-ноды без `max_loop_count`.
- Исправление: для `ai` и `command` нод любой обратный переход требует `max_loop_count` прямо на handler:
  ```yaml
  on_rework:
    transition: ai-implement
    max_loop_count: 5
  ```
  Для `human_input` / `human_approval` `max_loop_count` не указывается.

5. `human_input` с `transfer_mode: by_value`.
- Исправление: для `human_input` только `by_ref`.

6. `human_input` с `scope: project`.
- Исправление: для `human_input` только `scope: run`.

7. Указан `skill_refs` на не-AI ноде.
- Исправление: оставляй `skill_refs` только на `type: ai`.

8. Отсутствует frontmatter в `SKILL.md`.
- Исправление: добавь блок `--- ... ---` с `name` и `description`.

9. Необъявленные артефакты.
- Исправление: всё, что ожидаешь получить, явно укажи в `produced_artifacts`.

10. Для `ai` dynamic не задан `routing_type` или не указан `route` в `step-summary.json`.
- Исправление: поставь `routing_type: dynamic` и требуй в инструкции явный `route`, совпадающий с handler в FLOW.

11. Для AI-ноды указан `retry_policy`, но пустой `on_errors` или `attempts < 1`.
- Исправление: задавай непустой `on_errors` и `attempts >= 1`.

12. Использованы устаревшие поля `max_rework_iterations`, `next_node` или `allow_retry`.
- Исправление: используй объект handler c `transition`, а для циклов — `max_loop_count`.

13. Использован устаревший `rule_refs` в заголовке flow.
- Исправление: убери `rule_refs`; глобальные инструкции теперь задаются через `Project Rules`, а node-specific инструкции — через `skill_refs`.

## 9. Проверочный чеклист перед публикацией

Для Flow:

- [ ] Все ноды достижимы от `start_node_id`
- [ ] В flow задан `failure_node_id`, и это `terminal`-нода
- [ ] У всех переходов target-нода существует
- [ ] Все handlers в объектной форме `{transition: node-id}`
- [ ] У `ai` задан `routing_type` (`static` или `dynamic`)
- [ ] У `ai/command` нет `on_failure`
- [ ] `ai static` имеет ровно один handler `on_success`
- [ ] `ai dynamic` имеет минимум один route-handler и пишет `route` в step-summary
- [ ] `command` имеет `on_success`
- [ ] `human_input` имеет `on_submit` и `on_rework`
- [ ] `human_approval` имеет `on_approve` и `on_rework`
- [ ] Все циклические handlers у `ai`/`command` нод имеют `max_loop_count`
- [ ] Для `on_rework` у `ai/command` заданы `keep_changes` и `session_policy`
- [ ] `skill_refs` только на AI-нодах
- [ ] Артефакты объявлены и согласованы между нодами

Для Skill:

- [ ] Есть frontmatter
- [ ] Есть `name` и `description`
- [ ] Есть явный output format
- [ ] Есть ограничения
- [ ] Текст не противоречит реальному стеку проекта
- [ ] Если skill используется на AI critic loop: инструкция требует `route: "on_rework"` или `route: "on_success"` в step-summary

## 10. Рекомендуемая стратегия для нового агента

1. Скопируй ближайший пример из `docs/aidlc/flows/*`, `docs/aidlc/skills/*` или `docs/aidlc/subagents/*`.
2. Переименуй `id`, `canonical_name`, `title`, `description`.
3. Адаптируй `instruction`, `skill_refs` и при необходимости `subagent_refs` под задачу.
4. Проверь переходы и контракты артефактов.
5. Убедись, что все handlers в объектной форме и у всех циклов на `ai`/`command` нодах есть `max_loop_count`.
6. Только после этого публикуй.

Это снижает риск невалидного YAML и несовместимости с runtime.
