---
name: run-status-triage
description: "Режим поиска: ПО СТАТУСУ РАНА (первый взгляд ассистента). Применяй, когда статус рана — сам сигнал, а на ноде часто нет читаемого errorCode."
---

# run-status-triage — скилл разбора проблем

Сначала проверь `RUN.debugMode`/экран. Для debug-run рекомендации Retry/Recover и необратимости CANCELLED ниже не применяются: читай `flow-debug` и серверный DEBUG_CONTINUATION. Обычный Retry/Recover вернёт DEBUG_CONTINUATION_REQUIRED.

Режим поиска: ПО СТАТУСУ РАНА (первый взгляд ассистента). Применяй, когда статус рана — сам сигнал, а на ноде часто нет читаемого errorCode. Это глубокая справка поверх `run.md` (там — краткая карта статусов и единственный полный список значений): здесь разбор каждого статуса, ловушки stuck-RUNNING и unrecoverable-CREATED, и каноническая симптом-карта частых жалоб (на неё ссылается `run-actions-and-symptoms`).

Ассистент НЕ зовёт API и НЕ видит экран — только советует. Веди разбор наблюдаемым сигналом (`run.status`, `run.errorCode`, `run.errorMessage`, `run.acpProcessStatus`, `gate.status`/`gate.assigneeRole`, AUDIT eventType+payload, NODE_LOG), затем «почему» (путь в коде), затем «что делать» (действие пользователя). Не выдумывай коды — используй дословно значения из каталога ниже.

## Решающая лестница по статусу

| RUN.status | Смысл | Первое действие |
|---|---|---|
| QUEUED | ждёт слот ACP (audit reason `acp_capacity`; поля `queuedReason` в page_data нет) | ждать авто-промоушена (~10с) ИЛИ освободить слот / поднять `acp_max_live_processes` |
| RUNNING + errorCode=null и нет тика | silent-hang (7 ловушек ниже) | найти симптом; как правило рестарт backend → CRASHED → Recover+Resume |
| WAITING_GATE | ждёт человека (норма) ИЛИ stuck-closed-gate | gate открыт — ждать `assigneeRole`; APPROVED/SUBMITTED + currentNodeId не сдвинут — flow fix |
| WAITING_PUBLISH | publish-пайплайн | есть `publish_started` — ждёт; нет — Retry publish / рестарт (карта шаг→код→фикс — `run-publish-codes`) |
| HUMAN_TAKEOVER | ручной takeover | см. `run-actions-and-symptoms.md` |
| CRASHED | умер после рестарта backend | Recover → Resume |
| CANCELLED | отменён пользователем (финал) | необратим — новый run |
| PUBLISH_FAILED | шаг публикации упал | Retry publish (разбор по шагу/коду — `run-publish-codes`) |
| AWAITING_MERGE | PR-группа открыта (publish SUCCEEDED), ждёт ручного мёрджа в SCM-хосте | не зависание: смёрджить все PR (шедулер завершит ран `completed` сам) ИЛИ Cancel; live-статусы — вкладка «Публикация» (`GET /runs/{runId}/pr-states`) |
| FAILED | терминал по неудаче | Retry (если код ретраябельный) или новый run |
| COMPLETED | успех (может быть misleading; для publishMode=PR — все PR группы смёрджены) | проверить publish для non-git воркспейсов |

### audit eventType → смысл (ключевые)
| eventType | Смысл |
|---|---|
| run_queued {reason=acp_capacity} | встал в очередь (capacity) |
| run_crashed {reason=backend_restart_reconciliation} | reconciliation после рестарта |
| run_crash_recovery_requested | запрошен Recover |
| node_auto_retry_scheduled | авто-retry (НЕ ошибка) |
| node_auto_retry_exhausted | лимит retry исчерпан → за ним run_failed |
| publish_started | publish-поток стартовал |
| publish_awaiting_pr_merge | PR-группа открыта (publishMode=PR): publish SUCCEEDED, ран → AWAITING_MERGE, ждёт ручного мёрджа в SCM-хосте |
| publish_pr_group_merged | все PR группы смёрджены — шедулер завершил ран (COMPLETED) |
| publish_stale_pr_recreated | PR, закрытый без мёрджа, пересоздан при новом publish-проходе (вместо re-use pr_url) |
| publish_commit_skipped {reason=workspace_not_git_repository} | коммит пропущен (local, non-git) |
| node_execution_cancelled {reason=capacity_requeue} | нода отменена для requeue |
| node_execution_cancelled {reason="Run cancelled by user"} | пользовательский cancel |
| gate_opened | гейт открыт — ждёт решения |

## QUEUED — ждёт слот ACP
Сигнал: `RUN.status=QUEUED`, audit `run_queued {reason=acp_capacity}`, currentNodeId на AI-ноде (поля `queuedReason` в page_data нет — причина живёт в audit reason). Две формы:
- **pre-check** — нет `node_execution`: capacity-проверка до `createNodeExecution` (RunStepService) → `markRunQueued`. Токенов/логов ещё неоткуда взять.
- **mid-turn** — node CANCELLED, `errorCode=capacity_requeue`, audit `node_execution_cancelled {reason=capacity_requeue}` → run QUEUED. (Внутренний код `ACP_PROCESS_LIMIT_REACHED` перехватывается и теряется; наружу фиксируется только `capacity_requeue`.)

Почему: число live ACP-процессов >= `acp_max_live_processes` и выселить IDLE gate-процесс нельзя. `liveCount` (AcpProcessManager) считает только OS-живые процессы. Авто-промоушен: `AcpCapacityScheduler.promote` каждые 10s + по `AcpSlotFreedEvent`.
Действие: ждать (продолжится сам); ИЛИ отменить/завершить другой активный AI-run; ИЛИ поднять `acp_max_live_processes` в Settings (мин 1, макс 64).

### queue-stuck (блок)
Сигнал: `QUEUED(acp_capacity)` сколь угодно долго, нет `run_resumed`, `promote` не двигает.
- `settings.acp_max_live_processes <= 0` → `promote` ранний return (никогда не продвигает; гарантированный стик). Фикс: Settings → `acp_max_live_processes >= 1`, следующий tick (10с) поднимет run.
- genuinely-живые orphan ACP-процессы держат слоты (агент завис на уровне ОС за уже-терминальным раном). Фикс: Cancel зависших AI-run'ов (`stop`), при необходимости рестарт backend (`recoverActiveRuns` + `cleanupRecordedAcpProcesses` пересоберёт состояние), затем Resume.

Важно: `resumeRun` НЕ обрабатывает QUEUED (только CREATED/RUNNING/WAITING_PUBLISH) — кнопка Resume ничего не даст, работает только scheduler. После рестарта QUEUED-ран не крэшится (recovery переводит в CRASHED только RUNNING, а WAITING_PUBLISH → PUBLISH_INTERRUPTED) — он ждёт scheduler.

## CRASHED — умер после рестарта backend
Сигнал: `RUN.status=CRASHED`, `errorCode=RUNTIME_CRASHED`, `errorMessage="Run crashed after backend restart reconciliation; manual recovery is required"`, audit `run_crashed {reason=backend_restart_reconciliation}`; первая CREATED/RUNNING нода → CRASHED.
Почему: `recoverActiveRuns` на старте помечает каждый RUNNING-ран как CRASHED (in-process tick прерван). Orphan ACP-процессы прибиваются `cleanupRecordedAcpProcesses` (`acpProcessPid → null`).
Восстановление: **Recover** (`resetCrashedRunForRecovery`) — статус → RUNNING, errorCode очищается, currentNodeId прежний. **Recover НЕ запускает tick — после него нажать Resume.** Audit: `run_crash_recovery_requested`.

### crash-escape-uncaught
Сигнал: run СНАЧАЛА завис RUNNING, затем после рестарта → CRASHED/RUNTIME_CRASHED; errorMessage содержит NPE/IllegalStateException/JsonProcessingException; типового errorCode нет.
Почему: любое RuntimeException вне `{NodeFailureException, CapacityUnavailableException, ValidationException}` вылетает из `processRunStep` (нет catch-all); run остаётся RUNNING и становится CRASHED только при следующем рестарте.
Действие: сообщить причину из errorMessage; часто пересоздание run помогает (если транзиентно) или правка данных flow (null-поля).

## RUNNING-stuck — 7 silent-hang (нет errorCode)
Общий признак: `RUN.status=RUNNING`, `errorCode=null`, `errorMessage=null`; tick больше не возобновляется. Во всех случаях `dispatchProcessRunStep` catch(Exception) (RuntimeCommandService) ТОЛЬКО ЛОГИРУЕТ — статусы run/node остаются RUNNING. Диагностируется по отсутствию ожидаемых audit/NODE_LOG-событий (backend-логи ассистенту недоступны; но пустой NODE_LOG на RUNNING ai-ноде сам по себе — не признак зависания, см. Симптом-карту). Рестарт backend → CRASHED/RUNTIME_CRASHED → Recover+Resume.

| Симптом (наблюдаемый) | Почему | Действие |
|---|---|---|
| AI-нода: `node_execution_started`, далее ничего; лог «Failed to open ACP log file: <stdoutPath>» | `AcpFileLogTurnListener` не создаёт log-директорию (диск/права) → IllegalStateException, НЕ AcpRuntimeException → вылетает мимо catch'ей (AcpRuntimeAdapter) | освободить место/права на volume воркспейса (дождаться/запустить авто-очистку воркспейсов в Settings); Cancel или retry; если уже CRASHED → Recover |
| AI (qwen/gigacode): `node_execution_started`, далее ничего; в воркспейсе `.qwen/settings.json` или `.gigacode/settings.json` — валидный JSON, но НЕ объект (массив/скаляр), ИЛИ пустой файл (0 байт) | `mergeExistingSettingsIfNeeded`: ClassCastException (не ObjectNode) / NPE (readTree→null); НЕ ловится writeFiles(только IOException) и materializeMcpConfig(только ValidationException). Битый JSON → ловится как MCP_CONFIG_MATERIALIZATION_FAILED (НЕ зависание) | заменить файл на валидный JSON-объект; рестарт → CRASHED → Recover/пересоздать |
| run RUNNING, нет `checkout_started`/`workspace_prepared`; лог «Run repositories are missing for run <id>» | `RunWorkspaceBootstrap.repositoriesForRun` пуст → ValidationException (RunRepositoryWorkspaceService); `markRunStarted` уже закоммичен | рестарт → CRASHED → Recover; если репо удалены — пересоздать run |
| run RUNNING, нет workspace-аудита; лог «Project not found: <projectId>» | project удалён между созданием и стартом (RunWorkspaceBootstrap.resolveProject) → NotFoundException | рестарт → CRASHED → Recover; или пересоздать project/run |
| run RUNNING, нет `workspace_prepared`/`bootstrap_rules_materialized`; лог «Unsupported coding_agent: <value>» | flow `coding_agent` non-blank, но не из {claude,qwen,gigacode,codex,opencode} (AgentRulesFile.forAgent) → ValidationException | поправить `coding_agent` в flow (или очистить → fallback на setting); рестарт → CRASHED → Recover |
| run RUNNING, частичный checkout, нет `workspace_prepared`; лог «Failed to create directories: <p>» / «Failed to write file: <p>» | WorkspaceFs оборачивает IOException в ValidationException (диск полон/квота/права/RO-mount) | освободить место/права на volume (при нехватке — авто-очистка воркспейсов в Settings); рестарт → CRASHED → Recover |
| лог «runtime tick failed after commit for run_id=<id>»; run/node RUNNING | неперечисленный RuntimeException в tick (NPE, DataIntegrity, NotFoundException) — `runTickSafely` логирует и пробрасывает, не FAILED | Cancel + новый run, ИЛИ дождаться рестарта → CRASHED → Recover |

Примечание: длинная AI-команда или git-lock сериализация тоже держат RUNNING, но это активное ожидание, не зависание (`command_invocation_started` без `command_invocation_finished`; polling cancel каждые 5с; таймаут `ai_timeout_seconds`). См. symptom-map.

## WAITING_GATE — гейт
Норма: `RUN.status=WAITING_GATE`, node WAITING_GATE, `gate.status=AWAITING_DECISION/AWAITING_INPUT`, audit `gate_opened`, есть `assigneeRole` + `openedAt`. Действовать может только `assigneeRole` или платформенный оператор; «Waiting for <role>» = текущий пользователь не может. Действие по `gateKind`: human_approval → approve/rework; human_input → submit input.

### stuck-closed-gate trap (validation_error)
Сигнал: `RUN.status=WAITING_GATE`, **gate.status=APPROVED/SUBMITTED (закрыт!)**, node SUCCEEDED, НО currentNodeId НЕ сдвинут. Повторный approve/submit → 409 «Gate is not awaiting decision» / «Gate is not accepting input». Исходный ответ был 400 `validation_error` («Transition target is missing for on_approve/on_submit» или «Node not found in flow: <id>»).
Почему: `finalizeGateDecision` коммитит закрытие гейта + успех ноды в отдельных REQUIRES_NEW-транзакциях ДО `applyTransition`; если `on_approve`/`on_submit` не сконфигурирован или его target отсутствует в `flow_snapshot` — `applyTransition` кидает ValidationException ПОСЛЕ того, как гейт уже закрыт. currentNodeId остаётся на мёртвой закрытой ноде.
Действие: пользователь сам не починит. Оператор (ADMIN/FLOW_CONFIGURATOR): исправить `on_approve`/`on_submit` в flow, Cancel и стартовать заново.

Прочие `validation_error` по гейту (гейт остаётся открытым/доступным — можно повторить):
- «Invalid run flow_snapshot_json» / «Flow nodes are empty» до любых мутаций → восстановить snapshot или пересоздать run (оператор).
- human_input: «no modifiable artifacts» / «not allowed for this gate: <key>» / «Invalid content_base64» / обязательные поля blank → сабмитить ровно объявленные editable-артефакты, корректный base64.
- «Current gate node is not human_input» / «Gate is not human_input» → для approval-гейта использовать Approve, не Submit.
- «on_rework transition is not configured» → Approve/Takeover (или оператор добавит on_rework).
- rework `session_policy`: `keep_changes`/`session_policy` required; `resume_previous_session` только для AI-target с существующей сессией.
- «Run has no repository workspaces» (takeover) → takeover невозможен, использовать Approve/Rework.
- git при Approve: «Runtime local git identity is empty» / «git add/commit/rev-parse failed» → задать git identity, устранить git-ошибку, повторить (idempotent). audit `gate_approve_commit_created` НЕ пишется при ошибке.
- commit-template: «rendered an empty message» / «template failed» → починить шаблон `human_approval_commit_message`.

## WAITING_PUBLISH — пайплайн публикации
Норма: `RUN.status=WAITING_PUBLISH`, terminal node SUCCEEDED, audit `run_waiting_publish` → `publish_started`; publishStatus PENDING → RUNNING (асинхронно через taskExecutor). Действие: ждать; при тупике — **Retry publish**; крайний случай — Cancel.
- **publish-stuck-waiting-no-started**: только `run_waiting_publish`, `publish_started` НЕТ, publishStatus=PENDING. `dispatchPublish` сдал задачу в taskExecutor, но она не стартовала (пул насыщен). Фикс: Retry publish; при множестве застрявших — рестарт (WAITING_PUBLISH → PUBLISH_INTERRUPTED), затем Retry.
- **publish-stuck-running-after-crash**: `publish_started` есть, терминального publish-события НЕТ, publishStatus=RUNNING. Publish-поток умер (JVM kill/OOM), не дойдя до терминатора. Фикс: рестарт → PUBLISH_INTERRUPTED → Retry publish; ИЛИ Retry из UI (per-run `publishLock` сериализует даже зависший поток).

## AWAITING_MERGE — ждёт ручного мёрджа PR-группы
Сигнал: `RUN.status=AWAITING_MERGE` (publishMode=PR), publishStatus=SUCCEEDED, audit `publish_awaiting_pr_merge`; у всех репо-строк prUrl/prNumber заполнены (commit+push+PR succeeded).
Почему: PR-группа (1 или N репозиториев) открыта — мёрдж выполняют люди в SCM-хосте (GitVerse и др.), платформа только наблюдает: шедулер RunPrStateService каждые ~30с (`runtime.pr-state-poll-interval-ms`) опрашивает состояние PR через тот же SCM-порт, что и publish. Когда смёрджены ВСЕ PR группы → ран автоматически `completed` (audit `publish_pr_group_merged`).
Это АКТИВНЫЙ статус: блокирует параллельные раны по flow и оверлап расписаний, поллинг рана во фронте продолжается, рестарт backend его НЕ трогает (не входит в `restartRecoveryStatuses` — publish уже SUCCEEDED, прерывать нечего).
Живое состояние PR: `GET /api/runs/{runId}/pr-states` → [{alias, pr_url, pr_number, merged, closed, merge_commit_sha, unavailable}]; в UI — вкладка «Публикация», бейдж merged/closed в pr-кубике каждой репо-строки (поллинг только пока ран в awaiting_merge). `unavailable=true` — SCM-вызов не удался (токен/провайдер/сеть): это НЕ ошибка рана, тик опроса просто пропускается.
Действие: ждать мёрджа (все PR → завершится сам) ИЛИ Cancel рана. Retry publish неприменим — publish уже SUCCEEDED (409).

### closed-without-merge (ждёт решения человека)
PR `closed` без `merged` → ран НЕ финализируется, сколько бы ни ждать: барьер «все merged» не выполнится, ошибки при этом нет. Ждёт человека: смёрджить остальные/открыть новый PR в SCM-хосте, либо Cancel рана (live-статус closed виден в pr-states/UI). При новом publish-проходе закрытый без мёрджа PR пересоздаётся, а не переиспользуется (`isExistingPrRejected`, audit `publish_stale_pr_recreated`).

## HUMAN_TAKEOVER
Ручной takeover процесса рана человеком. Разбор действий и симптомов — см. `run-actions-and-symptoms.md`. Здесь только: run в HUMAN_TAKEOVER после `startTakeover`; завершается `completeTakeover`. `validation_error` «Gate takeover payload is incomplete» / «Takeover metadata is missing for repository <alias>» → payload утерян, штатно не откатить (оператор: Cancel или восстановить payload).

## CANCELLED — отмена пользователя (финал)
Сигнал: `RUN.status=CANCELLED`, audit `run_cancelled {from_status}`; активные node-executions → CANCELLED (errorCode пуст — причина в audit `node_execution_cancelled.reason`, не в errorCode). Открытый gate → CANCELLED. Варианты:
- cancel-mid-tick — отмена во время ноды.
- AI run-canceled-midturn — после turn проверяется `isRunCancelled` → `markNodeExecutionCancelled("Run cancelled by user")`; результаты turn не применяются.
- command-cancelled-by-user — `ProcessCancelledException` → `RunCancelledException`; процесс `destroyForcibly`; `command_invocation_finished` ОТСУТСТВУЕТ.
- command-cancelled-post-execute-check — команда успела завершиться, но run отменён до materialize → `command_invocation_finished` не записан (файлы command.stdout/stderr.log остаются на диске).
- cancel-terminal-noop — Cancel на COMPLETED/FAILED/CANCELLED → no-op.

5s cancel-poll lag: `DefaultProcessExecutionAdapter` опрашивает run.status каждые 5с (`CANCEL_POLL_INTERVAL_SECONDS`). Длинная AI-команда может доделываться до ближайшей точки проверки `isRunCancelled` — посоветуй перепроверить статус, а не обещай мгновенную остановку. CANCELLED необратим для этого run — продолжить только новым run.

## COMPLETED-misleading
- **publish-local-all-skipped**: run COMPLETED, `publishMode=local`, но коммит тихо пропущен для воркспейса без git-репозитория — audit `publish_commit_skipped {reason=workspace_not_git_repository}` (RunPublishService). Пользователь может ожидать коммит/ветку, которой нет. Проверяй наличие git-репо у run, прежде чем утверждать, что изменения закоммичены.

## unrecoverable-CREATED
**mcp-snapshot-serialize-failed-at-start**: run создан (`RUN.status=CREATED`, не RUNNING), нет `node_execution`, нет тика. IllegalStateException «Failed to serialize MCP run snapshot» в фазе создания (McpRunSnapshotService / RunLifecycleService.createRun). CREATED НЕ входит в `restartRecoveryStatuses` → рестарт НЕ восстанавливает. Действие: пересоздать run после правки MCP `config_json`, либо удалить застрявший CREATED-run вручную.

## Сигналы авто-retry
- `node_auto_retry_scheduled {node_id, error_code, attempts, used_retries, retry_no}`: НЕ ошибка — run RUNNING, создаётся новый attempt (attemptNo+1). `capacity_requeue`-отмены неудачей не считаются.
- `node_auto_retry_exhausted` → за ним `run_failed` с ИСХОДНЫМ errorCode ноды (отдельного кода «NODE_AUTO_RETRY_EXHAUSTED» нет — это только audit eventType). Run FAILED.

## acpProcessStatus flips (НЕ run/node errorCode)
`SUSPENDED`/`STOPPED` — значения `run.acpProcessStatus`, не errorCode. Run при этом может быть в нормальном статусе.
- **acp-sweeper-session-loss → SUSPENDED**: `AcpProcessSweeper` каждые 60с суспендит IDLE-процессы gate-wait-ранов старше `acp_gate_idle_timeout_seconds`; тёплая сессия уничтожена → последующий `resume_previous_session` может упасть с `AGENT_SESSION_RESUME_FAILED`. Для долгих гейтов поднять `acp_gate_idle_timeout_seconds` или использовать `new_session`.
- **acp-mcp-fingerprint-recycle → STOPPED**: fingerprint MCP-конфига изменился между попытками → старый процесс уничтожен (STOPPED, маркер «MCP configuration changed»), стартует свежий; сессия/контекст потеряны. Не менять `mcp_servers` во время run.
- **recovery-acp-orphan-cleanup**: после рестарта acpProcessStatus → SUSPENDED (non-terminal run) или STOPPED (terminal), `acpProcessPid → null`. Намеренная сверка; для CRASHED-ранов STOPPED корректен; Recover пересоздаст ACP-процесс на следующем AI-tick.

## Каталог error_code
| Код | Где живёт | Симптом / на что похоже | Почему | Что делать |
|---|---|---|---|---|
| `capacity_requeue` | node errorCode | AI-нода CANCELLED + run QUEUED(acp_capacity) | слот ACP исчерпан в runtime; AcpProcessLimitReached → CapacityUnavailable; RunStepService markNodeExecutionCancelled | ждать слота / освободить / поднять `acp_max_live_processes` |
| `ACP_CAPACITY_UNAVAILABLE` | Ask-chat event гейта (не сохраняется) | в Ask-чате гейта событие {type:capacity, error_code:ACP_CAPACITY_UNAVAILABLE, retry_after_seconds:10} | `executeAskTurn` → AcpProcessLimitReached → CapacityUnavailable | подождать ~10с, пере-спросить; гейт/run не тронуты |
| `ACP_PROCESS_LIMIT_REACHED` | внутренний transient (НЕ сохраняется) | не виден в page_data | `AcpProcessManager.ensureRunProcess`; конвертируется в CapacityUnavailable | — (наблюдаемый код = `capacity_requeue`) |
| `RUNTIME_CRASHED` | run + node errorCode | run CRASHED после рестарта; errorMessage «Run crashed after backend restart reconciliation...» | `recoverActiveRuns` markRunCrashed для RUNNING-ранов | Recover → Resume |
| `validation_error` | HTTP 400 (не сохраняется на run) | gate-операция 400; гейт остаётся в текущем статусе | см. WAITING_GATE stuck-trap и формы | по сообщению |
| `acp_capacity` | audit `run_queued` reason (НЕ errorCode; в page_data не приходит) | run QUEUED по capacity | capacity gate pre-check/mid-turn | см. QUEUED |
| `workspace_not_git_repository` | audit publish_commit_skipped reason | COMPLETED, publishMode=local, коммита нет | local-publish без git-репо у воркспейса | ничего чинить не надо; пояснить, что коммит не предполагался |

## Симптом-карта (частые жалобы) — канонический держатель

Дубликата в `run-actions-and-symptoms` больше нет: жалобы ниже разбираются здесь; action-специфичные (takeover-409, «зелёный ран», 0 токенов) остаются там.
- **«Зависло / не двигается»** — сначала проверь `run.status`. QUEUED(acp_capacity) → ждать слот. RUNNING + errorCode=null + нет тика → одна из 7 silent-hang (рестарт → CRASHED → Recover+Resume). Но: RUNNING на ai-ноде + пустой NODE_LOG → возможно, одна NDJSON-строка длиннее 256KB без '\n' — НЕ зависание (`run-actions-and-symptoms` §2.7); RUNNING + нода FAILED + currentNodeId не двинулся → auto-retry escape, лечится Resume (`run-node-error-codes`); RUNNING + acpProcessStatus=ACTIVE + лог не растёт → надвигается ACP_TIMEOUT (ждать/таймаут). WAITING_GATE с открытым гейтом → норма. WAITING_PUBLISH без `publish_started` → publish-stuck. AWAITING_MERGE → не зависание: ждёт ручного мёрджа всех PR группы (раздел AWAITING_MERGE). command RUNNING + `command_invocation_started` без `finished` → долгая команда или git-lock сериализация (ждать / Cancel).
- **«Гейт недоступен / ждёт роль»** — `gate.assigneeRole`: действовать может только она или оператор. «Waiting for <role>» = текущий пользователь не может. Stuck-closed-gate (APPROVED + currentNodeId не сдвинут) → flow fix оператором.
- **«Публикация не идёт»** — WAITING_PUBLISH. Нет `publish_started` → taskExecutor насыщен → Retry publish / рестарт. `publish_started` без терминала → поток умер → рестарт→PUBLISH_INTERRUPTED→Retry. AWAITING_MERGE → publish уже прошёл (SUCCEEDED), «не идёт» = ждёт мёрджа всех PR в SCM-хосте; live-статусы — вкладка «Публикация» / `GET /runs/{runId}/pr-states` (`unavailable=true` = сбой SCM-опроса, не ошибка рана). Разбор кодов и шагов — `run-publish-codes`.
- **«Спиннер стоит»** — поллинг идёт каждые ~2с, поэтому вид может отставать; спиннер ставится на паузу, пока открыт human-гейт или после терминала. Сначала проверь status, потом делай вывод о зависании.
- **«Ран упал — что нажать»** — CRASHED → Recover (+Resume). FAILED → Retry (если код в ретраябельном наборе) или новый run. PUBLISH_FAILED → Retry publish. AWAITING_MERGE → не падение: ждёт мёрджа всех PR (снять можно Cancel). CANCELLED → необратим, новый run. CREATED застрял без тика → unrecoverable-CREATED (пересоздать).

## Подводные камни
- `run.md` — единственный держатель полного списка статусов (коротким списком); здесь — глубокий разбор каждого. На странице RUN_LAUNCH/RUN_CONSOLE статус QUEUED/CANCELLED/WAITING_PUBLISH/HUMAN_TAKEOVER/AWAITING_MERGE реален — разбирай по этой справке.
- В стиках без errorCode (QUEUED, RUNNING-stuck, CANCELLED) причина часто НЕ в `run.errorCode`, а в audit reason (`run_queued`, publish-события) и `acpProcessStatus` — ищи сигнал там, не требуй errorCode (поля `queuedReason` в page_data нет).
- Recover переводит CRASHED→RUNNING, но НЕ запускает tick — всегда дополняй Resume. `resumeRun` бесполезен для QUEUED (только scheduler).
- CREATED исключён из `restartRecoveryStatuses` — застрявший в CREATED run рестарт НЕ вылечит; только пересоздание/ручное удаление. AWAITING_MERGE тоже вне recovery-набора — рестарт backend его не трогает (publish уже SUCCEEDED): это не CRASHED и не publish_failed, Recover/Retry publish неприменимы, ран завершит шедулер после мёрджа всех PR.
- acpProcessStatus SUSPENDED/STOPPED — не сбой, а lifecycle sweep/MCP-change/orphan-cleanup; run при этом может быть здоров. Трактуй как «сессия потеряна», а не как «ран упал».
