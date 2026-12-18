---
version: "1.0"
last_updated: 2026-12-18
---

# Дизайн: Gate Decision (Решение гейта)

## Обзор

Решение принимается в `OwnedGateAdmission` под блокировками Run и гейта через `OperationGateway`. Принятая команда записывается вместе с receipt и пробуждением владельца. Файловые операции выполняет назначенный Worker, итоговые DB-переходы проверяют owner fence.

---

## Ключевые классы

| Класс | Ответственность |
|-------|----------------|
| `OwnedGateAdmission` | `acceptApproval()`, `acceptRework()`, `acceptInput()` — проверка доступа, состояния и версии, запись принятой команды |
| `GateDecisionPolicyService` | `resolveReworkPlan()` — определяет целевую ноду, keepChanges, sessionPolicy |
| `OwnedGateApprovalApplier` | Применяет принятую approval/rework команду на рабочем пространстве владельца |
| `GateDecisionPreparation` / `GateReworkWorkspacePreparation` | Approval commit, подготовка отката и downstream checkpoint'ов |
| `OwnedGateApprovalTransitions` / `GateDecisionTxService` | Fenced завершение approval/rework, запись состояния, перехода и аудита |
| `OwnedGateInputApplier` / `OwnedGateInputTransitions` | Применение принятых файлов, проверка и атомарное завершение input либо возврат к открытому гейту |
| `GateTxService` | Мутации состояния гейта |
| `GateApproveCommitService` | Идемпотентный approval commit с operation trailer |
| `GateStepSummaryBuilder` | Формирует step summary JSON для выполнений нод гейта |
| `RunStepService` / `OwnedHumanGateOpening` | Открывают HUMAN_APPROVAL/HUMAN_INPUT в текущем owner execution |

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

1. `OwnedGateAdmission.acceptApproval()` проверяет статус, права и версию гейта, фиксирует принятую команду с идентичностью автора и снимком ревью. После commit владелец получает wake.
2. `OwnedGateApprovalApplier` проверяет текущего владельца и снимок ревью. `GateDecisionPreparation.prepareApproval()` выполняет approval commit через `GateApproveCommitService`. Повтор той же операции с чистым HEAD и совпадающим trailer переиспользует существующий SHA.
3. `OwnedGateApprovalTransitions.finishApproval()` повторно проверяет fence и версию гейта. `GateDecisionTxService.completeAcceptedGateApproval()` сохраняет одобрение, завершение попытки, переход и аудит. При изменении снимка ревью команда получает conflict, Run возвращается к открытому гейту.

---

## Поток доработки

1. `OwnedGateAdmission.acceptRework()` проверяет доступ и статус, разрешает переход с `GateDecisionPolicyService`, фиксирует целевую ноду, checkpoint, инструкцию, keepChanges и session policy в принятой команде.
2. `OwnedGateApprovalApplier` сверяет замороженный checkpoint и сессию. `OwnedGateApprovalTransitions.armRework()` резервирует действие перед файловой операцией.
3. `GateDecisionPreparation.prepareRework()` готовит откат через `GateReworkWorkspacePreparation`. При keepChanges=false восстанавливаются зафиксированные SHA и записывается прогресс по репозиториям.
4. `OwnedGateApprovalTransitions.finishRework()` проверяет fence и завершает решение через `GateDecisionTxService.completeAcceptedGateRework()`, сохраняет переход и аудит.

---

## Поток отправки ввода

1. `OwnedGateAdmission.acceptInput()` проверяет роль, версию, статус гейта и переход ON_SUBMIT, сохраняет принятые файлы и команду.
2. `OwnedGateInputApplier` применяет файлы на рабочем пространстве назначенного владельца, проверяет их состояние и валидность.
3. `OwnedGateInputTransitions.finishApplied()` в транзакции повторно проверяет fence, связи и принятый input. Записывает версии артефактов и вызывает `GateInputTxService.completeGateInput()` для завершения гейта и попытки, перехода и аудита.
4. При конфликте или ошибке валидации `OwnedGateInputTransitions.returnToGate()` фиксирует результат и возвращает Run к открытому гейту. Повторная команда проходит действующие проверки доступа и версии.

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
