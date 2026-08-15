---
name: flow-yaml
description: "Авторитетная YAML-схема флоу — top-level поля, виды нод, handlers, enum'ы."
---

# flow-yaml — скилл помощника для страницы
Экраны: FLOWS, FLOW_EDITOR, FLOW_DEBUG
Назначение: Авторитетная YAML-схема флоу — top-level поля, виды нод, handlers, enum'ы. Отвечает на «какое поле и куда писать». Что отбраковывается — см. flow-validation; шаблоны в `instruction` — см. flow-freemarker.

## Top-level поля флоу
REQUIRED: `id`, `version`, `canonical_name`, `title`, `start_node_id`, `failure_node_id`, `nodes` (≥1 элемент).
Опционально: `description`, `status`, `multirepository` (default `false`), `fail_on_missing_declared_output`, `fail_on_missing_expected_mutation`, `response_schema`.
- `version` — строка (число нормализуется к строке). `canonical_name` обычно вида `id@version`.
- `start_node_id` — любая нода; `failure_node_id` — ОБЯЗАТЕЛЬНО `terminal`.
- `coding_agent` (`qwen | gigacode | claude | codex | opencode`) НЕ хранится в теле YAML-флоу и отсутствует в схеме — он задаётся в форме создания и требуется при сохранении. Не советуй прописать его в YAML.

## Дискриминатор ноды — `type`
Вид ноды задаёт поле `type`: `ai | command | human_approval | human_input | terminal`.
Legacy-алиасы (нормализуются ДО валидации): `type: executor` + `executor_kind: <kind>`, либо `type: gate` + `gate_kind: <kind>` → `type: <kind>`. В новых флоу пиши `type` напрямую.

## Enum'ы (дословно)
- NodeKind: `ai, command, human_input, human_approval, terminal` (`external_command` нормализуется в `command`).
- RoutingType: `static | dynamic` (только ai-ноды).
- TransitionName: `on_success, on_failure, on_approve, on_rework, on_submit, implicit_failure`.
- session_policy: `new_session | resume_previous_session`. scope: `project | run`. transfer_mode: `by_ref | by_value` (`by_value` только ai).
- execution_context.type: `directory_ref | file_ref | artifact_ref` (`artifact_ref` только human_input).

## Поля ноды по kind (REQUIRED / опционально)
| kind | REQUIRED | ключевые опциональные |
|---|---|---|
| `ai` | id, title, type, execution_context, routing_type | instruction (обязат. для start ai), model, skill_refs, subagent_refs, mcp_refs, retry_policy, produced_artifacts, expected_mutations, on_success, кастомные `on_*` |
| `command` | id, title, type, on_success | instruction, execution_context, command_spec, success_exit_codes, idempotent, retry_policy, produced_artifacts, expected_mutations, кастомные `on_*` |
| `human_approval` | id, title, type, execution_context, on_approve, on_rework | instruction, allowed_roles, allowed_actions, review_artifacts, produced_artifacts, expected_mutations |
| `human_input` | id, title, type, instruction, execution_context (≥1), on_submit, on_rework | input_artifact, output_artifact, allowed_roles, completion_policy, produced_artifacts, expected_mutations |
| `terminal` | id, title, type, execution_context | instruction, produced_artifacts, expected_mutations |

Вид ноды фиксирован при создании — сменить kind нельзя, только удалить и пересоздать. `on_failure` у ai/command ЗАПРЕЩЁН валидатором (unrecoverable-ошибки идут неявно в `failure_node_id` — см. flow-validation); значение `on_failure` в enum TransitionName существует только для этого неявного маршрута.

## Handlers и HandlerConfig
- `ai`/`command`: предопределённые `on_success`, `on_failure` + КАСТОМНЫЕ `on_<route>` (любой ключ `on_*` кроме системных; нужны для `routing_type: dynamic`). Поля handler: `transition` (обязат., target node id), `max_loop_count` (≥1), `session_policy`, `keep_changes`.
- `human_approval`: `on_approve`, `on_rework`. `human_input`: `on_submit`, `on_rework`. Handler гейта = ТОЛЬКО `transition` (без `max_loop_count`/`session_policy`/`keep_changes` — эти параметры задаёт рецензент в UI при rework).
- `terminal`: handlers отсутствуют.
- `routing_type`: `static` = ровно один `on_success` (поле `route` из step-summary игнорируется); `dynamic` = ≥1 route-handler — рекомендуется кастомный `on_*`, валидатор принимает также `on_success`/`on_rework` (AI выбирает ветку через `route` в step-summary — значение должно дословно совпадать с ключом handler, с префиксом `on_`).

## Переиспользуемые shapes
- execution_context entry: `type` (обязат.), `path`, `scope`, `required` (обязат.), `modifiable`, `node_id`, `transfer_mode`.
- produced_artifacts (PathRequirement): `path` (обязат.), `scope`, `required` (обязат.), `modifiable`. `modifiable: true` запрещён для ai/command.
- expected_mutations: как PathRequirement + `node_id`; `scope` только `project`; `node_id` только для glob-путей (с `*`).
- retry_policy (только ai): `{ attempts: int≥1, on_errors: [код,...] }` (оба обязательны). Канонические `on_errors`: `AGENT_EXECUTION_FAILED`, `AGENT_SESSION_RESUME_FAILED`, `NODE_VALIDATION_FAILED`.

## Специфика command
- `command_spec: { shell: bash, args: [...] }` → запускается `bash <args>`. Если `command_spec` нет — `bash -lc <instruction>`.
- `command_spec.args` передаются RAW (НЕ шаблонизируются FreeMarker). Шаблон `${...}` работает только в `instruction`. Не советуй вставлять `${...}` в `args`.
- `success_exit_codes` (массив int; default `[0]`). Несовпадение exit-code → `COMMAND_EXECUTION_FAILED`.

## Каноничный пример (validator-green, все 5 видов нод)
```yaml
id: example-flow
version: "0.1"
canonical_name: example-flow@0.1
title: "Пример: пять видов нод"
start_node_id: generate        # любая нода
failure_node_id: failed         # обязательный terminal
nodes:
  - id: generate
    title: "Сгенерировать"
    type: ai
    routing_type: static         # static = ровно один on_success
    execution_context:
      - { type: directory_ref, path: src, scope: project, required: true }
    instruction: "Сгенерируй код"
    on_success: { transition: review }
  - id: review
    title: "Ревью"
    type: human_approval
    execution_context:
      - { type: directory_ref, path: src, scope: project, required: true }
    instruction: "Проверь результат"
    allowed_roles: [FLOW_CONFIGURATOR]
    on_approve: { transition: collect_input }
    on_rework:   { transition: failed }   # handler гейта = только transition
  - id: collect_input
    title: "Ввод параметров"
    type: human_input
    instruction: "Уточни параметры"        # human_input: instruction обязателен
    execution_context:                     # жёсткий контракт human_input:
      - { type: artifact_ref, path: params.json, scope: run, required: true, modifiable: true, node_id: generate, transfer_mode: by_ref }
    produced_artifacts:                    # обязан совпадать с modifiable-множеством выше
      - { path: params.json, scope: run, required: true }
    on_submit: { transition: build }
    on_rework: { transition: failed }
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
  - id: failed
    title: "Отказ"
    type: terminal
    execution_context: []
```
Цикл/rework-loop, dynamic-routing, retry, шаблоны `${...}` — отдельные фрагменты в flow-validation и flow-freemarker.
