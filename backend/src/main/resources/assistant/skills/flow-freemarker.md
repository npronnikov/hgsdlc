---
name: flow-freemarker
description: "Шаблонизация `instruction` у ai/command нод (FreeMarker 2.3.34, sandboxed)."
---

# flow-freemarker — скилл помощника для страницы
Экраны: FLOWS, FLOW_EDITOR, FLOW_DEBUG
Назначение: Шаблонизация `instruction` у ai/command нод (FreeMarker 2.3.34, sandboxed). Схема полей — см. flow-yaml; ошибки — см. flow-validation. Инструкции human-гейтов НЕ шаблонизируются.

## Когда шаблонизация срабатывает
Только если `instruction` содержит один из 5 маркеров: `${`, `<#`, `[#`, `<@`, `[@`. Иначе текст идёт как есть. Пятый маркер `[@` (квадратные скобки, macro/directive-синтаксис) часто забывают.

## Model roots (ровно три)
- `step` — map по id ноды → её последний **succeeded** `step_summary` (то, что записала нода-источник: обычно `verdict`, `rework_instruction`, `route`, `actions`, `ticket`). Ноды без summary в map не попадают. id с дефисом — через скобки: `${step["my-node"].field}`.
- `run` — `id` (строка UUID), `flow` (= canonical_name), `target_branch`, `feature_request`, `created_by`.
- `env` — распарсенный `environment_json` run (map); ключи = переменные окружения, напр. `${env.ticket}`. Пустой map, если JSON отсутствует/невалиден.

## Чтение upstream-результата
`${step.prev_node_id.field}`, где `prev_node_id` — id уже succeeded ноды, `field` — ключ из её step_summary. Условия и дефолты:
```ftl
<#if step.ai_review.verdict == "rework">
  ${step.ai_review.rework_instruction!"(empty)"}
</#if>
```
Порядок графа важен: ссылка на ещё не выполненную ноду/поле → `TEMPLATE_VAR_UNRESOLVED`. Веди пользователя располагать ссылающиеся ноды после источников.

## Дефолты против TEMPLATE_VAR_UNRESOLVED
Всегда защищай переменные: `${step.x.field!"default"}` или `${step.x.field!""}`; проверяй наличие через `??` и `?has_content`. Иначе неразрешённая переменная падает с ошибкой (fail-hard, без fallback на raw-текст).

## Sandbox-границы
- `?api` выключен; class resolution запрещён (`?new`, `object_constructor`, статический доступ) — произвольный код и вызовы API невозможны.
- `<#list missingVar as x>` падает вместо empty-loop (строгий режим). Перечисляй только существующие коллекции.
- Доступ только к `step`, `run`, `env` — ничего за их пределами нет.

## Коды ошибок (обе fail-hard, retryable=false)
- `TEMPLATE_SYNTAX_ERROR` — невалидный FTL (незакрытый `<#if>`, и т.п.).
- `TEMPLATE_VAR_UNRESOLVED` — ссылка на отсутствующую переменную без `!`-дефолта.
Рендер мутирует `instruction` in-place; при ошибке нода падает, raw-текст не подставляется. `command_spec.args` FreeMarker'ом НЕ обрабатываются (только `instruction`).
