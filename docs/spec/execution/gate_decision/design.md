---
version: "1.0"
last_updated: 2026-11-22
---

# Дизайн: Gate Decision (Решение гейта)

## Обзор

Логика принятия решений по гейту разделена между `GateDecisionService` (точка входа), `GateDecisionPolicyService` (планирование доработки), `RevisitOrchestrationService` (откат рабочего пространства + повторный вход в ноду) и `GateTxService` (атомарные мутации состояния гейта). `RunStateTxService.applyTransition()` обрабатывает изменение состояния на уровне запуска.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `GateDecisionService` | Точка входа: `approveGate()`, `requestRework()`, `submitInput()` |
| `GateDecisionPolicyService` | `resolveReworkPlan()` — определяет целевую ноду, keepChanges, sessionPolicy |
| `RevisitOrchestrationService` | Откат рабочего пространства + аннулирование downstream checkpoint'ов + `applyTransition()` |
| `GateTxService` | Мутации состояния гейта (`openGate`, `approveGate`, `requestRework`, `markGateValidationFailed`) |
| `RunStateTxService.submitGateInputDecision` | Атомарное принятие input: проверка версий гейта/ноды/запуска, сохранение решения, перехода и аудита |
| `GateApproveCommitService` | Идемпотентный `git add -A` + approval commit с operation trailer; безопасный reuse чистого HEAD при retry |
| `GateSubmissionValidator` | Валидирует и применяет версии артефактов human_input к рабочему пространству |
| `GateStepSummaryBuilder` | Формирует step summary JSON для выполнений нод гейта |
| `GateTransitionService` | Вызывает `RunStateTxService.applyTransition()` для возобновления запуска |
| `HumanApprovalNodeExecutor` | Вызывает `RunStepService.skipOrOpenGate(HUMAN_APPROVAL)` |
| `HumanInputNodeExecutor` | Вызывает `RunStepService.skipOrOpenGate(HUMAN_INPUT)` |

---

## Схема БД — `gate_instances`

| Поле | Тип | Описание |
|------|-----|---------|
| `id` | UUID | PK |
| `run_id` | UUID | FK → runs |
| `node_execution_id` | UUID | FK → node_executions |
| `node_id` | VARCHAR | ID ноды в flow |
| `gate_kind` | ENUM | `HUMAN_INPUT` / `HUMAN_APPROVAL` / `AI_CLARIFICATION` |
| `status` | ENUM | GateStatus |
| `assignee_role` | VARCHAR | Роль, требуемая для принятия решения по гейту |
| `payload_json` | JSONB | Результат решения, комментарий, инструкция доработки |
| `opened_at` | TIMESTAMP | Когда гейт был открыт |
| `closed_at` | TIMESTAMP | Когда гейт был разрешён |
| `resource_version` | BIGINT | Оптимистическая блокировка |
| `clarification_turn` | INTEGER | Номер хода уточнения. Вместе с `node_execution_id` уникален |

---

## Поток одобрения

```
GateDecisionService.approveGate(gateId, ApproveGateCommand, user)
  1. Проверить: статус гейта = AWAITING_DECISION
  2. Проверить: пользователь имеет assigneeRole
  3. GateApproveCommitService.commitApprove():
       проверить точный trailer `HGSDLC-Approval-Operation`
       если чистый HEAD относится к той же операции → вернуть существующий SHA
       иначе:
       git add -A
       git commit -m "<approval template>\n\nHGSDLC-Approval-Operation: <run>:<gate>:<session|direct>"
       → возвращает commitSha
  4. Аудит: gate_approve_commit_created
  5. GateTxService.approveGate():
       status = APPROVED, closedAt = now
       payload = { comment, reviewed_artifact_version_ids }
       аудит: gate_approved
  6. finalizeGateDecision():
       node_execution.status = SUCCEEDED
       GateTransitionService.applyTransition(обработчик ON_APPROVE)
       run.status = RUNNING
```

---

## Поток доработки

```
GateDecisionService.requestRework(gateId, ReworkGateCommand, user)
  1. Проверить: статус гейта = AWAITING_DECISION
  2. Проверить: переход on_rework существует в flow
  3. GateDecisionPolicyService.resolveReworkPlan():
       targetNodeId  из обработчика on_rework
       keepChanges   из команды (по умолчанию false)
       sessionPolicy RESUME_PREVIOUS_SESSION / START_NEW_SESSION
  4. GateTxService.requestRework():
       status = REWORK_REQUESTED, closedAt = now
       payload = { mode, comment, instruction, session_policy_requested,
                   session_policy_effective, reviewed_artifact_version_ids }
       аудит: gate_rework_requested
  5. node_execution.status = SUCCEEDED
  6. RevisitOrchestrationService.revisit(...):
       если keepChanges=false → git reset --hard <pre_attempt_sha> + git clean -fd
       аннулировать downstream checkpoint'ы (удалить refs + очистить поля БД)
       сохранить reworkInstruction в run.pendingReworkInstruction (или добавить к featureRequest)
       applyTransition(targetNodeId) → run.status = RUNNING
```

---

## Поток отправки ввода

```
GateDecisionService.submitInput(gateId, SubmitInputCommand, user)
  1. Под workflow-блокировкой запуска проверить роль, версию и статус гейта
     (AWAITING_INPUT или FAILED_VALIDATION), заранее проверить переход ON_SUBMIT
  2. GateSubmissionValidator.applyAndValidateHumanInputSubmission():
       применить версии артефактов из формы к рабочему пространству
       если невалидно → GateTxService.markGateValidationFailed()
                        status = FAILED_VALIDATION → возврат (гейт остаётся открытым)
  3. Сформировать step summary
  4. RunStateTxService.submitGateInputDecision() — одна транзакция:
       повторно проверить версии/связи и статус WAITING_GATE
       gate.status = SUBMITTED, node_execution.status = SUCCEEDED
       run.status = RUNNING, currentNodeId = целевой узел ON_SUBMIT
       сохранить аудит gate_input_submitted, node_execution_succeeded, transition_applied
       при конфликте откатить всё; устаревший или отменённый submit → Conflict
  5. После commit и освобождения workflow-блокировок отправить GATE_DECIDED
```

---

## Уточнение действующей AI-попытки

`AiClarificationPolicy` применяет режим Run к конфигурации ноды из snapshot. `AgentPromptBuilder` подставляет единый путь `.hgsdlc/nodes/<nodeId>/attempt-<attemptNo>/step-summary.json`. `AiClarificationPaths` читает файл текущей попытки без перехода по симлинкам. Лимит обычного итога составляет 1,5 МиБ, лимит `needs_input` со встроенной `clarification.form` — 3 МиБ. Для `needs_input` runtime сверяет `step_id` и `attempt` и проверяет форму.

Валидатор Flow резервирует `step-summary.json` в корне попытки и отклоняет `produced_artifacts` с `scope: run`, если путь или glob указывает на этот файл. При rework перенос пропускает служебный файл. Перед ACP-ходом runtime очищает итог текущей попытки для записи нового результата.

`AiClarificationGateService` сериализует открытие, принятие ответа и захват продолжения через блокировку Run. Гейт хранит `original_form`, `summary` хода, `filled_form` и автора ответа. Уникальность пары исполнения и номера хода предотвращает повторное создание гейта. Доступность ответа и продолжения определяется состоянием Run, гейта и текущей попытки в БД с учётом `cleared_at`. Продолжение получает ответ из `filled_form` гейта по `runs.queued_gate_id`. Сессия, исходное состояние файлов и длительность активных ходов относятся к исходному исполнению ноды.

При завершении AI-ноды runtime проверяет выходы и маршрут, затем сохраняет итог в `node_execution.step_summary_json`. Run-scope ревью использует границы гейтов графа, поэтому включает итоговые артефакты AI-попытки с уточнениями.

Новые столбцы допускают `NULL` для существующих Run, попыток и гейтов. Применение схемы не преобразует их данные.

---

## Аннулирование downstream checkpoint'ов (keep_changes = false)

Ссылка: [node_checkpoint/spec.md §4.4](../node_checkpoint/spec.md).

1. Разрешить `pre_attempt_sha` для целевой ноды доработки из `refs/hgdlc/checkpoints/<runId>/<nodeId>/base`.
2. `git reset --hard <pre_attempt_sha>` + `git clean -fd`.
3. Для каждой ноды, выполнившейся после целевой ноды в фактическом пути этого запуска:
   - Удалить `refs/hgdlc/checkpoints/<runId>/<downstreamNodeId>/base`
   - Очистить `pre_attempt_sha` и `checkpoint_ref` в соответствующих записях `node_execution`.

---

## Маршрутизация инструкции доработки

```
POST /gates/{gateId}/rework  тело: { instruction, keepChanges }

если targetNodeId == flow.start_node_id:
    run.featureRequest += "\n---\n" + instruction   → появляется в разделе Task
иначе:
    run.pendingReworkInstruction = instruction       → появляется в разделе Clarification
```

Это разделение позволяет агенту отличить исходную задачу от последующей корректировки.

---

## Проектные решения

### Решение: Одобрение создаёт обычный git-коммит
**Выбор:** `git add -A` + `git commit` для каждой новой операции одобрения. Коммит получает точный operation trailer из run/gate/takeover-session; retry с чистым совпадающим HEAD возвращает его фактический SHA вместо второго `--allow-empty` коммита.
**Обоснование:** Создаёт проверяемую, именованную точку в истории git на границе решения человека и сохраняет её единственность при откате DB aggregate или частичном multirepo-сбое. SHA хранится в аудите для отслеживаемости. Другой trailer, новый базовый commit или новые изменения не переиспользуются. Без approval-коммита одобренное состояние существует только в рабочем дереве и было бы неотличимо от незакоммиченной работы.
**Альтернативы:** Без коммита при одобрении (коммит только на терминале) — отклонено, так как diff на следующем гейте включал бы изменения всех предыдущих нод, делая ревью неуправляемым.

### Решение: Маршрутизация инструкции доработки по целевой ноде
**Выбор:** Если цель — start_node → добавить к `featureRequest`; иначе хранить как `pendingReworkInstruction`.  
**Обоснование:** Добавление к `featureRequest` сохраняет исходную задачу с корректировками прямо в ней (естественно для полного перезапуска). Отдельное хранение в `pendingReworkInstruction` позволяет нодам частичной доработки различать «исходную задачу» и «корректировку» в структуре промпта.  
**Альтернативы:** Всегда добавлять к featureRequest — отклонено, так как downstream-корректировки теряют семантику «корректировки» и агент не может отличить первый проход от доработки в промптах.

### Решение: `FAILED_VALIDATION` не закрывает гейт
**Выбор:** Некорректные отправки устанавливают статус `FAILED_VALIDATION`, но запись гейта остаётся открытой.  
**Обоснование:** Оператор должен иметь возможность исправить и повторно отправить без новой записи гейта или повторного выполнения ноды. Закрытие и повторное открытие создало бы запутанную историю.  
**Альтернативы:** Закрыть гейт и открыть с новой записью — отклонено из-за ненужного роста истории.
