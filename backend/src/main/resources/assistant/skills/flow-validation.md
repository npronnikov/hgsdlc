---
name: flow-validation
description: "Что отбраковывает флоу и почему. Схема полей — см. flow-yaml; шаблоны — см. flow-freemarker."
---

# flow-validation — скилл помощника для страницы
Экраны: FLOWS, FLOW_EDITOR, FLOW_DEBUG
Назначение: Что отбраковывает флоу и почему. Схема полей — см. flow-yaml; шаблоны — см. flow-freemarker.

## Два слоя валидации
- **Problems bar** (фронтенд, `flowValidator.ts`) — live при каждом рендере, показывает ВСЕ ошибки.
- **Сохранение** (бэкенд): `FlowYamlParser.parse` (YAML + JSON-schema) → pre-checks → `FlowValidator.validate` (граф) → показывается ТОЛЬКО ПЕРВАЯ ошибка (`getFirst()`).
Расхождения front↔back: текст про `on_rework` у них разный; правило `retry_policy is allowed only for AI nodes` проверяет ТОЛЬКО фронт (`flowValidator.ts:481`) — бэкенд его не делает (для command `retry_policy` в схеме пустой объект и пропускается). Не «чини» по Problems bar то, что бэкенд пропустит.

## Структурные правила
- `node id` уникальны; `start_node_id` существует; `failure_node_id` — ОБЯЗАТЕЛЬНО `terminal`.
- Все узлы достижимы из `start_node_id` (BFS), иначе `Unreachable node: <id>`.
- Вид ноды (`type`) фиксирован при создании.

## Handlers по kind
- `on_failure` ЗАПРЕЩЁН на ai/command (executor nodes) — валидатор отбрасывает. Unrecoverable-ошибка исполнителья идёт неявно в `failure_node_id` (terminal), не через `on_failure`.
- ai `static` = ровно один `on_success`; `dynamic` = ≥1 кастомный `on_*` (имя с `on_`, не системное).
- `human_input` ОБЯЗАТЕЛЬНО `on_submit` + `on_rework`; `human_approval` — `on_approve` + `on_rework`.
- Стартовый ai-узел обязан иметь `instruction`.

## Циклы и reentry-поля
- Циклическое ребро (back-edge в графе) → `max_loop_count` ОБЯЗАТЕЛЕН; на нециклическом — ЗАПРЕЩЁН.
- `keep_changes` и `session_policy` разрешены ТОЛЬКО на циклическом переходе или `on_rework`; иначе отбраковка. (`on_rework` гейта не несёт этих полей — их задаёт рецензент в UI.)
- `session_policy`: `new_session | resume_previous_session`. `resume_previous_session` — только для AI-target с уже существующей сессией (иначе `AGENT_SESSION_RESUME_FAILED`).

## Контракты артефактов
- `human_input` `execution_context`: `type=artifact_ref`, `scope=run`, `transfer_mode=by_ref`, `node_id` обязателен, ≥1 `modifiable: true`. `produced_artifacts` обязаны ТОЧНО совпадать с modifiable-множеством (лишние/недостающие → ошибка; коллизия `path`×`node_id` → ошибка).
- `expected_mutations`: `scope` только `project`; `node_id` только для glob-путей (с `*`). Glob в ИМЕНИ файла запрещён; в каталоге — ок.
- `produced_artifacts.modifiable: true` запрещён для ai/command. `transfer_mode: by_value` — только ai.
- `multirepository: true` → все project-пути вида `alias:path`; `false` → `alias:path` запрещён, путь относительный без `..` и без ведущего `/`.

## Куда смотреть за route (step-summary)
AI dynamic выбирает ветку через поле `route` в step-summary. Источник step-summary — ПРИОРИТЕТНО файл `step-summary.json` в рутине ноды; иначе stdout-маркер `STEP_SUMMARY:` + блок ```` ```json ````. Значение `route` должно дословно совпадать с ключом handler (с `on_`). Инструкция ai-ноды должна указывать агенту ГДЕ и КАК эммитить `route`.

## Runtime-коды (при ЗАПУСКЕ, не при сохранении) → причина → фикс
| Код | Причина | Фикс |
|---|---|---|
| `TEMPLATE_SYNTAX_ERROR` | невалидный FTL | проверь `<#if>`/`<#list>` |
| `TEMPLATE_VAR_UNRESOLVED` | нет переменной без `!`-дефолта | добавь `!"default"`, упорядочь граф |
| `TRANSITION_NOT_FOUND` | AI dynamic route==null / route не среди handlers / невалидный session_policy / пустой target | объяви handler, сверь имя route, проверь target id |
| `NODE_SUMMARY_VALIDATION_FAILED` | step-summary не прошёл per-kind схему / command summary без route | приведи step-summary к схеме, добавь route |
| `MAX_LOOP_COUNT_EXCEEDED` | цикл превысил `max_loop_count` | увеличь лимит или перестрой граф |
| `COMMAND_EXECUTION_FAILED` | exit-code не в `success_exit_codes` | проверь скрипт / расширь `success_exit_codes` |
| `AGENT_SESSION_RESUME_FAILED` | `resume_previous_session` без prior AI-сессии | смени на `new_session` или обеспечь prior сессию |
| `INVALID_ROUTING_TYPE` | ai `routing_type` не static/dynamic | поставь корректный enum |

## Финальный статус run
Run COMPLETED, если финальный terminal достигнут через `on_success`/`on_approve`/`on_submit`/кастомный route; FAILED — если через `on_failure` или `implicit_failure` (или `run_give_up_requested`).
