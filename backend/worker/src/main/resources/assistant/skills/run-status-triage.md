---
name: run-status-triage
description: "Диагностика по статусу запуска, коду ошибки, состоянию ACP, гейту, аудиту и логу попытки."
---

Опирайся на видимые `RUN.status`, `RUN.errorCode`, `RUN.acpProcessStatus`, статус гейта, аудит и лог попытки. Полный список статусов — в `run.md`. Оператор может посмотреть владельца в карточке Run и его состояние в «Настройки → Мониторинг».

## Очередь и недоступность владельца

- `CREATED` означает, что Run назначен, а рабочая копия подготавливается в `<workspaceRoot>/runs/<runId>/` на томе владельца. При ошибке ищи `run_failed` и код подготовки. Временно недоступный владелец сохраняет назначение.
- `QUEUED` означает ожидание следующей работы у владельца: ноды, принятого решения гейта или повтора. Нехватка ACP-слота — одна из причин. Для её подтверждения проверь очередь и пул ACP этого воркера. Диспетчер сам заберёт работу после освобождения ёмкости.
- `503 run_worker_unavailable` при чтении файла, diff или лога означает, что файловая операция сейчас не получила доступ к владельцу. Сохранённая карточка Run может открываться. Проверь доступность воркера и его workspace. При создании Run тот же код обозначает отсутствие подходящего готового воркера на момент назначения.

## RUNNING и CRASHED

- При `RUNNING` проверь последнюю активность по логу и аудиту. Долгая команда, активный ACP-процесс и пустой лог требуют проверки времени исполнения и состояния владельца.
- После прерванного исполнения сверка воркера фиксирует `CRASHED` с кодом `RUNTIME_CRASHED` и аудитом `run_crashed`. Причина может быть `worker_restart_reconciliation` или `worker_shutdown`.
- Для допустимого обычного Run выбери Recover. Он ставит Run в очередь того же владельца. Для прерванной AI- или command-попытки нужен checkpoint. Для Debug Run используй продолжение с выбранной попытки.
- Если воркер остаётся в `STARTING` после аварии, оператор проверяет привязку workspace, настройки и подтверждение выхода прежних писателей. Готовность API сама по себе не подтверждает, что владелец готов выполнять Run.

## WAITING_GATE — гейт
Норма: `RUN.status=WAITING_GATE`, node WAITING_GATE, `gate.status=AWAITING_DECISION/AWAITING_INPUT`, audit `gate_opened`, есть `assigneeRole` + `openedAt`. Действовать может только `assigneeRole` или платформенный оператор; «Waiting for <role>» = текущий пользователь не может. Действие по `gateKind`: human_approval → approve/rework; human_input → submit input.

Принятая команда может ждать применения на владельце. Сверь обновлённый статус, результат команды и аудит перед повторной отправкой решения.

Прочие `validation_error` по гейту (гейт остаётся открытым/доступным — можно повторить):
- «Invalid run flow_snapshot_json» / «Flow nodes are empty» до любых мутаций → восстановить snapshot или пересоздать run (оператор).
- human_input: «no modifiable artifacts» / «not allowed for this gate: <key>» / «Invalid content_base64» / обязательные поля blank → сабмитить ровно объявленные editable-артефакты, корректный base64.
- «Current gate node is not human_input» / «Gate is not human_input» → для approval-гейта использовать Approve, не Submit.
- «on_rework transition is not configured» → Approve/Takeover (или оператор добавит on_rework).
- rework `session_policy`: `keep_changes`/`session_policy` required; `resume_previous_session` только для AI-target с существующей сессией.
- «Run has no repository workspaces» (takeover) → takeover невозможен, использовать Approve/Rework.
- git при Approve: «Runtime local git identity is empty» / «git add/commit/rev-parse failed» → задать git identity, устранить git-ошибку, повторить (idempotent). audit `gate_approve_commit_created` НЕ пишется при ошибке.
- commit-template: «rendered an empty message» / «template failed» → починить шаблон `human_approval_commit_message`.

## Публикация

- `WAITING_PUBLISH` с `publishStatus=PENDING` ждёт воркера. `publish_started` и `publishStatus=RUNNING` означают, что публикация выполняется.
- При восстановлении владельца начавшаяся и прерванная публикация переходит в `PUBLISH_FAILED` с `PUBLISH_INTERRUPTED`. Проверь вкладку публикации и используй Retry publish.
- `AWAITING_MERGE` означает, что PR группы открыты. Когда все PR слиты, Run переходит в `COMPLETED`. Если PR закрыт без слияния, после сверки Run переходит в `PUBLISH_FAILED`. Диагностика шагов и кодов — в `run-publish-codes`.

## WAITING_EXTERNAL_GATE

Владелец ждёт ответ CI или применяет сохранённый результат. Журнал попытки доступен на вкладке External Gates. При `DELIVERY_UNKNOWN` проверь внешнюю систему перед командой Retry dispatch.

## HUMAN_TAKEOVER
Ручной takeover процесса рана человеком. Разбор действий и симптомов — см. `run-actions-and-symptoms.md`. Здесь только: run в HUMAN_TAKEOVER после `startTakeover`; завершается `completeTakeover`. `validation_error` «Gate takeover payload is incomplete» / «Takeover metadata is missing for repository <alias>» → payload утерян, штатно не откатить (оператор: Cancel или восстановить payload).

## STOPPING и CANCELLED

Stop сохраняет команду, и карточка показывает `STOPPING`. После подтверждения остановки процессов владелец закрывает открытые гейты и фиксирует `CANCELLED`. Если владелец недоступен, проверь его состояние и дождись продолжения принятой остановки. Для остановленного Debug Run отдельно проверь возможность продолжения с checkpoint.

## COMPLETED-misleading
- **publish-local-all-skipped**: run COMPLETED, `publishMode=local`, но коммит тихо пропущен для воркспейса без git-репозитория — audit `publish_commit_skipped {reason=workspace_not_git_repository}` (RunPublishService). Пользователь может ожидать коммит/ветку, которой нет. Проверяй наличие git-репо у run, прежде чем утверждать, что изменения закоммичены.

## Сигналы авто-retry
- `node_auto_retry_scheduled {node_id, error_code, attempts, used_retries, retry_no}`: НЕ ошибка — Run возвращается в очередь, затем создаётся новый attempt (attemptNo+1). `capacity_requeue`-отмены неудачей не считаются.
- `node_auto_retry_exhausted` → лимит исчерпан. Исходный код ноды сохраняется, Flow идёт на терминальную ноду сбоя или завершается в `FAILED`.

## acpProcessStatus flips (НЕ run/node errorCode)
`SUSPENDED`/`STOPPED` — значения `run.acpProcessStatus`, не errorCode. Run при этом может быть в нормальном статусе.
- **acp-sweeper-session-loss → SUSPENDED**: `AcpProcessSweeper` каждые 60с суспендит IDLE-процессы gate-wait-ранов старше `acp_gate_idle_timeout_seconds`; тёплая сессия уничтожена → последующий `resume_previous_session` может упасть с `AGENT_SESSION_RESUME_FAILED`. Для долгих гейтов поднять `acp_gate_idle_timeout_seconds` или использовать `new_session`.
- **acp-mcp-fingerprint-recycle → STOPPED**: fingerprint MCP-конфига изменился между попытками → старый процесс уничтожен (STOPPED, маркер «MCP configuration changed»), стартует свежий; сессия/контекст потеряны. Не менять `mcp_servers` во время run.
- **recovery-acp-orphan-cleanup**: после рестарта acpProcessStatus → SUSPENDED (non-terminal run) или STOPPED (terminal), `acpProcessPid → null`. Намеренная сверка; для CRASHED-ранов STOPPED корректен; Recover пересоздаст ACP-процесс на следующем AI-tick.

## Действия после ошибки

- `FAILED`: Retry при подходящем коде и доступном checkpoint. Иначе запускают новый Run после устранения причины.
- `CRASHED`: Recover для допустимого обычного Run. Debug Run продолжают с checkpoint.
- `PUBLISH_FAILED`: Retry publish. Причина и этап указаны в `publish_failed`.
- При очищенном workspace используйте новый Run. При временной недоступности воркера сначала проверьте состояние владельца.
