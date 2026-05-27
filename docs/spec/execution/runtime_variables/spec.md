# Спецификация: Runtime-переменные в инструкциях нод

## 1. Цель

Описать механизм шаблонизации инструкций (`instruction`) для AI-нод:

1. Какие переменные доступны в момент рендеринга.
2. Откуда они берутся и как заполняются.
3. Правила доступности — какие ноды попадают в контекст.
4. Примеры использования в YAML-флоу.

## 2. Термины

1. **Instruction template**: текстовое поле `instruction` в AI-ноде; может содержать FreeMarker-выражения.
2. **Template model**: объект `Map<String, Object>`, передаваемый в FreeMarker при рендеринге.
3. **Step summary**: JSON-объект, который нода записывает по завершении; становится значением `step[<nodeId>]` в шаблоне.
4. **FreeMarker**: движок шаблонизации (v2.3.34), используемый для рендеринга инструкций.

## 3. Структура template model

Template model содержит три корневых объекта:

```
step   — Map<String, Object>   — итоги завершённых нод текущего run-а
run    — Map<String, Object>   — атрибуты текущего run-а
env    — Map<String, Object>   — пользовательские переменные запуска run-а
```

### 3.1 Объект `run`

| Ключ             | Тип    | Источник                          |
|------------------|--------|-----------------------------------|
| `run.id`         | String | `RunEntity.id` (UUID → String)    |
| `run.flow`       | String | `RunEntity.flowCanonicalName`     |
| `run.target_branch` | String | `RunEntity.targetBranch`       |
| `run.feature_request` | String | `RunEntity.featureRequest`  |
| `run.created_by` | String | `RunEntity.createdBy`             |

Всего **5 полей**. Список фиксирован — `StepContextResolver.buildRunModel()`.

### 3.2 Объект `step`

`step` — это Map, где ключ — `nodeId` ноды, значение — её step summary (разобранный из JSON в `Map<String, Object>`).

```
step["<nodeId>"].<field>
```

Пример: `step["human-clarify-intent"].rework_instruction`

**Правила заполнения:**
1. В `step` попадают только ноды со статусом `SUCCEEDED`.
2. Среди нескольких успешных попыток берётся последняя (сортировка по `attemptNo DESC`).
3. Нода без `stepSummaryJson` или с невалидным JSON в `step` не появляется.
4. Заполняются все ноды flow-графа — не только предшественники текущей ноды.

### 3.3 Объект `env`

`env` — это Map пользовательских переменных, переданных при запуске run-а (`/api/runs` или `/api/external/v1/runs/launch`) и сохранённых в `runs.environment_json`.

Правила:
1. Если `environment_json` пустой или отсутствует — `env` равен пустому объекту `{}`.
2. Ключи доступны напрямую в шаблоне: `env.ticket`, `env["team"]`.
3. Значения прокидываются как есть (JSON-объект без служебных полей).

## 4. Поля step summary по типу ноды

### 4.1 AI-нода (`type: ai`)

Обязательные поля:

| Поле       | Тип      | Значение                             |
|------------|----------|--------------------------------------|
| `step_id`  | String   | id ноды                              |
| `attempt`  | Integer  | номер попытки (≥ 1)                  |
| `status`   | String   | строка статуса (например `"done"`)   |
| `actions`  | String[] | список выполненных действий           |

Необязательные:

| Поле    | Тип    | Значение                                   |
|---------|--------|--------------------------------------------|
| `route` | String | имя перехода (`on_success`, `on_rework`, …) |

AI-нода записывает step summary сама — либо в файл `step-summary.json` в рабочей директории ноды, либо в stdout строкой `STEP_SUMMARY:<json>`. Поле `additionalProperties: true` — AI может добавить любые кастомные ключи, и они будут доступны в шаблоне.

### 4.2 Command-нода (`type: command`)

| Поле        | Тип      | Значение            |
|-------------|----------|---------------------|
| `step_id`   | String   | id ноды             |
| `attempt`   | Integer  | номер попытки       |
| `status`    | String   | статус              |
| `route`     | String   | имя перехода        |
| `exit_code` | Integer  | код возврата команды |
| `actions`   | String[] | выполненные действия |

Источник summary — аналогично AI-ноде: файл или stdout.

### 4.3 Human Input Gate (`type: human_input`)

Обязательные поля:

| Поле               | Тип      | Всегда | Значение                             |
|--------------------|----------|--------|--------------------------------------|
| `step_id`          | String   | ✓      | id ноды                              |
| `attempt`          | Integer  | ✓      | номер попытки                        |
| `status`           | String   | ✓      | `"done"`                             |
| `route`            | String   | ✓      | `"on_submit"` или `"on_rework"`      |
| `actions`          | String[] | ✓      | `["user_submitted_input"]` / `["user_requested_rework"]` |

Необязательные:

| Поле                 | Тип     | Когда присутствует           |
|----------------------|---------|------------------------------|
| `decision`           | String  | всегда (`"submit"` / `"rework"`) |
| `comment`            | String  | если пользователь оставил    |
| `keep_changes`       | Boolean | **обязательно** при `on_rework` |
| `session_policy`     | String  | **обязательно** при `on_rework` |
| `rework_instruction` | String  | если пользователь написал    |

Источник: `GateStepSummaryBuilder.buildGateSubmitStepSummary()` / `buildGateReworkStepSummary()`.

### 4.4 Human Approval Gate (`type: human_approval`)

Поля идентичны Human Input Gate, за исключением:

| Поле      | Значения                        |
|-----------|---------------------------------|
| `route`   | `"on_approve"` или `"on_rework"` |
| `decision`| `"approve"` или `"rework"`       |
| `actions` | `["user_approved"]` / `["user_requested_rework"]` |

## 5. Механизм рендеринга

### 5.1 Цепочка вызовов

```
AiNodeExecutionService.renderAiNodeInstructionTemplate()
  └─ StepContextResolver.resolve(run, flowModel)      → Map<String, Object>
  └─ InstructionTemplateRenderer.renderInstruction()  → String
```

1. `StepContextResolver` делает запрос к БД: для каждой ноды flow ищет последнюю успешную `NodeExecutionEntity` и парсит её `stepSummaryJson`.
2. Собирает `{ "step": {...}, "run": {...}, "env": {...} }` и отдаёт в renderer.
3. `InstructionTemplateRenderer` проверяет наличие FreeMarker-синтаксиса (`${`, `<#`, `[#`, `<@`, `[@`). Если синтакс отсутствует — инструкция возвращается as-is без рендеринга.
4. При ошибке рендеринга бросается `TemplateRenderException` с одним из двух кодов:
   - `TEMPLATE_SYNTAX_ERROR` — синтаксическая ошибка шаблона
   - `TEMPLATE_VAR_UNRESOLVED` — обращение к несуществующей переменной

### 5.2 Конфигурация FreeMarker

- `setAPIBuiltinEnabled(false)` — запрещены `?api` вызовы
- `setNewBuiltinClassResolver(ALLOWS_NOTHING_RESOLVER)` — нельзя создавать классы
- `setFallbackOnNullLoopVariable(false)` — null в цикле не подменяется тихо
- `setTemplateExceptionHandler(RETHROW_HANDLER)` — ошибки пробрасываются наверх

## 6. Источники step summary для AI/Command нод

Рантайм ищет step summary в следующем порядке:

1. **Файл**: `<workspace>/<runId>/<nodeId>/<attemptNo>/step-summary.json`
   Агент создаёт этот файл по завершении работы.
2. **Stdout**: последнее вхождение строки вида:
   ```
   STEP_SUMMARY:{"step_id":"...","attempt":1,...}
   ```
   Всё после `STEP_SUMMARY:` до конца строки парсится как JSON.

Файл имеет приоритет над stdout.

## 7. Количество доступных переменных

| Пространство | Переменных | Примечание                                |
|--------------|-----------|-------------------------------------------|
| `run.*`      | 5 (фикс.) | id, flow, target_branch, feature_request, created_by |
| `step[*].*`  | переменно | зависит от количества нод в flow и их типов |

Каждая нода в `step` содержит от 4 (AI) до 8+ (gate с rework) полей. AI-ноды могут добавлять произвольные кастомные поля.

## 8. Примеры использования

### 8.1 Базовые паттерны FreeMarker

```freemarker
<#-- Безопасное обращение: если нода не выполнялась → пустой map -->
<#assign gate = step["human-clarify-intent"]!{} />

<#-- Проверка существования и непустоты строки -->
<#if gate.rework_instruction?has_content>
  Исправь согласно замечанию: ${gate.rework_instruction}
</#if>

<#-- Boolean с дефолтом false -->
<#if (gate.keep_changes!false)>
  Сохрани текущие изменения.
</#if>

<#-- Null-check для поля run -->
<#if (run.feature_request)?? && run.feature_request?has_content>
  Запрос пользователя: ${run.feature_request}
</#if>

<#-- Прямая подстановка -->
Запущен run ${run.id} на ветке ${run.target_branch}.
```

### 8.2 Условная инструкция: rework vs первый запуск

```freemarker
<#assign gate = step["human-approve-plan"]!{} />
<#if gate.rework_instruction?has_content && !(gate.keep_changes!false)>
  Пользователь запросил полную переработку.
  Указание: ${gate.rework_instruction}
<#elseif gate.rework_instruction?has_content>
  Доработай с сохранением текущего кода.
  Указание: ${gate.rework_instruction}
<#else>
  Выполни задачу с нуля.
  Запрос пользователя: ${run.feature_request!}
</#if>
```

### 8.3 Чтение кастомного поля из AI-ноды

AI-нода `ai-clarify-and-route` записывает в step summary кастомное поле `selected_spec`:

```json
{
  "step_id": "ai-clarify-and-route",
  "attempt": 1,
  "status": "done",
  "route": "on_success",
  "actions": ["created_clarification"],
  "selected_spec": "feature-auth-2fa"
}
```

Следующая нода обращается к нему:

```freemarker
<#assign clarify = step["ai-clarify-and-route"]!{} />
<#if clarify.selected_spec?has_content>
  Работаем со спеком: ${clarify.selected_spec}
</#if>
```

### 8.4 Реальный пример из `bmad-quick-dev-flow`

```freemarker
<#assign humanClarifyIntent = step["human-clarify-intent"]!{} />
<#if humanClarifyIntent.rework_instruction?has_content && (humanClarifyIntent.keep_changes!false)>
  Исправь: ${humanClarifyIntent.rework_instruction}
<#else>
  Проанализируй намерение пользователя (
    <#if (run.feature_request)?? && run.feature_request?has_content>
      ${run.feature_request}
    </#if>
  ).
</#if>
```

## 9. Инварианты и ограничения

1. `step` содержит только ноды со статусом `SUCCEEDED` — незавершённые или упавшие ноды не попадают.
2. Если нода ещё не выполнялась в текущем run — её ключа в `step` нет. Всегда используй `!{}` дефолт.
3. Порядок нод в `step` соответствует порядку в `flowModel.getNodes()`, но на него не стоит полагаться.
4. Строгий режим FreeMarker: обращение к несуществующей переменной без `!` или `??` бросает `TEMPLATE_VAR_UNRESOLVED`.
5. `run.feature_request` может быть `null` — пользователь не обязан передавать его при создании run. Проверяй через `??` или `!`.
6. AI-нода может добавлять любые поля в step summary (`additionalProperties: true`) — они сразу становятся доступны в шаблоне следующей ноды.
7. Шаблонизация применяется только к полю `instruction` AI-ноды. Поля Command-ноды и конфигурация гейтов шаблонами не рендерятся.
