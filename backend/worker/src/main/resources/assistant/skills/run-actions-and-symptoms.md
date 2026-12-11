---
name: run-actions-and-symptoms
description: "Режим разбора: ПО ЖАЛОБЕ ПОЛЬЗОВАТЕЛЯ / ОШИБКЕ ДЕЙСТВИЯ / НЕ-ОШИБОЧНОМУ СИМПТОМУ (без `run.errorCode`). Применяется, когда пользователь нажал действие"
---

# run-actions-and-symptoms — скилл разбора проблем

Для `RUN.debugMode=true`/FLOW_DEBUG сначала читай `flow-debug`. DEBUG_CONTINUATION_REQUIRED означает запрет обычных Retry/Recover: нужен выбор checkpoint через «Продолжить с ноды». Таблицы восстановления ниже описывают обычные run.

Режим разбора: ПО ЖАЛОБЕ ПОЛЬЗОВАТЕЛЯ / ОШИБКЕ ДЕЙСТВИЯ / НЕ-ОШИБОЧНОМУ СИМПТОМУ (без `run.errorCode`). Применяется, когда пользователь нажал действие и получил HTTP 4xx, либо «зелёный ран выглядит неправильным». Дополняет run.md матрицей 4xx-гардов действий и диагностикой «ран зелёный, но чего-то не хватает».

## Что наблюдать в page_data
- `RUN.status` (полный список значений — в `run.md`, здесь не дублируется), `RUN.errorCode`, `RUN.errorMessage`, `RUN.currentNodeId`, `RUN.acpProcessStatus`.
- `GATE.status`, `GATE.gateKind` (`human_approval|human_input`), `GATE.assigneeRole`.
- `AUDIT.eventType` + замаскированный payload; `NODE_LOG.content` (хвост, замаскирован).
- Коды из сообщений об ошибке действия — дословно: `conflict|unprocessable_entity|forbidden|not_found|ACP_*|MCP_*|PRE_ATTEMPT_SHA_NOT_FOUND|failed_to_create|fallback_current_model`.

Принцип: жалоба → наблюдаемый сигнал (status/code/audit) → ПОЧЕМУ (путь в коде) → что делать. Ассистент НЕ зовёт API и НЕ видит экран — только советует; действует пользователь.

## 1. Решающая лестница

### По RUN.status — какое действие валидно

| RUN.status | Смысл | Валидное действие | Невалидное → ошибка |
|---|---|---|---|
| `CREATED` | не стартовал | (тело недоступно) | — |
| `RUNNING` | агент/команда выполняется | Cancel | Recover/Retry/Takeover → 409 |
| `QUEUED` | ждёт слота | Cancel (Resume для QUEUED НЕ работает — `resumeRun` не обрабатывает его, поднимает только scheduler) | Retry/Recover → 409 |
| `WAITING_GATE` | гейт открыт | approve/rework, submit, Start takeover, gate ask | Complete takeover → 409 |
| `HUMAN_TAKEOVER` | оператор ведёт | Complete takeover | любое иное тело → 409 |
| `WAITING_PUBLISH` / `PUBLISH_FAILED` | публикация | Retry publish | Retry run/Recover → 409 |
| `AWAITING_MERGE` | PR-группа открыта (wire `awaiting_merge`), publish уже SUCCEEDED, ждёт ручного мёрджа в SCM-хосте | Cancel (мёрдж — в SCM-хосте; когда смёрджены все PR, шедулер завершит ран `completed` сам) | Retry publish/Retry/Recover → 409 |
| `CRASHED` | процесс умер | Recover | Retry/Takeover → 409 |
| `FAILED` | запуск упал | Retry (если errorCode retryable + AI/command + checkpoint); Сохранить в `failure/<runId>` (если режим не LOCAL, Run-каталог существует и не очищен, есть `repoUrl`) | Recover/Retry publish → 409 |
| `COMPLETED` / `CANCELLED` | терминал | (тело недоступно) | — |

### По AUDIT.eventType

- `node_validation_failed` → гейт `human_input` перешёл в `FAILED_VALIDATION`, ввод отклонён (required-артефакт отсутствует/пуст/не изменён). Гейт НЕ закрыт — пересабмить с реальным содержимым.
- `node_validation_ignored` → soft-ветка «зелёный ран с дырой» — разбор в §2.6.
- `human_takeover_validation_failed` → Complete takeover отклонён (sha/branch/commits mismatch); ран остался `HUMAN_TAKEOVER`, повторяемо. См. §2.3.
- `human_takeover_fetch_failed` → git fetch/reset упал на Complete; ран `HUMAN_TAKEOVER`, детали в payload.
- `token_usage_unavailable` / `token_usage_capture_failed` → 0 токенов у finished AI-ноды; не баг выполнения.
- `step_summary_missing` → агент не записал STEP_SUMMARY; нефатально, если не нужен dynamic-роутинг.
- `ai_static_route_ignored` → static-маршрутизация: route агента отброшен, взят on_success. Косметика.
- `failure_snapshot_captured` / `failure_snapshot_push_result` → по alias видны закреплённый SHA и подтверждённый результат удалённой отправки; это отдельное действие для `FAILED`, не событие обычной публикации.
- `failure_snapshot_local_discarded` → обычная очистка рабочего каталога по возрасту/нехватке места удалила неотправленный локальный SHA; повтор push этого снимка недоступен. Уже отправленная удалённая ветка сохраняется.

## 2. Каталог кодов и действий

### 2.1 Действие по гейту — HTTP 4xx

| Код / исключение | Симптом | Почему | Что делать | Ноды |
|---|---|---|---|---|
| `conflict` (ConflictException) — «expected_gate_version mismatch» | 409 на approve/submit/rework/start-takeover/complete-takeover | Оптимистичная блокировка: `gate.resourceVersion != expectedGateVersion` (двойной клик / второй оператор). Проверяется до мутаций → состояние консистентно (GateDecisionPolicyService). | Перечитать гейт (обновить версию) и повторить; если уже закрыт — он закрыт. | human_approval, human_input |
| `conflict` — «Gate is not awaiting decision» / «Gate is not accepting input» / «Run is not waiting at a gate» | 409: гейт уже обработан (APPROVED/REWORK/SUBMITTED/CANCELLED) либо run не WAITING_GATE | Статус-гард; мутации не было. | Обновить UI; повторное действие не нужно. | human_approval, human_input |
| `unprocessable_entity` (UnprocessableEntityException) — «Required human_input artifact missing/empty/was not modified» | 422; `GATE.status=FAILED_VALIDATION`, аудит `node_validation_failed` | required-артефакт отсутствует/пуст/не изменён (checksum совпала с до-правки). Гейт НЕ закрыт (GateSubmissionValidator). | Заполнить артефакт реальным содержимым (не пустым, не идентичным) и снова Submit — `FAILED_VALIDATION` принимает ввод. | human_input |
| `unprocessable_entity` — «Gate ask requires an upstream agent session» / «Gate ask session is not available for this gate» | 422 в чате Ask; run WAITING_GATE, гейт открыт | Нет upstream SUCCEEDED AI-исполнения с agentSessionId, либо выбранный sessionId не среди доступимых (GateAskService). | Сначала прогнать AI-ноду (создать сессию), затем Ask; иначе Request Rework / Human Takeover. Не предлагать Ask без upstream AI. | human_approval, human_input |
| `forbidden` (ForbiddenException) — «Actor role is not allowed for this gate» / «Actor role is not allowed as gate assignee» | 403; настройки ролей в сохранённом flow snapshot | Для human_input роль отсутствует в полном `allowed_roles`; для human_approval не совпадает с явным `assignee`. Дефолт обоих типов разрешает TEAM_MEMBER, DEV, QA, SA; scalar `GATE.assigneeRole` не отражает весь дефолт. | Позвать пользователя с нужной ролью; ADMIN/FLOW_CONFIGURATOR действуют как operator. | human_approval, human_input |
| `not_found` (NotFoundException) — «Gate/Run/NodeExecution not found: <id>» | 404 на любой gate-операции | Ссылочные данные отсутствуют (устаревший id, удалён). | Перезагрузить run-view; убедиться, что run/гейт не удалены. | human_approval, human_input |

### 2.2 Recovery / retry / revisit — гарды (409/400, без errorCode на ране)

| Действие-ошибка | Симптом (сообщение) | Почему | Что делать |
|---|---|---|---|
| Действие у очищенного рана | 409 «Run workspace was cleaned: node retry is unavailable, restart the whole flow instead» (retry) / «...run continuation is unavailable...» (resume, recover, retry publish, takeover, approve/submit/rework) | Воркспейс рана удалён retention/low-space-зачисткой (`runs.cleared_at` проставлен, RunWorkspaceCleanupService). Ретраить узлы и продолжать ран нельзя. | Для терминальных ранов (failed/crashed и т.п.) — repeat-run на странице рана; для гейт-веток (waiting_gate/human_takeover) — сначала Cancel, затем запуск Flow заново через run-launch. |
| Снимок ошибки недоступен | 409 «Failure snapshot is unavailable for this run» | Для `POST /api/runs/{runId}/failure-snapshots` требуются `FAILED`, режим не `LOCAL`, `cleared_at=null`, существующий Run-каталог и `repoUrl` хотя бы одного выбранного репозитория (FailureSnapshotService). Ни `errorCode`, ни `publishStatus`, ни checkpoint не участвуют. | Обновить Run; если каталог очищен — старые файлы не вернуть действием снимка. Сохранённую ранее удалённую ветку `failure/<runId>` проверять в Git. |
| Снимок не захвачен | 409 «No selected repository could be captured» либо результат с ошибкой alias | Checkout/remote репозитория отсутствует или непригоден; endpoint проверяет их отдельно от флага доступности. | Проверить состояние каждого alias и SCM, исправить checkout/подключение и запустить новое подтверждение при необходимости. |
| Отправка снимка частичная или не подтверждена | `status=partial/failed`, `push_status` и `error_code` по alias | Некоторые SHA захвачены, но их наличие в удалённой `failure/<runId>` не подтверждено. | Не объявлять успех до подтверждённого SHA по каждому alias. Устранить причину и нажать «Повторить push» для того же `operationId`: используется закреплённый SHA, рабочее дерево повторно не читается. После HTTP timeout проверить `GET /api/runs/{runId}/failure-snapshots/by-request/{requestKey}` с исходным `Idempotency-Key`; `PENDING` опрашивать до результата. |
| Локальный снимок утрачен | `LOCAL_SNAPSHOT_EXPIRED` / `LOCAL_SNAPSHOT_DISCARDED_LOW_SPACE` | Обычная очистка по возрасту/нехватке места удалила локальный SHA до подтверждённого push. | Повтор push для этого alias уже недоступен. Проверить ранее отправленные SHA в удалённой ветке; для новых файлов нужен новый Run. |
| Recover вне CRASHED | 409 «Recovery is allowed only for crashed runs» | `recoverCrashedRun` требует status==CRASHED (RunLifecycleService). | FAILED→Retry; PUBLISH_FAILED→Retry publish; QUEUED→ждать слот/Cancel (Resume бесполезен). |
| Retry вне FAILED | 409 «Retry is allowed only for failed runs» | `retryRun` требует status==FAILED. | CRASHED→Recover; PUBLISH_FAILED→Retry publish; QUEUED→ждать слот/Cancel (Resume бесполезен). |
| Retry publish на `awaiting_merge` | 409 «Retry publish is allowed only for PUBLISH_FAILED or WAITING_PUBLISH runs» | publish уже SUCCEEDED — PR-группа открыта, ретраить пайплайн нечего (RunPublishService.retryPublishLocked). | Ждать мёрджа (шедулер завершит ран `completed`, audit `publish_pr_group_merged`) либо Cancel; PR, закрытый без мёрджа, при новом publish-проходе пересоздаётся (audit `publish_stale_pr_recreated`). |
| Retry неподдерживаемого errorCode | 409 «Retry is not supported for error code: <RUN.errorCode>» | errorCode не в `runtime-retryable-node-error-codes` (RuntimeRetryProperties). | Стартуй новый ран; либо оператор добавляет код в allowlist. |
| Retry без failed-execution | 409 «No failed node execution found for retry» | Нет FAILED NodeExecution с тем же errorCode (история счищена / рассинхрон). | Стартуй новый ран. |
| Retry rollback не-AI/command | 400 «Manual retry rollback requires AI or command execution» | rollback-путь определён для AI- и command-нод (RevisitWorkspaceService). Командный ретрай откатывает git-воркспейс к pre-attempt чекпоинту, но внешние сайд-эффекты команды (deploy/publish/API) выполнятся повторно — ответственность оператора. | Для остальных видов сбоя — править flow и новый ран. |
| `PRE_ATTEMPT_SHA_NOT_FOUND` | 400 «PRE_ATTEMPT_SHA_NOT_FOUND: pre-attempt checkpoint is missing/execution not found for node <id>» | У целевой NodeExecution нет `preAttemptSha` (checkpoint не создан/инвалидирован) (RevisitWorkspaceService). Код встроен в сообщение ValidationException, не в поле рана. | Выбрать цель с checkpoint; иначе — новый ран. При rework: `keep_changes=true` скипает rollback. |
| revisit без target | 400 «target_node_id is required for revisit» | Revisit требует конкретной цели (RevisitOrchestrationService). | Указать ai/command-ноду целью. |
| revisit не тот kind | 400 «revisit target must be ai or command: <id>» | Rollback осмыслен только для ai/command. | Выбрать ai/command-ноду. |
| revisit цели нет во flow | 400 «Invalid run flow_snapshot_json» / «Node not found in flow: <id>» | Снапшот повреждён/пуст либо id устарел. | Снапшот повреждён — cancel+новый; иначе выбрать существующий id. |

### 2.3 Takeover lifecycle — 409/400

| Симптом (сообщение) | Почему | Что делать |
|---|---|---|
| 409 «Run is not waiting at a gate» (Start) | `startTakeover` требует status==WAITING_GATE (HumanTakeoverService). | Дождаться WAITING_GATE; если уже HUMAN_TAKEOVER — Complete. |
| 409 «Run is not in human takeover» (Complete) | `completeTakeover` требует status==HUMAN_TAKEOVER. | Если WAITING_GATE — сначала Start; если завершён — refresh. |
| 409 «Gate is not awaiting decision» / «Gate is not in takeover» / «expected_gate_version mismatch» | Гарды GateDecisionPolicyService (kind/status/версия). | Refresh gate view, повторить с актуальной версией; если гейт уже обработан — не повторять. |
| 400 «Run has no repository workspaces» (Start) | Нет RunRepositoryEntity (HumanTakeoverService). | Cancel + пересоздать ран с выбранным репозиторием. |
| 400 «Gate takeover payload is incomplete» (Complete) | В payload гейта нет takeover_branch/base_head_sha/remote_name. | Cancel + re-Start takeover (пересоздать payload). |
| 400 «Takeover metadata is missing for repository <alias>» (multirepo) | Не все репозитории в takeover-метадате. | Cancel + re-Start (состав репо изменился после Start). |
| 409 + аудит `human_takeover_validation_failed` — «expected_remote_head_sha mismatch» | Кто-то запушнил takeover-ветку после Start; UI sha устарел (HumanTakeoverService). | Refetch remote head, повторить Complete с верным sha (или без него). |
| 409 + аудит `human_takeover_validation_failed` — «Takeover branch diverged from the stored baseline head» | remoteHeadSha не потомок baseHeadSha (force-push/rebase ветки). | Rebase ветку на baseline, либо cancel + новый takeover. |
| 409 + аудит `human_takeover_validation_failed` — «Takeover branch has no new commits to continue» | Ни один репо не изменился и `allow_unchanged_takeover=false`. | Сделать коммит и повторить, либо `allow_unchanged_takeover=true`. |
| 400 (ValidationException) — «Failed to resolve approve commit sha» / «Approve git command failed» / «Runtime local git identity is empty» / approval-template пуст / takeover session id missing или invalid (Complete) | Approval Git-шаг не завершён. Уже созданные repo-коммиты имеют точный operation trailer; при retry чистый совпадающий HEAD переиспользуется с фактическим SHA, поэтому частичный multirepo-сбой не дублирует их. | Refresh и повторить Complete; для session-id ошибки cancel + re-Start takeover, иначе задать local identity / починить approval-шаблон или hook. Другой marker и новые workspace-изменения намеренно создают новый commit. |
| 400 «Transition target is missing for on_approve» (Complete с approve) | Approval aggregate проверяет переход до записи; gate/node/run/schedule/transition/audits коммитятся одной транзакцией, поэтому ошибка или поздний конфликт откатывают весь aggregate. | Исправить `on_approve` в published flow, refresh gate/run и повторить Complete с актуальной версией. Если обнаружено старое неконсистентное состояние — не считать его штатным исходом: собрать диагностику и эскалировать. |

### 2.4 Create-run / schedule

| Код / симптом | Почему | Что делать |
|---|---|---|
| `failed_to_create` (schedule lastRunStatus) | createRun упал при диспетчизации (flow unpublished/deprecated, project archived, parallel-blocking, validation) (RunScheduleService). | Открыть schedule: проверить flow published & active, project ACTIVE, нет blocking run; затем Trigger now. |
| NotFoundException 404 «Project/Flow not found» | id/canonicalName не резолвятся (RunLifecycleService). | Выбрать существующий проект / published flow. |
| 409 «Cannot start run for target branch <b>: blocking run <id> is in status <s>» | allowParallelRuns=false и есть активный ран на той же ветке (RunStatus.parallelBlockingStatuses включает PUBLISH_FAILED) (RunLifecycleService). | Resolve blocking run (Cancel / Retry publish / завершить), либо debug-mode / другая ветка / `allow_parallel_runs`. |
| 400 validation — required-поле / env-keys>100 / invalid mode enum / work_branch==target_branch / work_branch при мультирепо PR (репозиториев >1) / archived project / flow not published,no nodes / missing env vars / repo alias / primary branch | CreateRunValidator / MultirepoFlowPathService / RunRepositorySelectionService отвергают ввод до записи рана. Мультирепо PR-группа требует детерминированных work-веток `run/<runId>` (общая кастомная ветка сломала бы find-or-create PR при retry). | Заполнить форму по сообщению; env ≤100; work_branch ≠ target; для publish_mode=pr с несколькими репо work_branch не задавать; publish_mode ∈ {local,branch,pr,direct_push}. |
| 400 «Invalid cron_expr» / «Invalid timezone» / «Schedule is paused» | Spring CronExpression / ZoneId отвергают; triggerNow требует ACTIVE (RunScheduleService). | 6-полевой Spring cron (`sec min hour day mon dow`); IANA-зона; resume перед Trigger now. |
| OptimisticLockingFailureException (лог «schedule_lock_conflict») | Два тика / triggerNow столкнулись на одной строке (RunScheduleDispatchJob). | Ничего; следующий fire проходит штатно. |
| RuntimeException (лог «schedule_dispatch_failed» каждые ~15с, nextFireAt не двигается) | dispatchDueSchedule упал до пересчёта nextFireAt (повреждённый cron/timezone в БД) → @Transactional откат. | Pause или delete+recreate schedule. |

### 2.5 ACP chat / ask-agent (НЕ body рана)

| Код | Симптом | Почему | Что делать |
|---|---|---|---|
| `ACP_CLIENT_GONE` | NDJSON-стрим чата оборвался без error-line; частичный ответ сохранён; сессия/процесс живы (только assistant chat) | Браузер дисконнектнулся; heartbeat ping fail → cancel → abortPending (AssistantController / AssistantAcpSessionStore). | Просто послать следующее сообщение — тёплая сессия переиспользуется. |
| `ACP_ASSISTANT_FAILED` — «Assistant session failed: …» | Ошибка создания ACP-сессии | Agent CLI не установлен / spawn IOException (AssistantAcpSessionStore.createSession). | Установить настроенный agent CLI на бэкенд-хосте (должен резолвиться под `bash -lc`), переотправить. |
| `ACP_ASSISTANT_FAILED` — «Assistant turn failed: …» | Не-AcpRuntimeException в ходе turn | Прочее исключение во время prompt (AssistantAcpSessionStore). | Прочитать cause, повторить. |
| иной ACP-код (напр. `ACP_TIMEOUT`, `ACP_PROCESS_TERMINATED`) | NDJSON несёт исходный код напрямую | AcpRuntimeException пробрасывается как есть; AssistantController.errorCode возвращает исходный код, НЕ оборачивая в ACP_ASSISTANT_FAILED. | Применить фикс для этого кода. |
| `ACP_ASK_SESSION_MISSING` / 422 «Gate ask requires an upstream agent session» | gate-ask не находит upstream SUCCEEDED AI-сессии | Нет agentSessionId выше по потоку (GateAskService.resolveAskSessionContext; код `ACP_ASK_SESSION_MISSING` в AcpRuntimeAdapter — защитный гард, недостижим через GateAskService). | Сначала прогнать AI-ноду, затем Ask; иначе Rework / Takeover. |
| `ACP_WRITE_DENIED` | «Ask-agent turns cannot write files» | handleWriteTextFile запрещён при turnPolicy==ASK_AGENT — ask-agent read-only (AcpClientSideConnection). | Не поручать ask-agent запись; для правок — полноценная AI-нода. |
| `ACP_CALLBACK_WITHOUT_TURN` | JSON-RPC -32603 «ACP callback received without an active turn» в agent stderr / NODE_LOG | session/request_permission или fs/write_text_file пришёл при activeTurn==null (после abort). fs/read_text_file НЕ триггерит (AcpClientSideConnection). | Обычно ничего; если агент застрял — cancel/retry ноду. |

### 2.6 Зелёный ран — некодовые предупреждения (audit / mcp_snapshot warnings)

⚠ Первые три строки (MCP) из page_data НЕ наблюдаемы — `mcp_snapshot` в контекст не инлайнится: не диагностируй MCP-коды из контекста и не называй код по догадке; триажь по жалобе пользователя («нет MCP-инструментов у агента») и направляй в Settings→MCP / лог агента в UI. Остальные сигналы таблицы — из AUDIT-блока.

| Сигнал | Почему | Что делать |
|---|---|---|
| warning `MCP_REF_NOT_FOUND` (mcp_snapshot, ref в skipped_refs) | MCP-сервера с таким canonical name нет в настройках (либо конфиг silently dropped) (McpRunSnapshotService). | Создать/включить сервер с этим name в Settings→MCP; если существует — пересохранить его config_json валидным JSON; перезапустить ран. |
| warning `MCP_REF_DISABLED` | Сервер есть, но `enabled=false`. | Включить сервер, перезапустить ран (snapshot пересоздастся). |
| MCP-инструментов нет, snapshot валиден, resolved_refs непусты | coding_agent не в {claude,qwen,gigacode,codex} → materialize вернул пустой конфиг молча (McpWorkspaceMaterializer). | Проверить `coding_agent` flow на опечатку/регистр. |
| аудит `node_validation_ignored` (validation_type produced_artifact/expected_mutation, required=true) | `fail_on_missing_declared_output=false` / `fail_on_missing_expected_mutation=false`: required артефакт/мутация отсутствует, но нода SUCCEEDED. ИСКЛЮЧЕНИЕ: rework-keep baseline-missing — всегда hard fail. | Если артефакт критичен — вернуть флаг в true и перезапустить; иначе это ожидаемое предупреждение. |
| аудит `node_validation_ignored` (validation_type expected_mutation_glob_scan) | Плановая телеметрия glob-сканирования (ArtifactMaterializer). | Ничего; если changed_count=0 при ожидаемой мутации — проверь агента. |
| аудит `ai_static_route_ignored` | routing_type=static, агент выдал route → отброшен, взят on_success. | Косметика; для поведения route — переключить ноду на routing_type=dynamic. |
| аудит `step_summary_missing` | Агент не записал STEP_SUMMARY / step-summary.json (AiNodeExecutionService). | Если dynamic-роутинг/переходы не зависят — игнорировать; иначе проверить промпт на маркер STEP_SUMMARY. |
| `selectionReason=fallback_current_model` (requested != effective) | Запрошенная модель не в availableModels агента → silent fallback на текущую (AcpRuntimeAdapter.selectModel). | Поставить node.model из supported; иначе принять текущую. |

### 2.7 Телеметрия и отображение

Сырые файлы логов (`agent.stdout.log` и т.п.) лежат в воркспейсе рана на бэкенд-хосте — тебе они недоступны; советы «открыть сырой лог» адресованы пользователю-оператору (в UI — вкладка Node log).

| Жалоба | Сигнал | Почему | Что делать |
|---|---|---|---|
| «0 токенов у finished AI-ноды» | аудит `token_usage_unavailable` (source=unavailable), `tokenUsageJson.known=false` | Агент не эмитит распознаваемый usage (TokenUsageCaptureService). | Не баг; проверить agent.stdout.log, что usage вообще печатается. |
| «0 токенов» + аудит `token_usage_capture_failed` | Исключение в capture (напр. run/нода удалены в тике) | fail-safe, не валит ран (TokenUsageCaptureService). | Токены для этой ноды не восстановить; ран продолжает работать. |
| «Агрегат токенов занижен» | `missing_node_executions>0`, known=true | recomputeAggregate суммирует только known-ноды, unknown × 0 (TokenUsageTxService). | Корректен относительно доступных данных; unknown-ноды исключены намеренно. |
| «NODE_LOG пустой/не обновляется, ран RUNNING» | content="", running=true | consumedLineDelimitedBytes отдаёт 0 без '\n' (одна NDJSON-строка >256KB) (NodeLogService). | НЕ зависание — ждать '\n'; либо открыть сырой `nodes/<nodeId>/attempt-N/agent.stdout.log`. |
| «Лог дублирует/роняет текст» (qwen/gigacode) | — | Дедуп по endsWith-эвристике парсера (QwenAgentLogParser / GigacodeAgentLogParser). | Косметика; читать сырой stdout. |
| GET node-log → HTTP 500 | — | parseChunk бросает неперехваченный Error/RuntimeException (напр. StackOverflow на вложенном JSON); readAiNodeLog ловит только IOException (NodeLogService). | Перезагрузить чанк; открыть сырой лог; сообщить о баге. |

## 3. Симптом-карта: что осталось здесь

Каноническая симптом-карта частых жалоб — «ран упал — что нажать», «гейт недоступен / ждёт роль», «зависло / не двигается / спиннер стоит», «публикация не идёт» — держится в `run-status-triage` (§ «Симптом-карта»); туда и веди эти жалобы. Гард-детали Retry (retryable + AI + `preAttemptSha`) — §2.2 выше; пайплайн публикации — `run-publish-codes`. Здесь — только action-специфичные жалобы:

**«Takeover не завершается / 409»**: approval aggregate сначала валидирует переход, затем атомарно коммитит gate/node/run/schedule/transition/audits; конфликт или поздняя ошибка откатывает весь aggregate. Сделай refresh gate/run и повтори Complete с актуальной версией. Сначала смотри аудит: `human_takeover_validation_failed` → sha/branch/commits (refetch sha / rebase на baseline / сделать коммит или `allow_unchanged_takeover`); `human_takeover_fetch_failed` → git-проблема fetch/reset. 400 «payload incomplete» / «metadata missing» → cancel + re-Start. Если найдено старое неконсистентное состояние (например, RUNNING без применённого перехода), это не штатный результат Complete: собери диагностику и эскалируй.

**«Зелёный ран, но чего-то не хватает»** (нет errorCode):
- Нет MCP-инструментов у агента → в контексте не диагностируется (§2.6): типовые причины — сервер не создан/отключён (`MCP_REF_NOT_FOUND`/`MCP_REF_DISABLED`) или coding_agent-опечатка; проверяется в Settings→MCP.
- Required артефакт/мутация отсутствует → аудит `node_validation_ignored` (soft-ветка `fail_on_missing_*=false`) — см. §2.6.
- Ран на «не той» модели → `selectionReason=fallback_current_model` (§2.6).
- Маршрут пошёл не туда → `ai_static_route_ignored` (§2.6).
- 0 токенов → `token_usage_unavailable` (§2.7) — не баг выполнения.

**«Ран не завершается после открытия PR» / «висит в `awaiting_merge`»** → `RUN.status=awaiting_merge`: PR-группа открыта (audit `publish_awaiting_pr_merge`, publish SUCCEEDED), ран ждёт, пока все PR смёрджит человек в SCM-хосте. Серверный шедулер RunPrStateService (интервал ~30с, `runtime.pr-state-poll-interval-ms`) опрашивает PR и завершает ран `completed` (audit `publish_pr_group_merged`), когда смёрджены ВСЕ PR группы. Это активный статус: блокирует параллельные раны/оверлап расписаний, поллинг во фронте идёт, рестарт backend его не трогает (не входит в restart recovery). Живые `merged/closed` по репо-строкам — вкладка «Публикация» (`GET /api/runs/{runId}/pr-states`; `unavailable=true` = сбой SCM-опроса, не ошибка рана). PR, закрытый без мёрджа, ран НЕ финализирует — смёрджить/переоткрыть в SCM-хосте либо Cancel рана; Retry publish на этом статусе даёт 409.

**«Гейт-Ask молчит / 422»** → нет upstream SUCCEEDED AI-сессии; Ask недоступен, используй Rework / Takeover (§2.1).

## Подводные камни
- Не путай три recovery-пути: `FAILED`→**Retry** (нода), `CRASHED`→**Recover** (процесс), `PUBLISH_FAILED`/`WAITING_PUBLISH`→**Retry publish**. «Сохранить в `failure/<runId>`» — отдельный ручной снимок для `FAILED`, который не меняет Run, publish/PR и доступность Retry. Recover на FAILED даёт 409; Retry на CRASHED даёт 409. `AWAITING_MERGE` — не recovery-путь: publish уже SUCCEEDED, ждём мёрджа в SCM-хосте, из действий доступен только Cancel.
- Retry требует errorCode ∈ `runtime-retryable-node-error-codes`, AI/command-ноду и `preAttemptSha`; `PRE_ATTEMPT_SHA_NOT_FOUND` — не поле рана, а встроен в сообщение ValidationException.
- Takeover-конфликты (sha/branch/commits) ставят аудит `human_takeover_validation_failed` и НЕ меняют статус. Approval aggregate предвалидирует переход и атомарно пишет gate/node/run/schedule/transition/audits; конфликт или поздняя ошибка откатывает его целиком. После refresh повтори Complete с актуальной версией. Старое неконсистентное состояние — диагностический случай для эскалации, а не штатный recovery-путь.
- «Зелёный ран» с `node_validation_ignored` — это дыра: required-артефакт реально отсутствует, нода SUCCEEDED только из-за `fail_on_missing_*=false`. Не называй это «всё ок».
- Иные ACP-коды (`ACP_TIMEOUT` и т.п.) пробрасываются как есть и видны в NDJSON напрямую; `ACP_ASSISTANT_FAILED` — только для non-AcpRuntimeException или сбоя создания сессии. Не приписывай `ACP_ASSISTANT_FAILED` любому ACP-сбою.
- `ACP_ASK_SESSION_MISSING` в AcpRuntimeAdapter — защитный гард, недостижим через GateAskService; user-facing поверхность gate-ask — 422.
- 0 токенов (`token_usage_unavailable`) и агрегат-undercount — не баги выполнения; не советуй «перезапустить из-за токенов».
- Пустой NODE_LOG при RUNNING AI-ноде — не зависание: одна NDJSON-строка длиннее 256KB без '\n'. Сначала сырой лог, потом вывод.
- Оптимистичная блокировка (409 expected_gate_version / schedule_lock_conflict) — всегда refresh + повтор, не угадывай версию.
- Никогда не повторяй / не запрашивай замаскированные (`***`) payload секретов и не проси вставить весь NODE_LOG инлайн — ссылайся на него.
