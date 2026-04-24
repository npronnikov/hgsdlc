# План реализации

## Краткое резюме
Добавляем `rework` для `human_input` gate по той же модели, что уже работает для `human_approval`: комментарий, общая инструкция на rework, выбор `keep/discard` с откатом к checkpoint при `discard`. План состоит из 6 шагов: контракт flow, runtime backend, UI (`debug view` и `run-console`), тесты и финальная регрессия. Основной риск: несовместимость со flow, где у `human_input` не задан `on_rework`.

## Архитектурные решения
- **Решение 1**: Использовать существующий endpoint `POST /api/gates/{gateId}/request-rework` и существующую команду `ReworkGateCommand`.
  Причина: логика staging инструкции/сессии/аудита уже централизована и тип gate можно расширить без дублирования API.
- **Решение 2**: Добавить `on_rework` в контракт `human_input` и валидаторы (backend + frontend), чтобы rework был конфигурируемым на уровне flow.
  Причина: runtime transition должен быть явным и проверяемым до запуска.
- **Решение 3**: Для UI в `debug view` и `run-console` менять только `HumanGatePanel` (оба экрана его используют).
  Причина: один компонент покрывает обе целевые поверхности, минимизируя расхождения поведения.
- **Решение 4**: Не вводить новых таблиц/миграций БД.
  Причина: все нужные поля уже есть (`pending_rework_instruction`, checkpoint-метаданные, audit события, gate status).

---

## Шаги реализации

### Шаг 1 — Расширить контракт flow для `human_input` rework (сложность: medium)
**Цель**: Разрешить/провалидировать `on_rework` у `human_input`, чтобы runtime имел корректный transition target.

**Файлы**:
- `backend/src/main/resources/schemas/node-human-input-gate.schema.json` — добавить секцию `on_rework` (`next_node`).
- `backend/src/main/java/ru/hgd/sdlc/flow/application/FlowValidator.java` — в `validateGate(...)` добавить проверку `on_rework` для `human_input`.
- `frontend/src/utils/flowValidator.js` — синхронизировать клиентскую валидацию (`human_input` + `on_rework`).
- `frontend/src/utils/errorMessages.js` — добавить/обновить сообщения для новых ошибок `human_input` по `on_rework`.

**Детали реализации**:
```java
// FlowValidator.validateGate(...)
if ("human_input".equals(nodeKind)) {
    assertTarget(node.getId(), "on_submit", node.getOnSubmit(), nodesById, errors);
    var onRework = node.getOnRework();
    if (onRework == null || onRework.getNextNode() == null || onRework.getNextNode().isBlank()) {
        errors.add("human_input gate requires on_rework: " + node.getId());
    } else {
        assertTarget(node.getId(), "on_rework", onRework.getNextNode(), nodesById, errors);
    }
}
```

**Зависит от**: нет зависимостей

**Проверка**:
- Flow с `human_input` без `on_rework` не проходит валидацию.
- Flow editor показывает понятную ошибку на клиенте до отправки.

---

### Шаг 2 — Включить `requestRework` для `human_input` в runtime backend (сложность: high)
**Цель**: Разрешить backend-решение rework для `HUMAN_INPUT` gate с текущей бизнес-логикой (instruction/comment/rollback/session policy).

**Файлы**:
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/GateDecisionService.java` — снять ограничение `GateKind.HUMAN_APPROVAL` для `requestRework(...)`; добавить ветку для допустимых статусов `human_input`.
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/RunStepService.java` — включить расчет `rework_*` payload для `human_input` gate.

**Детали реализации**:
```java
// GateDecisionService.requestRework(...)
if (gate.getGateKind() != GateKind.HUMAN_APPROVAL && gate.getGateKind() != GateKind.HUMAN_INPUT) {
    throw new ValidationException("Gate does not support rework");
}
if (gate.getGateKind() == GateKind.HUMAN_INPUT && gate.getStatus() != GateStatus.AWAITING_INPUT) {
    throw new ConflictException("Gate is not awaiting input");
}
```

```java
// RunStepService.buildGatePayload(...)
if ("human_approval".equals(nodeKind) || "human_input".equals(nodeKind)) {
    ReworkDiscardAvailability reworkAvailability = resolveReworkDiscardAvailability(run, node);
    payload.put("rework_mode", reworkAvailability.mode());
    payload.put("rework_keep_changes", reworkAvailability.keepChanges());
    payload.put("rework_keep_changes_selectable", reworkAvailability.keepChangesSelectable());
    payload.put("rework_discard_available", reworkAvailability.discardAvailable());
    if (reworkAvailability.unavailableReason() != null) {
        payload.put("rework_discard_unavailable_reason", reworkAvailability.unavailableReason());
    }
}
```

**Зависит от**: шаг 1

**Проверка**:
- `POST /api/gates/{human_input_gate_id}/request-rework` возвращает `200` и `transition=on_rework`.
- При `discard` и доступном checkpoint в audit появляется `checkpoint_reset_applied`.
- `pending_rework_instruction` staging/consume работает так же, как для approval.

---

### Шаг 3 — Добавить редактирование `on_rework` для `human_input` в Flow Editor (сложность: medium)
**Цель**: Дать возможность конфигурировать новый transition через visual editor и сериализацию YAML.

**Файлы**:
- `frontend/src/components/flow/NodeEditPanel.jsx` — добавить селектор `on_rework` в блок transitions для `human_input`.
- `frontend/src/hooks/useFlowEditor.js` — добавить `on_rework` в options/connection logic для `human_input`, включить сериализацию `on_rework`.
- `frontend/src/utils/flowSerializer.js` — проверить консистентность `toNodeData/buildEdges` (они уже поддерживают `onRework`, закрепить контракт).

**Детали реализации**:
```jsx
if (kind === 'human_input') {
  return [
    { value: 'on_submit', label: 'on_submit' },
    { value: 'on_rework', label: 'on_rework' },
  ];
}
```

```js
const shouldSerializeOnRework = data.onRework?.nextNode && (
  nodeKind === 'human_approval' || nodeKind === 'human_input' || (nodeKind === 'ai' && hasAiReworkLimit)
);
```

**Зависит от**: шаг 1

**Проверка**:
- В редакторе можно добавить ребро `on_rework` у `human_input`.
- YAML сохраняет и повторно загружает `on_rework` без потерь.

---

### Шаг 4 — Включить rework-UX для `human_input` в `debug view` и `run-console` (сложность: medium)
**Цель**: Дать пользователю те же действия rework на `human_input` gate в двух целевых поверхностях.

**Файлы**:
- `frontend/src/components/run/HumanGatePanel.jsx` — показать кнопку `Rework` для `human_input`, переиспользовать drawer-поля `Instruction`, `Comment`, `keep/discard`, `session policy`.
- (опционально для копирайта) `frontend/src/pages/RunConsole.jsx` — уточнить текст уведомлений/подсказок для `human_input` rework.

**Детали реализации**:
```jsx
const canUseRework = isApproval || isInput;

{canUseRework && (
  <Button type="default" danger onClick={() => setActiveActionPanel('rework')}>
    Rework
  </Button>
)}
```

```jsx
await apiRequest(`/gates/${gate.gate_id}/request-rework`, {
  method: 'POST',
  body: JSON.stringify({
    expected_gate_version: gate.resource_version,
    instruction: reworkInstruction,
    comment: reworkComment,
    keep_changes: keepChanges,
    session_policy: effectiveSessionPolicy,
    reviewed_artifact_version_ids: [],
  }),
});
```

**Зависит от**: шаг 2

**Проверка**:
- В `FlowDebugger` (`/flow-debug`) для `human_input` gate доступен `Rework`.
- В `Run Console` (`/run-console` → `Go to Gate`) для `human_input` gate доступен `Rework`.
- После `Rework` UI возвращается к графу/консоли, а run переходит на `on_rework`-таргет.

---

### Шаг 5 — Обновить backend-тесты и flow-фикстуры (сложность: high)
**Цель**: Закрепить новый контракт и runtime-поведение на уровне unit/integration.

**Файлы**:
- `backend/src/test/java/ru/hgd/sdlc/flow/FlowValidatorTest.java` — тесты `human_input` для `on_rework` (required + valid target).
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java` — сценарии `requestRework` на `human_input` (keep/discard/comment/instruction).
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java` — e2e: `human_input -> rework -> target -> human_input -> submit -> complete`.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java` — контракт `request-rework` для `human_input` + payload `rework_*`.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java` — обновить `human_input` flow YAML шаблон с `on_rework`.

**Детали реализации**:
```java
mockMvc.perform(post("/api/gates/{gateId}/request-rework", inputGateId)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body))
    .andExpect(status().isOk())
    .andExpect(jsonPath("$.transition").value("on_rework"));
```

**Зависит от**: шаги 1-2

**Проверка**:
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.flow.FlowValidatorTest`
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.runtime.RuntimeGateDecisionServiceTest`
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest`
- `cd backend && ./gradlew test --tests ru.hgd.sdlc.runtime.RuntimeApiContractTest`

---

### Шаг 6 — Финальная регрессия UI + runtime (сложность: medium)
**Цель**: Подтвердить, что новый rework не ломает существующие submit/approve-сценарии.

**Файлы**:
- `frontend/src/components/run/HumanGatePanel.jsx`
- `frontend/src/pages/FlowDebugger.jsx`
- `frontend/src/pages/RunConsole.jsx`
- `backend/src/main/java/ru/hgd/sdlc/runtime/application/service/GateDecisionService.java`

**Детали реализации**:
```bash
cd backend && ./gradlew test
cd frontend && npm run build
```

**Зависит от**: шаги 1-5

**Проверка**:
- `human_input submit` по-прежнему работает.
- `human_approval approve/rework` по-прежнему работают.
- Для `human_input rework` доступны комментарий, общая инструкция и откат к checkpoint (когда checkpoint доступен).

---

## Риски и способы их снижения

| Риск | Вероятность | Воздействие | Способ снижения |
|------|-------------|-------------|-----------------|
| Ломающее изменение для flow без `on_rework` у `human_input` | med | high | Массово обновить тестовые/шаблонные YAML; добавить понятные сообщения валидации в backend/frontend. |
| `discard` недоступен из-за отсутствия checkpoint у target ноды | high | med | Показать `rework_discard_unavailable_reason` в UI; добавить проверку в flow review (target должен быть `ai/command` с `checkpoint_before_run=true`). |
| Расхождение поведения `debug view` и `run-console` | low | high | Менять только `HumanGatePanel`; не дублировать UI-логику в отдельных страницах. |
| Гонки по `expected_gate_version` при одновременных действиях | med | med | Сохранять optimistic lock-проверку и обработку `409` в UI (refresh + повтор). |
| Отсутствует `requirements.md` | high | low | Зафиксировать допущения из этого плана и перед началом реализации подтвердить scope (обязательность `on_rework` и поведение для legacy flow). |

## Критические точки

- Синхронность контракта: `schema` + backend validator + frontend validator + flow editor должны измениться в одном наборе.
- Логика rollback: `keep/discard` для `human_input` должна использовать тот же код-path, что и `human_approval`, иначе будут расхождения в audit и runtime state.
- Тестовые YAML с `human_input` в runtime-тестах нужно обновить одновременно, иначе CI упадет каскадно.

## Итоговые критерии готовности

- [ ] `human_input` поддерживает `on_rework` в контракте flow и редакторе.
- [ ] `POST /api/gates/{gateId}/request-rework` работает для `human_input`.
- [ ] В `HumanGatePanel` для `human_input` доступны: комментарий, общая rework-инструкция, `keep/discard`.
- [ ] `FlowDebugger` и `Run Console` дают одинаковый rework UX для `human_input`.
- [ ] `checkpoint_reset_applied` фиксируется в audit при `discard` и доступном checkpoint.
- [ ] `cd backend && ./gradlew test` проходит.
- [ ] `cd frontend && npm run build` проходит.
