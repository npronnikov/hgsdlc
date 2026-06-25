# Plan: Template Rendering in Command Nodes

Добавить поддержку шаблонов `{{ run.feature_request }}` и `{{ step.node_id.field }}`
в command-ноды — аналогично тому, как это уже работает в AI-нодах.

## Файл изменений

`CommandNodeExecutionService.java`
(`application/execution/service/`)

---

## Шаг 1 — добавить зависимости

Добавить 3 поля и параметры конструктора (как у `AiNodeExecutionService`):

```java
private final InstructionTemplateRenderer instructionTemplateRenderer;
private final StepContextResolver stepContextResolver;
private final ObjectMapper objectMapper;
```

---

## Шаг 2 — добавить `parseFlowSnapshot`

Приватный метод — точная копия из `AiNodeExecutionService:718`:

```java
private FlowModel parseFlowSnapshot(RunEntity run) {
    try {
        return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
    } catch (JsonProcessingException ex) {
        throw new ValidationException("Invalid run flow_snapshot_json");
    }
}
```

---

## Шаг 3 — добавить `renderCommandTemplate`

Приватный метод — переименованная копия `renderAiNodeInstructionTemplate` из `AiNodeExecutionService:670`:

```java
private void renderCommandTemplate(RunEntity run, FlowModel flowModel, NodeModel node) {
    String instruction = node == null ? null : node.getInstruction();
    if (!instructionTemplateRenderer.hasTemplateSyntax(instruction)) {
        return;
    }
    try {
        Map<String, Object> model = stepContextResolver.resolve(run, flowModel);
        String renderedInstruction = instructionTemplateRenderer.renderInstruction(instruction, model);
        node.setInstruction(renderedInstruction);
    } catch (InstructionTemplateRenderer.TemplateRenderException ex) {
        throw new RunStepService.NodeFailureException(
                ex.getErrorCode(),
                ex.getMessage(),
                false
        );
    }
}
```

---

## Шаг 4 — вызвать в `execute()`

В методе `execute()` после строки `resolveExecutionContext` (строка 71),
перед `resolveNodeExecutionDir` (строка 72):

```java
FlowModel flowModel = parseFlowSnapshot(run);
renderCommandTemplate(run, flowModel, node);
```

---

## Шаг 5 — тест

Найти существующий тест command-ноды и добавить кейс:
- команда содержит `{{ run.feature_request }}` → рендерится перед запуском
- команда содержит `{{ step.prev_node.value }}` → рендерится из `step_summary_json` предыдущей ноды

---

## Доступный контекст в шаблонах

| Переменная | Значение |
|-----------|---------|
| `{{ run.feature_request }}` | `RunEntity.featureRequest` |
| `{{ run.flow }}` | `RunEntity.flowCanonicalName` |
| `{{ run.target_branch }}` | `RunEntity.targetBranch` |
| `{{ run.created_by }}` | `RunEntity.createdBy` |
| `{{ step.NODE_ID.FIELD }}` | `step_summary_json` любой предыдущей ноды |
| `{{ env.KEY }}` | переменные окружения из настроек флоу |

## Объём изменений

~40 строк в одном файле + тест.
