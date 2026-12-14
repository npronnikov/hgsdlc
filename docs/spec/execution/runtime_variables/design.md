---
version: "1.0"
last_updated: 2026-05-31
---

# Дизайн: Runtime Variables (Переменные времени выполнения)

## Обзор

Шаблоны инструкций рендерятся `InstructionTemplateRenderer` с использованием FreeMarker 2.3.34. Модель шаблона собирается `StepContextResolver`, который запрашивает БД для завершённых выполнений нод и парсит их `step_summary_json`. Рендеринг происходит внутри `AiNodeExecutionService.renderAiNodeInstructionTemplate()`.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `StepContextResolver` | Строит модель шаблона `{ step, run, env }` из БД + сущности запуска |
| `InstructionTemplateRenderer` | Рендерит FreeMarker-шаблон; определяет наличие синтаксиса перед рендерингом |
| `AiNodeExecutionService` | Точка входа: `renderAiNodeInstructionTemplate()` |
| `GateStepSummaryBuilder` | Строит step summary JSON для выполнений нод гейтов (human_input / human_approval) |

---

## Pipeline рендеринга

```
AiNodeExecutionService.renderAiNodeInstructionTemplate()
  │
  ├── StepContextResolver.resolve(run, flowModel)
  │     1. Для каждой ноды в flowModel.getNodes():
  │          SELECT node_execution WHERE run_id=X AND node_id=Y AND status=SUCCEEDED
  │          ORDER BY attempt_no DESC LIMIT 1
  │          → распарсить stepSummaryJson → Map<String, Object>
  │     2. Построить { "step": { nodeId → summary, ... },
  │                    "run":  { id, flow, target_branch, feature_request, created_by },
  │                    "env":  deserialize(run.environmentJson) или {} }
  │
  └── InstructionTemplateRenderer.renderInstruction(template, model)
        1. Определить FreeMarker-синтаксис: содержит "${", "<#", "[#", "<@", "[@"
        2. Если синтаксис не найден → вернуть инструкцию как есть
        3. Если синтаксис найден → FreeMarker.process(template, model)
        4. При синтаксической ошибке → бросить TemplateRenderException(TEMPLATE_SYNTAX_ERROR)
        5. При неразрешённой переменной → бросить TemplateRenderException(TEMPLATE_VAR_UNRESOLVED)
```

---

## Конфигурация FreeMarker

```java
Configuration cfg = new Configuration(Configuration.VERSION_2_3_34);
cfg.setAPIBuiltinEnabled(false);                             // блокировать ?api вызовы
cfg.setNewBuiltinClassResolver(ALLOWS_NOTHING_RESOLVER);    // блокировать new() builtin
cfg.setFallbackOnNullLoopVariable(false);                    // падать на null loop vars
cfg.setTemplateExceptionHandler(RETHROW_HANDLER);           // пробрасывать все ошибки
```

Обоснование безопасности: `setAPIBuiltinEnabled(false)` и `ALLOWS_NOTHING_RESOLVER` предотвращают вызов произвольных Java-методов или создание экземпляров классов из шаблонов — критично, так как автор шаблона — автор flow YAML, а не обязательно доверенный администратор.

---

## Источники резюме шага (AI / Command ноды)

Система разрешает резюме шага в порядке приоритета:

1. **Файл**: `<workspaceRoot>/runs/<runId>/.hgsdlc/nodes/<nodeId>/attempt-<attemptNo>/step-summary.json`
2. **Stdout**: последняя строка вида `STEP_SUMMARY:<json>` в stdout агента

Файл имеет приоритет над stdout. Если оба отсутствуют или невалидны, у ноды нет записи в `step`.

---

## Резюме шага — `NodeExecutionEntity.stepSummaryJson`

Хранится как TEXT в `node_executions.step_summary_json`. Для нод гейтов строится `GateStepSummaryBuilder`:
- `buildGateSubmitStepSummary()` — для отправки human_input
- `buildGateReworkStepSummary()` — для доработки от любого типа гейта

Для AI/command-нод резюме записывается самим агентом и хранится как есть (проверяется как валидный JSON перед сохранением).

---

## Построение объекта `run` — `StepContextResolver.buildRunModel()`

```java
Map<String, Object> runModel = new LinkedHashMap<>();
runModel.put("id", run.getId().toString());
runModel.put("flow", run.getFlowCanonicalName());
runModel.put("target_branch", run.getTargetBranch());
runModel.put("feature_request", run.getFeatureRequest());  // может быть null
runModel.put("created_by", run.getCreatedBy());
```

Ровно 5 полей. Список фиксирован; добавления требуют обновления спецификации.

---

## Проектные решения

### Решение: FreeMarker вместо самодельного движка шаблонов
**Выбор:** FreeMarker 2.3.34 с усилением безопасности.  
**Обоснование:** FreeMarker предоставляет условную логику (`<#if>`), null-безопасный доступ (`!{}`, `??`) и интерполяцию строк в хорошо протестированной библиотеке. Самодельная замена `${var}` не имела бы условий, необходимых для инструкций с осознанием доработки.  
**Альтернативы:** Mustache (без логики) — отклонено, так как условия для доработки/первого прохода необходимы. Jinja2 / Thymeleaf — отклонено, так как они специфичны для Python/веб.

### Решение: Определять синтаксис перед рендерингом
**Выбор:** Проверять наличие символов FreeMarker-синтаксиса перед вызовом рендерера.  
**Обоснование:** Большинство инструкций — обычный текст. Отказ от обработки FreeMarker для обычных инструкций исключает накладные расходы и риск того, что FreeMarker неправильно интерпретирует крайние случаи символов в обычной прозе.  
**Альтернативы:** Всегда рендерить через FreeMarker — отклонено, так как обычные инструкции обрабатывались бы без необходимости, а `${` в тексте пользователя вызывало бы ошибки.

### Решение: Все ноды flow заполняют `step`, а не только предшественники
**Выбор:** `step` включает резюме от каждой ноды в flow, а не только от тех, что выше текущей ноды.  
**Обоснование:** Flow с циклами (циклы доработки) и нелинейными графами делают понятие «предшественник» неоднозначным. Включение всех нод упрощает API: авторы flow всегда могут обратиться к любому предыдущему результату без рассуждений о топологии графа.  
**Альтернативы:** Включать только топологических предшественников — отклонено из-за сложности и неожиданных крайних случаев в циклических flow.
