# Dynamic Transitions for AI Nodes

## Context

Сегодня переходы между нодами жёстко зашиты в `NodeModel`: `on_success`, `on_failure`, `on_rework.next_node`, `on_submit`, `on_approve`. AI-нода умеет переключать только между success/rework через `verdict` в `step-summary.json`. Хочется дать пользователю возможность определять **произвольные именованные переходы** (`on_my_one`, `on_my_two`, …), где AI-нода сама решает, какой выбрать, записывая это в `step-summary.json`. Дополнительно — поддержать **плейсхолдеры** в инструкции целевой ноды, подставляющие поля из step-summary любой более ранней ноды текущего ранa.

Существующая архитектура поощряет это расширение: `applyTransition(...)` (`RunStepService:1238`) уже принимает произвольный `targetNodeId`+`transitionLabel`, JSON-схема нод имеет `additionalProperties: true`, `NodeExecutionEntity.stepSummaryJson` хранит сырой JSON, есть готовый репозиторий `findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc`.

## Decisions (locked-in)

- **YAML shape**: унифицированный `transitions: { static: {...}, dynamic: {...} }`. Старые flat-ключи (`on_success`, `on_failure`, `on_rework`, `on_submit`, `on_approve`) поддерживаются парсером через нормализацию (legacy → canonical), но UI/новые flow используют unified-форму.
- **Placeholder syntax**: `{{node-id.json.path}}` (lowercase, не конфликтует с `{{UPPER_TOKEN}}` в `AgentPromptBuilder`). Поддерживаем dotted-path для вложенных полей (`ai-classify.issues.0.message`).
- **`context` semantics**: strict whitelist. Валидатор требует, чтобы все `{{x.y}}` в `instruction` целевой ноды были перечислены в `context` источниковой dynamic-transition. Лёгкий typo-guard и явный контракт.
- **Unresolved placeholder**: fail-fast — `NodeFailureException("PLACEHOLDER_UNRESOLVED", ...)`. Перехватывается стандартным retry_policy при необходимости.
- **Precedence в step-summary**: `transition` (dynamic) > `verdict=rework` > on_success. Если оба заданы — выигрывает явный `transition`.

### FTL-шаблоны в `instruction` (AI nodes)

- Источник шаблона: используется текущее поле `instruction`, без дополнительных `template_*` полей.
- Контекст: `step.<nodeId>.<jsonPath>`, где данные берутся из `step_summary.json` **последней `SUCCEEDED` попытки** ноды в текущем run.
- Режим строгий: отсутствие переменной приводит к `TEMPLATE_VAR_UNRESOLVED`.
- Рекомендуемый fallback: использовать FTL-операторы `??` и `!default`.

Пример:

```yaml
instruction: |
  <#if step.ai_review.verdict == "rework">
  Fix: ${step.ai_review.rework_instruction!"(empty)"}
  <#else>
  Proceed.
  </#if>
```

## Canonical YAML

```yaml
- id: ai-classify
  type: ai
  instruction: |
    Classify the work item. Set transition to one of: on_simple|on_complex|on_blocked.
  transitions:
    static:
      on_success:
        node: noop-final         # дефолт, если transition в step_summary не задан
      on_failure:
        node: handle-failure
      on_rework:
        node: ai-redo            # legacy on_rework.next_node = transitions.static.on_rework.node
    dynamic:
      on_simple:
        node: ai-quick-fix
        context: [ai-classify.summary_text]
      on_complex:
        node: ai-deep-analyze
        context: [ai-classify.summary_text, ai-classify.complexity_score]
      on_blocked:
        node: human-input-blocked
        context: [ai-classify.blocker_reason]
  retry_policy:
    attempts: 3
    on_errors: [NODE_VALIDATION_FAILED]
  allow_retry: true
  max_rework_iterations: 3
```

step-summary, который пишет агент:
```json
{
  "step_id": "ai-classify",
  "attempt": 1,
  "status": "done",
  "verdict": "approve",
  "transition": "on_complex",
  "summary_text": "PR touches auth + DB schema",
  "complexity_score": 8,
  "actions": ["..."],
  "issues": []
}
```

Инструкция целевой ноды (`ai-deep-analyze`):
```yaml
- id: ai-deep-analyze
  type: ai
  instruction: |
    Previous classification: {{ai-classify.summary_text}}
    Complexity score: {{ai-classify.complexity_score}}
    Perform a deep architectural review.
```

## Backward compatibility for existing flows

Парсер делает legacy→canonical нормализацию в начале `parse()` (новый шаг `normalizeTransitions` рядом с уже существующим `normalizeNodeTypes` в `FlowYamlParser:83-111`):

- `on_success: X` → `transitions.static.on_success.node: X`
- `on_failure: X` → `transitions.static.on_failure.node: X`
- `on_rework: { next_node: X }` → `transitions.static.on_rework.node: X`
- `on_submit: X` → `transitions.static.on_submit.node: X`
- `on_approve: X` → `transitions.static.on_approve.node: X`

После нормализации legacy-ключи удаляются из дерева; JSON-схема валидирует только unified-форму. Это решает проблему уже сохранённых в БД `flow_yaml` BLOB-ов — миграция данных не нужна. На-диске `docs/aidlc/flows/**/FLOW.yaml` мигрируем разово в этом PR (≈10 файлов, чисто текстовая правка).

## Critical files

### Backend — schema & domain model

- `backend/src/main/resources/schemas/node-ai.schema.json` — переписать transition-блок: новое поле `transitions: { static: {...}, dynamic: {...} }`. В `static`: `on_success`, `on_failure`, `on_rework`, каждый — объект `{ node: string }`. В `dynamic`: `additionalProperties` — объект `{ node: string, context: array<string> }`. Удалить `on_success`/`on_failure` верхнего уровня и `on_rework` (после нормализации они не должны встречаться). `retry_policy`/`allow_retry`/`max_failure_transitions`/`max_rework_iterations` оставить.
- `backend/src/main/resources/schemas/node-command.schema.json` — `transitions.static.on_success` (mandatory), optional `on_failure`. `dynamic` — не для command-нод (можно явно запретить через `not` или просто не упоминать).
- `backend/src/main/resources/schemas/node-human-input-gate.schema.json` — `transitions.static.on_submit` + `on_rework`. Гейты в этой итерации не получают `dynamic`.
- `backend/src/main/resources/schemas/node-human-approval-gate.schema.json` — `transitions.static.on_approve` + `on_rework`.
- `backend/src/main/resources/schemas/node-terminal.schema.json` — без изменений (нет переходов).

- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java:75-115`:
  - Удалить fields `onSuccess`, `onFailure`, `onSubmit`, `onApprove`, `onRework` + nested `OnRework`.
  - Добавить `@JsonProperty("transitions") Transitions transitions;`.
  - Nested-типы (как inner-records или sibling-классы):
    - `Transitions { StaticTransitions static; Map<String, DynamicTransition> dynamic; }`
    - `StaticTransitions { TransitionTarget onSuccess; TransitionTarget onFailure; TransitionTarget onRework; TransitionTarget onSubmit; TransitionTarget onApprove; }`
    - `TransitionTarget { String node; }`
    - `DynamicTransition { String node; List<String> context; }`
  - Геттеры-удобства: `staticOnSuccess()` → `transitions.static.onSuccess.node` или `null`.

### Backend — parser

- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowYamlParser.java`:
  - Новый `normalizeTransitions(JsonNode root)` рядом с `normalizeNodeTypes` (L83-111). Для каждой ноды:
    - Если есть `on_success`/`on_failure`/`on_submit`/`on_approve` (string) или `on_rework` (object с `next_node`) — собрать их в `transitions.static`, удалить с верхнего уровня.
    - Если уже есть `transitions` — оставить как есть (no-op).
  - `parse()` (L26-40): добавить вызов `normalizeTransitions(root)` после `normalizeNodeTypes(root)` и до per-node JSON-Schema валидации.

### Backend — validator

- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`:
  - `collectTargets` (L274-292): итерировать `transitions.static.*.node` + `transitions.dynamic.values().*.node`.
  - `validateExecutor` (L113-175): обновить ссылки на новые геттеры. Ключи `dynamic` не должны совпадать с `on_success`/`on_failure`/`on_rework`/`on_submit`/`on_approve` (зарезервированы) и не должны быть `verdict`/`status`/`transition` (служебные поля step_summary).
  - `validateGate` (L206-242): аналогично через новые геттеры.
  - `validateTerminal` (L97-111): запрещать любой `transitions` (и static и dynamic).
  - **Новые проверки**:
    - Для каждого `DynamicTransition.context` элемента вида `nodeId.field` — `nodeId` существует в этом flow (`assertTarget`-подобно).
    - В `instruction` целевой ноды dynamic-перехода найти все `{{x.y}}` (та же regexp, что в резолвере). Каждый должен быть в `context` source-перехода. Иначе error: `"Placeholder {{X.Y}} in node Z is not declared in dynamic_transitions of source"`.

### Backend — runtime dispatch

- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java`:
  - Адаптировать обращения к transition-полям: `node.getOnSuccess()` → `node.staticOnSuccess()` и т.д. Точки правки: L437-509 (executeAiNode), L512-559 (executeCommandNode), L582-612 (skipOrOpenGate), а также L150-181 (failure handler) и `applyTransition` callers по тексту файла.
  - В `executeAiNode` после `resolveAiReworkDecision(...)` (L446) — добавить:
    ```java
    DynamicTransitionDecision dyn = resolveDynamicTransition(stepSummaryJson, node);
    if (dyn != null) {
        applyTransition(run, execution, null, dyn.targetNodeId(), "dynamic:" + dyn.handler());
        return false;
    }
    ```
  - Новый helper рядом с `resolveAiReworkDecision` (L2358):
    ```java
    private DynamicTransitionDecision resolveDynamicTransition(String json, NodeModel node) {
        if (json == null || node.getTransitions() == null || node.getTransitions().getDynamic() == null) return null;
        JsonNode root = objectMapper.readTree(json);
        String handler = root.path("transition").asText(null);
        if (handler == null || handler.isBlank()) return null;
        DynamicTransition d = node.getTransitions().getDynamic().get(handler);
        if (d == null) throw new NodeFailureException("INVALID_DYNAMIC_TRANSITION", "Unknown transition handler: " + handler);
        return new DynamicTransitionDecision(handler, d.getNode());
    }
    ```

### Backend — placeholder resolver (новый компонент)

- Новый класс: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/PlaceholderResolver.java`.
  - Сигнатура: `String resolve(String text, UUID runId)` (текст — `node.instruction`).
  - Регексп: `\\{\\{\\s*([\\w\\-]+)\\.([\\w_.]+)\\s*\\}\\}`.
  - Для каждого попадания:
    - `nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(runId, nodeId, NodeStatus.SUCCEEDED)` → если empty → `NodeFailureException("PLACEHOLDER_UNRESOLVED", "Node "+nodeId+" did not succeed before "+...)`.
    - `objectMapper.readTree(stepSummaryJson)` → навигация по dotted-path: на каждом сегменте если родитель массив и сегмент — число, идём по индексу, иначе `.get(segment)`. Если null/missing — fail-fast.
    - Replacement: `String.valueOf(value.asText() | value.toString())`. Для object/array узлов — `node.toString()` (валидный JSON, чтобы агент мог их парсить).
  - Возвращает текст с подставленными значениями; если попаданий нет — возвращает оригинал.
- Интеграция: в `RunStepService.executeAiNode` **до** `agentPromptBuilder.build(...)` (точка вызова — внутри `strategy.materializeWorkspace(...)` или прямо в `RunStepService` перед ним). Простейший путь: создать defensive-копию `NodeModel` с подставленным `instruction` и передать её дальше. Не трогаем `prompt-texts.*.yaml` секции — резолвим только `node.instruction` (и опционально `node.expectedMutations.note`, если там тоже хочется плейсхолдеры — оставить за рамками).

### Backend — prompt contract

- `backend/src/main/resources/runtime/prompt-texts.en.yaml:53-54` и `prompt-texts.ru.yaml:53-54` — добавить в `structured_output` строку: `"transition": "<one of: {available_transitions}>"` (опционально). Список доступных handler-имён для текущей ноды формируется в `AgentPromptBuilder.buildStructuredOutputSection` через подстановку `{available_transitions}` (CSV из `node.transitions.dynamic.keySet()`). Если у ноды нет dynamic-переходов — фразу про `transition` не печатаем.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java:215-220` — добавить токен `{available_transitions}` в `buildStructuredOutputSection` подстановки.

### Backend — Liquibase

- **Миграции не требуются**: `flow_yaml` хранится как BLOB-текст, `step_summary_json` уже TEXT, новых столбцов не нужно. Текущий максимум миграций — 051.

### Backend — миграция on-disk flow YAMLs

- В этом же PR переписать на canonical-форму все файлы `docs/aidlc/flows/**/FLOW.yaml`. Их немного (≈10 файлов), правка чисто текстовая (`on_success: X` → `transitions: { static: { on_success: { node: X } } }`).

### Backend — тесты

- `backend/src/test/java/ru/hgd/sdlc/catalog/FlowYamlParserTest.java`:
  - parse canonical form (новая)
  - parse legacy form → нормализация работает (бэк-компат)
  - parse mixed (legacy + canonical в одном flow) — pick один путь, документировать.
- `backend/src/test/java/ru/hgd/sdlc/flow/FlowValidatorTest.java`:
  - dynamic handler с несуществующим target → error
  - dynamic handler с reserved-именем (`on_success`) → error
  - `context: [unknown_node.field]` → error
  - placeholder в инструкции целевой ноды без записи в context → error
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunStepServiceTest.java`:
  - step_summary с `transition: on_x` → applyTransition с label `dynamic:on_x` и правильным target
  - step_summary с `transition: bad_handler` → `NodeFailureException("INVALID_DYNAMIC_TRANSITION")`
  - step_summary без `transition`, `verdict=rework` → старый rework-путь
  - step_summary без `transition`, `verdict=approve` → on_success
- Новый `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/PlaceholderResolverTest.java`:
  - top-level field
  - nested dotted-path (`x.issues.0.message`)
  - missing node → `PLACEHOLDER_UNRESOLVED`
  - missing field → `PLACEHOLDER_UNRESOLVED`
  - text без плейсхолдеров → unchanged

### Frontend

- `frontend/src/utils/flowSerializer.js:28-41, 105-109` — переписать сериализацию под canonical-форму. Для каждого handler в `transitions.static` и `transitions.dynamic` создать canvas-edge с label = имя handler.
- `frontend/src/components/flow/NodeEditPanel.jsx`:
  - Старые селекты `on_success`/`on_failure`/`on_rework` (L751-794) переехать под секцию "Transitions → Static".
  - Новая секция "Transitions → Dynamic" для AI-нод: список handler-ов, у каждого — name (text), target node (select), context fields (multi-input typeahead из доступных `<nodeId>.<field>` references — minimal: free-text array).
- `frontend/src/components/flow/FlowNode.jsx` — отрисовать дополнительные source-handles для каждого dynamic handler (по handler-name).
- `frontend/src/utils/flowValidator.js` — обновить под новую структуру (lookup мест: `onRework`, `onSuccess` references).

### Documentation

- Опционально: `docs/aidlc/flows/README.md` — короткий пример dynamic-transitions. (Не блокер.)

## Edge cases

- **Escape `{{...}}` literal в инструкции**: если пользователь пишет markdown с `{{x}}` (например, обучает агента писать YAML), сейчас это сломает резолвер. Документируем `\{\{` (или `{{{{...}}}}` → `{{...}}`) как escape; реализуем в резолвере. Альтернатива на потом.
- **Nested arrays**: dotted-path с числовыми сегментами (`issues.0.message`) — поддерживаем.
- **Object/array values**: подставляем как `node.toString()` (валидный JSON).
- **Audit**: в `RuntimeStepTxService.applyTransition` (L621-649) `transition_applied` event уже несёт `{ transition: <label>, target_node_id: <id> }`. Для dynamic label = `dynamic:<handler>` — этого достаточно для аудита.
- **ArchUnit**: новый `PlaceholderResolver` в `application.execution.service` зависит от `nodeExecutionRepository` (port `out`) — корректно; не должен зависеть от `adapters`. Тесты ArchUnit прогнать.

## Verification

```bash
# Юнит/интеграционные тесты
cd backend && ./gradlew test --tests "ru.hgd.sdlc.flow.FlowValidatorTest" \
  --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunStepServiceTest" \
  --tests "ru.hgd.sdlc.runtime.application.service.PlaceholderResolverTest"

# ArchUnit (границы слоёв)
./gradlew test --tests "ru.hgd.sdlc.ArchitectureTest"

# Полный прогон + регрешн-snapshots (там лежат snapshot-проверки runtime)
./gradlew test -Druntime.snapshot.update=true

# E2E на dev-стенде
docker compose -f deploy/compose.dev.yaml up -d
cd backend && SPRING_PROFILES_ACTIVE=postgres ./gradlew bootRun
cd frontend && npm run dev
# 1. Импортировать flow с transitions.dynamic через UI или REST.
# 2. Запустить run, дождаться AI-ноды, в её workspace положить step-summary с transition: on_complex.
# 3. Убедиться: run переходит на ai-deep-analyze; в инструкции ai-deep-analyze подставлены {{ai-classify.summary_text}} и {{ai-classify.complexity_score}}.
# 4. Проверить audit_events: запись `transition_applied` с `{ transition: "dynamic:on_complex", target_node_id: "ai-deep-analyze" }`.
# 5. Проверить failure-путь: step-summary с unknown handler → run падает с error_code INVALID_DYNAMIC_TRANSITION.
# 6. Проверить, что существующие flow (hgdlc-light-development-flow и т.д.) запускаются без изменений (legacy normalization работает).
```
