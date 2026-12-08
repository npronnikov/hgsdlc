---
name: flow-validation
description: "Что отбраковывает флоу и почему. Схема полей и шаблоны — см. flow-yaml."
---

# flow-validation — скилл помощника для страницы
Экраны: FLOWS, FLOW_EDITOR
Назначение: Что отбраковывает флоу и почему. Схема полей и шаблоны — см. flow-yaml.

## Два слоя валидации
- **Problems bar** (фронтенд, `flowValidator.ts`) — live при каждом рендере, показывает ВСЕ ошибки.
- **Сохранение** (бэкенд): `FlowYamlParser.parse` (YAML + JSON-schema) → pre-checks → `FlowValidator.validate` (граф) → показывается ТОЛЬКО ПЕРВАЯ ошибка (`getFirst()`).
Расхождения front↔back: текст про `on_rework` у них разный; правило `retry_policy is allowed only for AI nodes` проверяет ТОЛЬКО фронт — бэкенд его не делает (для command `retry_policy` в схеме пустой объект и пропускается). Не «чини» по Problems bar то, что бэкенд пропустит.

## Структурные правила
- `node id` уникальны; `start_node_id` существует; `failure_node_id` — ОБЯЗАТЕЛЬНО `terminal`.
- Все узлы, кроме терминала `failure_node_id`, достижимы из `start_node_id` по явным переходам (BFS), иначе `Unreachable node: <id>`. Терминал отказа достижим через неявный runtime-переход.
- Вид ноды (`type`) фиксирован при создании.
- Target каждого handler (включая кастомные `on_*`) обязан существовать — проверяется при сохранении: `Transition target not found for <route> on node: <nodeId> -> <target>`.

## Handlers по kind
- `on_failure` ЗАПРЕЩЁН на ai/command (executor nodes) — валидатор отбрасывает. Unrecoverable-ошибка исполнителья идёт неявно в `failure_node_id` (terminal), не через `on_failure`.
- ai `static` = ровно один `on_success`; `dynamic` = ≥1 route-handler: рекомендуются кастомные `on_*` (имя с `on_`, не системное), но `on_success`/`on_rework` тоже удовлетворяют и фронт, и бэк.
- `human_input` ОБЯЗАТЕЛЬНО `on_submit` + `on_rework`; `human_approval` — `on_approve` + `on_rework`.
- `on_rework` ГЕЙТА обязан вести в `ai`- или `command`-ноду. Rework — это возврат к уже выполненной ноде (к её checkpoint'у), а не ветка «нет»: цель `terminal`/гейт отбраковывается на публикации («gate on_rework must target an ai or command node»). Развилку «да/нет» вперёд собирай на `on_approve`/`on_submit`, а не на `on_rework`.
- Стартовый ai-узел обязан иметь `instruction`.
- Блок `clarification` допустим у AI-ноды. `enabled` должен быть boolean, `assignee`, если указан, — строковый ID командной роли. `type: ai_clarification` даёт ошибку неизвестного типа.

## Циклы и reentry-поля
- `max_loop_count` обязателен только на циклических рёбрах executor-нод (ai/command); на нециклическом — ЗАПРЕЩЁН. Цикл через гейт (`on_rework: transition: <ai-продюсер>`) валиден БЕЗ `max_loop_count` — handler гейта нести его не может (схема: только transition — любое лишнее поле роняет СОХРАНЕНИЕ, а не игнорируется), лимит итераций задаёт рецензент. Если back-edge — `on_success` отдельного ai-фиксера, лимит вешается там.
- `keep_changes` и `session_policy` разрешены ТОЛЬКО на циклическом переходе или `on_rework`; иначе отбраковка. У executor `on_rework` (ai/command) `keep_changes` + `session_policy` ОБЯЗАТЕЛЬНЫ; у `on_rework` гейта — только transition (параметры задаёт рецензент в UI).
- `session_policy`: `new_session | resume_previous_session`. `resume_previous_session` — только для AI-target с уже существующей сессией (иначе `AGENT_SESSION_RESUME_FAILED`).

## Контракты артефактов
- `human_input` `execution_context`: `type=artifact_ref`, `scope=run`, `transfer_mode=by_ref`, `node_id` обязателен, ≥1 `modifiable: true`. `produced_artifacts` обязаны ТОЧНО совпадать с modifiable-множеством (лишние/недостающие → ошибка; коллизия `path`×`node_id` → ошибка). Modifiable-артефакт обязан приходить от ПРЯМОГО предшественника, объявившего его в `produced_artifacts`; гейт БЕЗ предшественников (напр. стартовый) — всегда ошибка валидации: submit гейта требует ≥1 modifiable-артефакта, а без предшественников resolver всегда даёт пустой набор («human_input without predecessor nodes cannot be submitted at runtime»); согласование artifact_ref↔produced проверяется только у human_input — рассинхрон у ai-нод ловится лишь в рантайме (`MISSING_EXECUTION_CONTEXT`).
- `expected_mutations`: `scope` только `project`; `node_id` только для glob-путей (с `*`). Glob в ИМЕНИ файла запрещён; в каталоге — ок.
- `produced_artifacts.modifiable: true` запрещён для ai/command. `transfer_mode: by_value` — только ai.
- `step-summary.json` в корне попытки зарезервирован runtime. `produced_artifacts` с `scope: run` отклоняет точный путь и glob, который захватывает этот файл. Одноимённый файл в подкаталоге или репозитории допустим.
- `multirepository: true` → все project-пути вида `alias:path`; `false` → `alias:path` запрещён, путь относительный без `..` и без ведущего `/`.

## Куда смотреть за route (step-summary)
AI dynamic выбирает ветку через поле `route` в `step-summary.json` в каталоге текущей попытки. Если файла нет, обычный итог можно вернуть в stdout после маркера `STEP_SUMMARY:` в блоке ```` ```json ````. Значение `route` должно дословно совпадать с ключом handler (с `on_`).
- Обязательные поля AI-итога — `step_id` (string), `attempt` (int≥1), `status` (string), `actions` (массив string). При завершении dynamic также обязателен `route`.
- Если уточнения доступны, агент записывает `status: needs_input` и объект `clarification.form` (`human-form` версии `1`) в свежий `step-summary.json` с ID ноды и номером текущей попытки. Runtime подставляет путь и шаблон автоматически. Проверки обязательных выходов и маршрута выполняются при финальном `done`.
- Максимальный размер обычного AI-итога — 1,5 МиБ. Для `needs_input` со встроенной формой предел составляет 3 МиБ.

## Runtime-коды (при ЗАПУСКЕ, не при сохранении) → причина → фикс
| Код | Причина | Фикс |
|---|---|---|
| `TEMPLATE_SYNTAX_ERROR` | невалидный FTL | проверь `<#if>`/`<#list>` |
| `TEMPLATE_VAR_UNRESOLVED` | нет переменной без `!`-дефолта | добавь `!"default"`, упорядочь граф |
| `TRANSITION_NOT_FOUND` | AI dynamic route==null / route не среди handlers / невалидный session_policy / пустой target | объяви handler, сверь имя route, проверь target id |
| `NODE_SUMMARY_VALIDATION_FAILED` | step-summary не прошёл per-kind схему / command summary без route | приведи step-summary к схеме, добавь route |
| `AI_CLARIFICATION_INVALID` | отсутствующая или невалидная форма, неверная попытка, запрос только в stdout или уточнения выключены | сверь доступность уточнений и запиши встроенную форму в `step-summary.json` текущей попытки |
| `MAX_LOOP_COUNT_EXCEEDED` | SUCCEEDED-прогоны ноды превысили `max_loop_count` (`3` → 4-й проход роняет цикл) | увеличь лимит; run идёт implicit failure в `failure_node_id` |
| `COMMAND_EXECUTION_FAILED` | exit-code не в `success_exit_codes` | проверь скрипт / расширь `success_exit_codes` |
| `AGENT_SESSION_RESUME_FAILED` | `resume_previous_session` без prior AI-сессии | смени на `new_session` или обеспечь prior сессию |
| `INVALID_ROUTING_TYPE` | ai `routing_type` не static/dynamic | поставь корректный enum |
- `NODE_VALIDATION_FAILED` — required `produced_artifacts`/`expected_mutations` не найдены при `fail_on_*=true` (или run-артефакт не изменился при keep-rework). Retryable: `retry_policy.on_errors: [NODE_VALIDATION_FAILED]` — штатный компаньон guard'ов, даёт агенту повторные попытки закрыть контракт.
- `MISSING_EXECUTION_CONTEXT` — required `artifact_ref` не резолвится: источник не выполнился/не записал артефакт, glob пуст или неоднозначен. Non-retryable; сверь `node_id`+glob с produced_artifacts продюсера.

## Финальный статус run
Run COMPLETED, если финальный terminal достигнут через `on_success`/`on_approve`/`on_submit`/кастомный route; FAILED — если через `on_failure` или `implicit_failure` (или `run_give_up_requested`).
- Один terminal может обслуживать и happy-end, и сток отказов (`failure_node_id` = terminal успешной цепочки) — легально и экономит ноду; статус различается только типом перехода.
- Легаси-материалы рядом с флоу (README, старые выгрузки) могут описывать `on_failure` у ai-нод или `coding_agent`/`user_request` в YAML — верь YAML-схеме и валидатору, не копируй.
- Легаси `rule_refs` в заголовке флоу выпилен из схемы и молча игнорируется — правила так больше не доставляются: глобальные конвенции — Project Rules проекта, локальные инструкции ноды — `skill_refs` (ai).
