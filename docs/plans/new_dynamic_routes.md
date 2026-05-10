# План реализации: New Dynamic Routes

## Краткое резюме
Вводим новый контракт переходов и `step-summary.json`: единая объектная форма переходов, обязательная декларация переходов в `flow.yaml`, schema-валидация summary по типу ноды и строгий runtime-dispatch. Для AI `route` опционален (fallback на execution-решение), для `human_approval`/`human_input` — обязателен, для `command` обязателен только если command-нода сама вернула `step-summary.json`; если summary нет, runtime выбирает `on_success`/`on_failure` по факту завершения. Для AI runtime интерпретирует только обязательные поля и `route` (если есть), остальные поля summary считаются произвольными. Буферные поля run удаляются.

## Зафиксированные решения
- Для `ai` нод `route` в summary опционален.
- Для `human_input`, `human_approval` `route` обязателен.
- Для `command`:
  - если нода вернула `step-summary.json`, поле `route` в нём обязательно;
  - если summary отсутствует, runtime использует fallback: успешное завершение -> `on_success`, ошибка выполнения -> `on_failure`.
- Обязательные handlers в `flow.yaml`:
- для `ai`: `on_success`, `on_failure`;
- для `command`: `on_success`, `on_failure`;
- для `human_input`: `on_submit`, `on_rework`;
- для `human_approval`: `on_approve`, `on_rework`.
- Если у AI `route` не задан:
  - при успешном выполнении ноды -> `on_success`
  - при runtime-ошибке/таймауте/валидации -> текущая failure-логика (`retry_policy`/`on_failure`).
- Переходы в `flow.yaml` описываются только в объектной форме: `transition` + `max_loop_count`.
- Поле `routes` в этой модели не используется и не вводится.
- Старый механизм rework-роутинга удаляется: `verdict` не используется для выбора перехода.
- Кастомные поля AI-summary (включая возможные `rework_instruction`, `issues` и т.д.) не участвуют в runtime-валидации и не имеют фиксированных имён.
- Для `ai` для кастомных handlers (`route != on_success/on_failure`) в `flow.yaml` задаётся `session_policy` (опционально); `keep_changes` не используется.
- Кастомный AI-handler: любой handler AI-ноды, отличный от `on_success`/`on_failure`.
- Для кастомных AI-handlers `session_policy` опционален; по умолчанию `resume_previous_session`.
- Для gate rework (`human_input`/`human_approval`) `keep_changes` обязателен в API; если `discard` недоступен по checkpoint-правилам, backend принудительно применяет `keep`.
- Кастомные handlers `on_*` должны поддерживаться end-to-end (parser -> модель -> validator -> runtime -> UI editor) через map-структуру (`Map<String, HandlerConfig>`).
- Source of truth:
  - `session_policy` для AI читается из handler в `flow.yaml` только для кастомных handlers (`route != on_success/on_failure`); если не задан, используется `resume_previous_session`.
  - `session_policy` для gate rework читается из gate `step-summary`.
- `RunEntity.pendingReworkInstruction` и `RunEntity.pendingReworkSessionPolicy` удаляются.
- Если runtime получил `route`, которого нет в декларации ноды, падаем с `TRANSITION_NOT_FOUND` и пишем аудит: `requested_route` + `available_routes`.
- Backward compatibility не поддерживается: старые `flow.yaml`/snapshot со старым форматом переходов не мигрируются автоматически; пользователи обновляют их вручную.

---

## Целевое поведение для gates (`keep_changes` / `session_policy`)
- Для `human_input`/`human_approval` при rework:
  - фронт отправляет `keep_changes` и `session_policy` в action payload;
  - backend валидирует целевое поведение:
  - `keep_changes` обязателен;
  - если `keep_changes=true` и `ai_session_mode=isolated_attempt_sessions`, `session_policy` обязателен и должен быть в enum;
  - если `keep_changes=true` и `ai_session_mode=shared_run_session`, `session_policy` опционален; при передаче допускается только `resume_previous_session` (иначе ошибка валидации);
  - backend сохраняет эффективные значения в `step-summary.json`.
  - если `discard` недоступен по checkpoint-правилам, backend принудительно применяет `keep` и пишет аудит причины.
- Для `ai` при кастомном handler (`route != on_success/on_failure`):
  - `session_policy` берётся из конфигурации handler в `flow.yaml` (или дефолт `resume_previous_session`);
  - runtime использует значения из YAML для перехода и аудитов.
- Разделение на `line_comments` не используется:
  - фронт передаёт единый `instruction`;
  - backend сохраняет только `rework_instruction` в `step-summary`.

---

## Новый контракт переходов в flow.yaml

### Единая форма обработчика
```yaml
<handler_name>:
  transition: <node-id>
  max_loop_count: <int>   # опционально, но обязательно для потенциально циклических переходов
```

### Пример AI-ноды
```yaml
- id: ai-code-review
  type: ai
  instruction: |
    Верни step-summary.
    route опционален.
  on_success:
    transition: approve-final-code
  on_failure:
    transition: terminal-complete
  on_rework:
    transition: ai-develop
    max_loop_count: 3
    session_policy: resume_previous_session
  on_bugfix:
    transition: ai-develop
    max_loop_count: 3
    # session_policy optional (default: resume_previous_session)
```

### Правила
- Разрешены декларированные handlers вида `on_*`.
- Специальные handlers: `on_success`, `on_failure`, `on_submit`, `on_approve`, `on_rework`.
- Пользовательские handlers тоже `on_*` (например `on_bugfix`).
- `routes` поля в схеме нет.
- Для `ai` обязательны `on_success` и `on_failure`.
- Для `command` обязательны `on_success` и `on_failure`.
- Для `human_input` обязательны `on_submit` и `on_rework`.
- Для `human_approval` обязательны `on_approve` и `on_rework`.
- Для кастомного AI-handler:
  - `session_policy` опционален: `new_session | resume_previous_session`
  - если не задан, используется `resume_previous_session`
- Пример с `on_bugfix` валиден, если handler задекларирован в ноде, target существует, и для потенциального цикла задан `max_loop_count`.

---

## Требования к max_loop_count
- Если переход может участвовать в цикле графа (обратный переход, self-loop, любое ребро внутри SCC), `max_loop_count` обязателен.
- Для ацикличных переходов `max_loop_count` опционален.
- Валидатор должен явно указывать ноду и handler, где требуется `max_loop_count`.

---

## Контракт step-summary.json (plain)

### Базовые поля
```json
{
  "step_id": "string",
  "attempt": 1,
  "status": "done",
  "actions": []
}
```

### AI summary (route опционален)
```json
{
  "step_id": "ai-code-review",
  "attempt": 2,
  "status": "done",
  "route": "on_rework",
  "my_custom_field": "any value",
  "actions": ["review_completed"]
}
```
Примечание: для AI runtime проверяет только обязательные поля схемы (`step_id`, `attempt`, `status`, `actions`) и `route` (если есть). Остальные поля AI-нода может называть произвольно.

### Human approval summary (route обязателен)
```json
{
  "step_id": "human-approval",
  "attempt": 1,
  "status": "done",
  "route": "on_approve",
  "decision": "approve",
  "comment": "Принято",
  "actions": ["user_approved"]
}
```

### Human approval rework summary (route=on_rework)
```json
{
  "step_id": "human-approval",
  "attempt": 2,
  "status": "done",
  "route": "on_rework",
  "decision": "rework",
  "keep_changes": true,
  "session_policy": "resume_previous_session",
  "comment": "Нужна доработка по замечаниям",
  "rework_instruction": "Исправь замечания и обнови тесты",
  "actions": ["user_requested_rework"]
}
```
Примечание: backend хранит только `rework_instruction`; структура `line_comments` в summary не используется.

### Human input summary (route обязателен)
```json
{
  "step_id": "human-input",
  "attempt": 1,
  "status": "done",
  "route": "on_submit",
  "decision": "submit",
  "comment": "Данные внесены",
  "actions": ["user_submitted_input"]
}
```

### Human input rework summary (route=on_rework)
```json
{
  "step_id": "human-input",
  "attempt": 2,
  "status": "done",
  "route": "on_rework",
  "decision": "rework",
  "keep_changes": true,
  "session_policy": "new_session",
  "comment": "Требуется доработка входных данных",
  "rework_instruction": "Уточни требования и поправь артефакт",
  "actions": ["user_requested_rework"]
}
```

### Command summary (если command-нода вернула step-summary)
```json
{
  "step_id": "run-tests",
  "attempt": 1,
  "status": "done",
  "route": "on_success",
  "exit_code": 0,
  "actions": ["command_executed"]
}
```

---

## Runtime поведение

### `RunStepService.executeAiNode`
1. Выполнить ноду как сейчас.
2. Если нода упала (таймаут/ошибка/невалидные outputs):
   - применить текущую failure-ветку (`retry_policy`, затем `on_failure`).
3. Если нода успешна:
   - извлечь `step-summary.json`;
   - провалидировать summary по JSON-схеме AI (ошибка `NODE_SUMMARY_VALIDATION_FAILED`).
4. Определить target handler:
   - если `route` есть -> использовать его;
   - если `route` нет -> `on_success`.
5. Проверить, что handler задекларирован в ноде flow:
   - если нет -> `TRANSITION_NOT_FOUND`.
6. Применить переход по `transition`.
7. Проверить loop-limit для handler (`max_loop_count`), при превышении -> `on_failure` или terminal-fail по контракту.

### `command`/`human_input`/`human_approval`
- `human_input`/`human_approval`: `route` обязателен в summary.
- `command`:
  - если summary есть, `route` обязателен и валидируется по command-схеме;
  - если summary нет, runtime выбирает переход по результату выполнения (`on_success`/`on_failure`).
- Если route невалиден -> `NODE_SUMMARY_VALIDATION_FAILED`.
- Если route не задекларирован в flow -> `TRANSITION_NOT_FOUND`.
- Для `human_input` допустимы только задекларированные `on_submit` или `on_rework`.
- Для `human_approval` допустимы только задекларированные `on_approve` или `on_rework`.
- Для `route=on_rework` у gate-нод:
  - `keep_changes` обязателен;
  - `session_policy` обязателен только для `keep_changes=true` в `isolated_attempt_sessions`.

### Резолв rework-данных для следующей AI-ноды
- Перед построением prompt для AI runtime определяет источник rework:
  - если переход пришёл по `on_rework` от gate-ноды: взять `rework_instruction` и `session_policy` из `step-summary` последней `SUCCEEDED` gate source-ноды;
- `AgentPromptBuilder` получает rework-task из runtime-резолвера (без run-буфера).

---

## Схемы summary и runtime-валидация

### Новые схемы
- `backend/src/main/resources/schemas/step-summary-ai.schema.json`
- `backend/src/main/resources/schemas/step-summary-command.schema.json`
- `backend/src/main/resources/schemas/step-summary-human-approval.schema.json`
- `backend/src/main/resources/schemas/step-summary-human-input.schema.json`

### Правила валидации
- Runtime выбирает схему по типу ноды.
- Несоответствие схеме -> `NODE_SUMMARY_VALIDATION_FAILED`.
- Для AI-схемы проверяются только обязательные поля и тип `route` (если поле присутствует).
- Для AI-summary дополнительные поля не валидируются по именам.
- Эта ошибка участвует в `retry_policy.on_errors`.

Пример в flow:
```yaml
retry_policy:
  attempts: 3
  on_errors:
    - NODE_SUMMARY_VALIDATION_FAILED
```

---

## Изменения по файлам

### Backend
- `backend/src/main/resources/schemas/node-ai.schema.json`
  - Не добавлять `routes` (поле отсутствует в целевой модели).
  - Перевести handlers на объектную форму `{transition, max_loop_count}`.
  - Для кастомных AI-handlers добавить опциональный `session_policy`.
- `backend/src/main/resources/schemas/node-command.schema.json`
- `backend/src/main/resources/schemas/node-human-input-gate.schema.json`
- `backend/src/main/resources/schemas/node-human-approval-gate.schema.json`
  - Та же объектная форма handlers.
- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java`
  - Модель handlers: map `on_* -> HandlerConfig` + проекция стандартных handlers для runtime.
- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowYamlParser.java`
  - Парсинг произвольных `on_*` handlers в map-структуру.
- `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`
  - Проверка существования transition target.
  - Проверка обязательных handlers по типу ноды:
  - `ai`: `on_success`, `on_failure`;
  - `command`: `on_success`, `on_failure`;
  - `human_input`: `on_submit`, `on_rework`;
  - `human_approval`: `on_approve`, `on_rework`.
  - Проверка для кастомных AI-handlers: если задан `session_policy`, то значение в enum `new_session|resume_previous_session`.
  - Проверка обязательного `max_loop_count` для циклических ребер.
  - Проверка, что все возможные runtime routes задекларированы.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java`
  - Новый route-resolver.
  - Summary schema validation.
  - Rework resolver на основе source `step-summary` + `flow.yaml` (без run-буферов).
  - Удалить проверки `verdict` как trigger перехода (`resolveAiReworkDecision` и связанный routing-путь).
  - Ошибки `NODE_SUMMARY_VALIDATION_FAILED`, `TRANSITION_NOT_FOUND`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java`
  - Убрать зависимость от `RunEntity.pendingReworkInstruction`, принимать rework-task из runtime-резолвера.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeStepTxService.java`
  - Удалить staging/consume методов для `pendingReworkInstruction` и `pendingReworkSessionPolicy`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`
  - Полный cleanup keep/discard логики: только актуальные правила, без legacy-веток и с нормализацией line comments из UI instruction-текста.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
  - Удалить поля `pendingReworkInstruction`, `pendingReworkSessionPolicy`.
- `backend/src/main/resources/db/changelog/*`
  - Добавить миграцию удаления колонок `runs.pending_rework_instruction`, `runs.pending_rework_session_policy`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java`
  - Обновить contract в structured output.
- `backend/src/main/resources/runtime/prompt-texts.en.yaml`
- `backend/src/main/resources/runtime/prompt-texts.ru.yaml`
  - Обновить structured output контракт: убрать зависимость от `verdict`, добавить `route`-ориентированный формат.

### Frontend
- `frontend/src/components/flow/NodeEditPanel.jsx`
  - Редактор handlers в `{transition,max_loop_count}` + редактор кастомных `on_*`.
- `frontend/src/hooks/useFlowEditor.js`
  - Генерация/парсинг YAML для map-обработчиков, поддержка кастомных routes в connect/disconnect.
- `frontend/src/utils/flowSerializer.js`
- `frontend/src/utils/flowValidator.js`
  - Поддержка нового формата.
- `frontend/src/utils/flowLayout.js`
  - Построение ребер из map-обработчиков, включая кастомные routes.
- `frontend/src/components/run/HumanGatePanel.jsx`
- `frontend/src/pages/GateApproval.jsx`
  - Полный cleanup UI `keep_changes/session_policy` и форматирования rework-запросов под новый backend-контракт.

---

## Тесты

### Flow validation
- `FlowValidatorTest`:
  - цикл без `max_loop_count` -> ошибка;
  - цикл с `max_loop_count` -> ok;
  - transition target отсутствует -> ошибка;
  - handler без `transition` -> ошибка.
  - `ai` без `on_success` или `on_failure` -> ошибка.
  - `command` без `on_success` или `on_failure` -> ошибка.
  - `human_input` без `on_submit` или `on_rework` -> ошибка.
  - `human_approval` без `on_approve` или `on_rework` -> ошибка.
  - кастомный AI-handler без `session_policy` -> допустимо (применяется default `resume_previous_session`).
  - `on_success`/`on_failure` без `keep_changes/session_policy` -> допустимо.
  - неизвестный кастомный handler в map корректно валидируется как `on_*`.

### Runtime AI
- `RunStepServiceTest`:
  - AI success + no route -> `on_success`;
  - AI success + route=on_rework -> `on_rework`;
  - AI success + route=on_bugfix -> `on_bugfix`;
  - AI success + route=on_success (или fallback без route) -> `on_success`.
  - AI summary с произвольными дополнительными полями проходит (если обязательные поля и `route` корректны).
  - наличие `verdict` в summary не влияет на переход (игнорируется как routing-сигнал);
  - AI success + route unknown -> `TRANSITION_NOT_FOUND`;
  - AI failure path -> текущая retry/on_failure логика.

### Runtime gates/command
- `RuntimeGateDecisionServiceTest` и command runtime tests:
  - command: если summary есть, обязательный route проверяется;
  - command: если summary нет, success -> `on_success`, failure -> `on_failure`;
  - route unknown -> `TRANSITION_NOT_FOUND`.
  - gate rework: keep/discard обрабатываются по checkpoint-правилам, недоступный discard принудительно переключается в keep c аудитом.

### Schema validation
- тесты на каждую `step-summary-*.schema.json`.
- retry-policy с `NODE_SUMMARY_VALIDATION_FAILED` работает.

### Migration/cleanup
- тесты миграции/репозитория: колонки `pending_rework_instruction` и `pending_rework_session_policy` удалены;
- compile/runtime без обращений к удалённым полям `RunEntity`.
- отдельная проверка rollout: старый формат flow/snapshot не поддерживается и должен быть обновлён вручную (fail-fast с понятной ошибкой валидации).

---

## Аудит
При `TRANSITION_NOT_FOUND` писать событие с payload:
```json
{
  "requested_route": "on_bugfix",
  "available_routes": ["on_success", "on_failure", "on_rework"],
  "node_id": "ai-code-review"
}
```

---

## Verification
```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.flow.FlowValidatorTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunStepServiceTest" \
  --tests "ru.hgd.sdlc.runtime.RuntimeGateDecisionServiceTest" \
  --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest"

cd backend && ./gradlew test
```
