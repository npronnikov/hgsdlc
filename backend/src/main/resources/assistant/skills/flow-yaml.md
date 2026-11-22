---
name: flow-yaml
description: "Авторитетная YAML-схема флоу — top-level поля, виды нод, handlers, enum'ы."
---

# flow-yaml — скилл помощника для страницы
Экраны: FLOWS, FLOW_EDITOR
Назначение: Авторитетная YAML-схема флоу — top-level поля, виды нод, handlers, enum'ы, шаблонизация `instruction`. Отвечает на «какое поле и куда писать». Что отбраковывается — см. flow-validation.

## Top-level поля флоу
REQUIRED: `id`, `version`, `canonical_name`, `title`, `start_node_id`, `failure_node_id`, `nodes` (≥1 элемент).
Опционально: `description`, `status`, `multirepository` (default `false`), `fail_on_missing_declared_output`, `fail_on_missing_expected_mutation`, `response_schema`.
- `version` — строка (число нормализуется к строке). `canonical_name` обычно вида `id@version`.
- `start_node_id` — любая нода; `failure_node_id` — ОБЯЗАТЕЛЬНО `terminal`.
- `coding_agent` (`qwen | gigacode | claude | codex | opencode`) НЕ хранится в теле YAML-флоу и отсутствует в схеме — он задаётся в форме создания и требуется при сохранении. Не советуй прописать его в YAML. Если он уже в теле (импорт) — Save молча перезапишет значением из формы, чистить не нужно.
- Project Rules проекта рантайм сам подмешивает каждому AI-запуску как файл правил (`claude`→`CLAUDE.md`, `qwen`→`QWEN.md`, `gigacode`→`GIGACODE.md`, `codex`/`opencode`→`AGENTS.md`) — конвенции проекта уже в промпте агента, не дублируй их в instruction.
- Guards (оба default `true`): `fail_on_missing_declared_output: true` + required-артефакт не создан → нода падает `NODE_VALIDATION_FAILED`; `fail_on_missing_expected_mutation: false` → только audit-запись, run идёт дальше. Рабочая пара ai-флоу: output строгий / мутации мягкие (область изменений непредсказуема).
- `failure_node_id` может указывать на тот же terminal, что и успешное завершение, — статус run определяет тип перехода, не нода.

## Дискриминатор ноды — `type`
Вид ноды задаёт поле `type`: `ai | command | human_approval | human_input | terminal`.
Legacy-алиасы (нормализуются ДО валидации): `type: executor` + `executor_kind: <kind>`, либо `type: gate` + `gate_kind: <kind>` → `type: <kind>`. В новых флоу пиши `type` напрямую.

## Enum'ы (дословно)
- NodeKind: `ai, command, human_input, human_approval, terminal`. Легаси `external_command` существует только в старых снапшотах БД (рантайм нормализует его в `command`); YAML-парсер `external_command` НЕ принимает — в флоу пиши `command`.
- RoutingType: `static | dynamic` (только ai-ноды).
- TransitionName: `on_success, on_failure, on_approve, on_rework, on_submit, implicit_failure`.
- session_policy: `new_session | resume_previous_session`. scope: `project | run`. transfer_mode: `by_ref | by_value` (`by_value` только ai).
- execution_context.type: `directory_ref | file_ref | artifact_ref` — все три допустимы на любом kind; наоборот, `human_input` поддерживает ТОЛЬКО `artifact_ref`. artifact_ref — основной механизм передачи результатов нода→нода.
- by_value инлайнится в промпт с ОБЩИМ бюджетом ~16384 токенов на ноду; при превышении все by_value-кандидаты тихо (log.warn) падают в by_ref — крупные артефакты держи by_ref.

## Поля ноды по kind (REQUIRED / опционально)
| kind | REQUIRED | ключевые опциональные |
|---|---|---|
| `ai` | id, title, type, execution_context, routing_type | instruction (обязат. для start ai), model, clarification, skill_refs, subagent_refs, mcp_refs, retry_policy, produced_artifacts, expected_mutations, on_success, кастомные `on_*` |
| `command` | id, title, type, on_success | instruction, execution_context, command_spec, success_exit_codes, idempotent, retry_policy, produced_artifacts, expected_mutations, кастомные `on_*` |
| `human_approval` | id, title, type, execution_context, on_approve, on_rework | instruction, assignee, reviewers, allowed_actions, review_artifacts, produced_artifacts, expected_mutations |
| `human_input` | id, title, type, instruction, execution_context (≥1), on_submit, on_rework | input_artifact, output_artifact, allowed_roles, completion_policy, produced_artifacts, expected_mutations |
| `terminal` | id, title, type, execution_context | instruction, produced_artifacts, expected_mutations |

Вид ноды фиксирован при создании — сменить kind нельзя, только удалить и пересоздать. `on_failure` у ai/command ЗАПРЕЩЁН валидатором (unrecoverable-ошибки идут неявно в `failure_node_id` — см. flow-validation); значение `on_failure` в enum TransitionName существует только для этого неявного маршрута.

Human approval: явный `assignee` — одна точная роль из PRODUCT_OWNER, TEAM_MEMBER, DEV, QA, SA. При отсутствии `assignee` доступны TEAM_MEMBER, DEV, QA и SA; явный TEAM_MEMBER не включает новые роли. `reviewers` — необязательный непустой массив уникальных ролей без явного assignee (без TEAM_MEMBER при отсутствующем assignee); регистр нормализуется. Старое `allowed_roles` запрещено, включая null/пустой массив. Human input использует `allowed_roles`; отсутствующий или пустой список разрешает TEAM_MEMBER, DEV, QA и SA.

## Handlers и HandlerConfig
- `ai`/`command`: предопределённые `on_success`, `on_failure` + КАСТОМНЫЕ `on_<route>` (любой ключ `on_*` кроме системных; нужны для `routing_type: dynamic`). Поля handler: `transition` (обязат., target node id), `max_loop_count` (≥1), `session_policy`, `keep_changes`.
- `human_approval`: `on_approve`, `on_rework`. `human_input`: `on_submit`, `on_rework`. Handler гейта = ТОЛЬКО `transition` (без `max_loop_count`/`session_policy`/`keep_changes` — эти параметры задаёт рецензент в UI при rework).
- `terminal`: handlers отсутствуют.
- `routing_type`: `static` = ровно один `on_success` (поле `route` из step-summary игнорируется); `dynamic` = ≥1 route-handler — рекомендуется кастомный `on_*`, валидатор принимает также `on_success`/`on_rework` (AI выбирает ветку через `route` в step-summary — значение должно дословно совпадать с ключом handler, с префиксом `on_`).
- Handler — только объект `{ transition: <id> }`: строковая форма `on_success: node-id` и посторонние ключи внутри handler'а (легаси `max_rework_iterations`, `next_node`, `allow_retry`, опечатки) отбраковываются JSON-схемой ноды при сохранении.

## Переиспользуемые shapes
- `clarification` (только `type: ai`) включает запросы к человеку из текущей AI-попытки. Для назначения владельцу продукта добавь `clarification: { enabled: true, assignee: PRODUCT_OWNER }`.
  `enabled` — обязательное булево поле блока. `assignee` — необязательная командная роль из `team_roles` серверного каталога. При отсутствии роли отвечают `TEAM_MEMBER`, `DEV`, `QA`, `SA`. Явный `TEAM_MEMBER` требует точного совпадения. При `require_po_gates_only` нужен явный `PRODUCT_OWNER`. `skip_all_gates` отключает уточнения. Runtime добавляет протокол формы в промпт автоматически, в том числе при пустых `skill_refs`. `ai_clarification` — вид гейта в Run. В графе используется исходная AI-нода с её прежними переходами.
- execution_context entry: `type` (обязат.), `path`, `scope`, `required` (обязат.), `modifiable`, `node_id`, `transfer_mode`.
- produced_artifacts (PathRequirement): `path` (обязат.), `scope`, `required` (обязат.), `modifiable`. `modifiable: true` запрещён для ai/command.
- expected_mutations: как PathRequirement + `node_id`; `scope` только `project`; `node_id` только для glob-путей (с `*`).
- retry_policy (только ai): `{ attempts: int≥1, on_errors: [код,...] }` (оба обязательны). `attempts` — ДОПОЛНИТЕЛЬНЫЕ повторы после первого фейла (3 ⇒ до 4 запусков); ошибка не из `on_errors` или исчерпание лимита → implicit failure в `failure_node_id`. Канонические `on_errors`: `AGENT_EXECUTION_FAILED`, `AGENT_SESSION_RESUME_FAILED`, `NODE_VALIDATION_FAILED`.
- Артефактная шина нода→нода (главный механизм многостадийных пайплайнов):
```text
produced_artifacts:              # продюсер объявляет
  - { scope: run, path: proposal.md, required: true, modifiable: false }
execution_context:               # потребитель (ai или гейт) ссылается
  - { type: artifact_ref, node_id: ai-propose, path: proposal.md,
      scope: run, required: true, modifiable: false, transfer_mode: by_ref }
```
- run-scope резолвится в последнюю succeeded-попытку источника; `node_id` может указывать и на human-гейт (его submitted-артефакт); источник не обязан быть прямым предшественником (кроме human_input). `scope: project` у artifact_ref легален: с `node_id` резолвятся ТОЛЬКО файлы, записанные этой нодой как PRODUCED за окно её последней succeeded-попытки (наличия в репо недостаточно); без `node_id` — просто glob по репо.
- Glob в сегменте-КАТАЛОГЕ разрешён не только у expected_mutations, но и в `produced_artifacts`/`artifact_ref` (когда имя каталога агент выбирает в рантайме); потребитель повторяет ТОТ ЖЕ glob + `node_id` — рантайм требует ровно одного совпадения, иначе `MISSING_EXECUTION_CONTEXT`.
- Многофайловый glob (напр. `specs/*/spec.md`) как artifact_ref не резолвится (мультисовпадение → `MISSING_EXECUTION_CONTEXT`): продюсер дополнительно эмитит индекс-артефакт (`specs-index.md`), потребитель ссылается на него как на единственный scalar-вход; сами файлы остаются в `produced_artifacts` для аудита.
- `required: false` у artifact_ref — опциональный вход: отсутствующий файл молча пропускается (loop-carried контекст — артефакт появляется со 2-й итерации цикла).
- `skill_refs`/`subagent_refs`/`mcp_refs` (только ai): формат `canonical_name@version`, напр. `my-skill@1.0`. Каталог проверяется ТОЛЬКО на publish (PUBLISHED+ACTIVE, coding_agent записи == агент флоу) — и для `skill_refs`, и для `subagent_refs`; драфт с битой ссылкой сохраняется молча. Неопубликованную запись в пикере выбрать МОЖНО (помечена «черновик») — это штатный способ обкатать её на прогоне до публикации; публикацию такого флоу бэкенд отклонит («Referenced skills/subagents not published»).
- `execution_context: []` на ai/гейте — валидный analysis-режим (агент видит весь workspace, вход через `${run.feature_request}`); REQUIRED = поле присутствует, не «список непуст».

## Специфика command
- `command_spec: { shell: bash, args: [...] }` → запускается `bash <args>`. Если `command_spec` нет — `bash -lc <instruction>`.
- `command_spec.args` передаются RAW (НЕ шаблонизируются FreeMarker). Шаблон `${...}` работает только в `instruction`. Не советуй вставлять `${...}` в `args`.
- `success_exit_codes` (массив int; default `[0]`). Несовпадение exit-code → `COMMAND_EXECUTION_FAILED`.
- Вывел step-summary на command-ноде — `route` в нём ОБЯЗАТЕЛЕН, иначе `NODE_SUMMARY_VALIDATION_FAILED`; нода совсем без summary идёт по `on_success`. Практика боевых флоу — всегда выводить summary с route. Канонический вывод: маркер `STEP_SUMMARY:` + ```json-блок (quoted-heredoc `cat <<'EOF'`) — FTL рендерится до bash, так что `${(env.x!"default")?json_string}` внутри heredoc работает.
- command тоже роутится по `route` в любой объявленный handler (кастомные `on_*` валидны), `routing_type` для command — no-op.

## Шаблонизация instruction (FreeMarker 2.3.34, sandboxed)
- Срабатывает только если `instruction` содержит один из 5 маркеров: `${`, `<#`, `[#`, `<@`, `[@`. Иначе текст идёт как есть; маркер `[@` (macro/directive в квадратных скобках) часто забывают. Инструкции human-гейтов НЕ шаблонизируются; `command_spec.args` — тоже (см. «Специфика command»).
- Model roots (ровно три):
  - `step` — map по id ноды → её последний **succeeded** `step_summary` (то, что записала нода-источник: обычно `verdict`, `rework_instruction`, `route`, `actions`, `ticket`). Ноды без summary в map не попадают. id с дефисом — через скобки: `${step["my-node"].field}`.
  - `run` — `id` (строка UUID), `flow` (= canonical_name), `target_branch`, `feature_request`, `created_by`.
  - `env` — распарсенный `environment_json` run (map); ключи = переменные окружения, напр. `${env.ticket}`. Пустой map, если JSON отсутствует/невалиден.
- `run.feature_request` в промпт AI-ноды автоматически НЕ подмешивается — стартовая нода видит исходный запрос только через явный шаблон (null-safe, скобки обязательны):
```ftl
<#if (run.feature_request)?? && run.feature_request?has_content>
Запрос пользователя:
${run.feature_request}
</#if>
```
- Чтение upstream-результата: `${step.prev_node_id.field}`, где `field` — ключ из step_summary источника. Условия и дефолты:
```ftl
<#if step.ai_review.verdict == "rework">
  ${step.ai_review.rework_instruction!"(empty)"}
</#if>
```
  Порядок графа важен: ссылка на ещё не выполненную ноду/поле → `TEMPLATE_VAR_UNRESOLVED`. Веди пользователя располагать ссылающиеся ноды после источников.
- Всегда защищай переменные: `${step.x.field!"default"}` или `${step.x.field!""}`; проверяй наличие через `??` и `?has_content`. Иначе неразрешённая переменная падает (fail-hard, без fallback на raw-текст). Дефолт на ноду целиком — пустая MAP (до первого прохождения гейта ключа в `step` нет вообще): `<#assign g = step["gate-id"]!{} />`; boolean-дефолт — `(g.keep_changes!false)`. `?json_string` экранирует значение для JSON — обязателен при сборке step-summary/JSON из `${run...}`/`${env...}`, иначе кавычки и переводы строк ломают JSON.
- Инструкция, переживающая rework: гейт при rework кладёт в свой step-summary `rework_instruction`, `keep_changes`, `session_policy`, `decision` — они читаются шаблоном. Одна нода обслуживает и первый проход, и реворк (главный паттерн боевых флоу):
```ftl
<#assign approval = step["approve-architecture"]!{} />
<#if approval.rework_instruction?has_content && (approval.keep_changes!false)>
Исправь артефакт по замечанию: ${approval.rework_instruction}
<#else>
Свежая инструкция первого прохода.
</#if>
```
  `keep_changes: true` — изменения пережили loop-back, давай короткую дельту-инструкцию; `false` — был откат, повторяй полную; значение выбирает рецензент в UI. Ветвление по dynamic-ревьюеру — тот же приём через `step["ai-review"].route`.
- Sandbox-границы: `?api` выключен; class resolution запрещён (`?new`, `object_constructor`, статический доступ) — произвольный код и вызовы API невозможны. `<#list missingVar as x>` падает вместо empty-loop (строгий режим) — перечисляй только существующие коллекции. Доступ только к `step`, `run`, `env`.
- Ошибки рендера (`TEMPLATE_SYNTAX_ERROR`, `TEMPLATE_VAR_UNRESOLVED`; обе fail-hard, retryable=false) — в таблице runtime-кодов flow-validation. Рендер мутирует `instruction` in-place: при ошибке нода падает, raw-текст не подставляется.

## Каноничный пример (validator-green, все 5 видов нод)
```yaml
id: example-flow
version: "0.1"
canonical_name: example-flow@0.1
title: "Пример: пять видов нод"
start_node_id: generate        # любая нода
failure_node_id: finish         # обязательный terminal; обычно тот же, что и штатный конец —
                                # отдельной ноды-«отказа» не сделать: executor запрещает on_failure,
                                # а гейт не может вести on_rework в terminal
nodes:
  - id: generate
    title: "Сгенерировать"
    type: ai
    routing_type: static         # static = ровно один on_success
    execution_context:
      - { type: directory_ref, path: src, scope: project, required: true }
    instruction: "Сгенерируй код"
    produced_artifacts:          # продюсер артефакта, который правит human_input ниже
      - { path: params.json, scope: run, required: true }
    on_success: { transition: collect_input }
  - id: collect_input
    title: "Ввод параметров"
    type: human_input
    instruction: "Уточни параметры"        # human_input: instruction обязателен
    execution_context:                     # жёсткий контракт human_input: modifiable-ref
      - { type: artifact_ref, path: params.json, scope: run, required: true, modifiable: true, node_id: generate, transfer_mode: by_ref }
    produced_artifacts:                    # обязан совпадать с modifiable-множеством выше
      - { path: params.json, scope: run, required: true }
    on_submit: { transition: review }
    on_rework: { transition: generate }    # цель rework — ai/command-нода, к которой откатываемся
  - id: review
    title: "Ревью"
    type: human_approval
    execution_context:
      - { type: directory_ref, path: src, scope: project, required: true }
    instruction: "Проверь результат"
    assignee: TEAM_MEMBER
    on_approve: { transition: build }
    on_rework:   { transition: generate }  # handler гейта = только transition; не terminal
  - id: build
    title: "Сборка"
    type: command
    on_success: { transition: finish }     # command: on_success обязателен
    command_spec: { shell: bash, args: ["build.sh"] }
    success_exit_codes: [0]
  - id: finish
    title: "Готово"
    type: terminal
    execution_context: []
```
Цикл/rework-loop, dynamic-routing, retry — отдельные фрагменты здесь и в flow-validation; шаблоны `${...}` — раздел «Шаблонизация instruction» выше.

## Dynamic ai-нода: critic loop (writer→critic→writer)
```yaml
- id: ai-critic
  title: "AI Critic"
  type: ai
  routing_type: dynamic
  execution_context: []
  instruction: |
    Проведи ревью результата writer-ноды. Сохрани step-summary.json:
    route: "on_rework" — есть замечания (плюс rework_instruction), "on_success" — принято.
  on_success: { transition: done }
  on_rework: { transition: ai-write, max_loop_count: 3, keep_changes: true, session_policy: resume_previous_session }
```
- `route` и `rework_instruction` из step-summary критика доставляются writer'у при revisit (гейт не нужен); writer читает замечание шаблоном `${step["ai-critic"].rework_instruction!""}`.
