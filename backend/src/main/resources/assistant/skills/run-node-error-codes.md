---
name: run-node-error-codes
description: "разбор **FAILED** рана/ноды по `errorCode` (search mode = BY ERROR CODE, execution layer). Каталог «код → root cause → что делать → ретраябельность»"
---

# run-node-error-codes — скилл разбора проблем

Назначение: разбор **FAILED** рана/ноды по `errorCode` (search mode = BY ERROR CODE, execution layer). Каталог «код → root cause → что делать → ретраябельность», чтобы отвечать «что значит код X и можно ли ретраить». Расширяет `run.md` (голое `failed → retry`) матрицей по кодам и разделением: авто-retryable vs требует переиздания FlowVersion.

## Что наблюдаете в page_data
`RUN{status, errorCode, errorMessage, currentNodeId, acpProcessStatus, acpProcessCommand, publishMode, aiSessionMode, targetBranch, workBranch}`; `GATE{status, gateKind, assigneeRole}`; `AUDIT{eventType + замаскированный payload, selection=failure-first — отказные события приоритизированы поверх «хвостовых»}`; `NODE_EXECUTIONS{по попытке: status, errorCode, errorMessage, stepSummary, agentSessionId, effectiveModel}`; `NODE_LOG{content — хвост с последней FAILED command-ноды, замаскирован}`; `ARTIFACTS_LIST{path}`; `FLOW_NODES{структура снапшота: kind, retryOnErrors, produced/expectedMutations, handlers, executionContext}`. Ключ к коду — пара `RUN.errorCode` + последний `AUDIT eventType`.

## Решающая лестница по сигналу

### RUN.status → смысл → действие
- `FAILED` — терминальный отказ рана. Смотрите `errorCode` (каталог ниже). Run-level коды (`RUNTIME_TICK_OVERFLOW`, `INVALID_FLOW_SNAPSHOT`) помечают только рана, ни одна нода не остаётся в `FAILED`/`RUNNING`; node-level коды помечают конкретную ноду (`currentNodeId`) `FAILED`.
- `CRASHED` — процесс умер, НЕ `FAILED`: здесь не разбирайте код, направляйте на Recover run (см. `run-status-triage.md`).
- `PUBLISH_FAILED` — сбой на публикации; `errorCode` может быть `TEMPLATE_SYNTAX_ERROR`/`TEMPLATE_VAR_UNRESOLVED` (кластер b, шаг `commit`/`create_pr`); Recover = Retry publish, не retry ноды.
- `WAITING_GATE` — рана не упал, ждёт роли; действие ограничено `gate.assigneeRole` (или оператором); остальные видят «Waiting for <role>» и действовать не могут.
- `RUNNING` + нода `FAILED` + `currentNodeId` не двинулся → аномалия auto-retry escape (см. `REVISIT_WORKSPACE_RESET_FAILED`), не «зависание».
- `QUEUED` — это capacity (слот ACP), не ошибка; разбор в `run-status-triage.md`.
- NodeExecutionStatus ноды: `FAILED` фиксируется через `markNodeExecutionFailed`; `CRASHED`/`RUNNING` — другие истории.

### AUDIT eventType → смысл (отказные)
- `run_failed` — `failRun` вызван; `payload.error_code` = искомый код.
- `run_crashed` / `run_crash_recovery_requested` / `run_recovered` — краш-восстановление, не FAILED-разбор.
- `node_validation_failed` — нода упала на валидации (`validationFailure=true`: `UNSUPPORTED_NODE_KIND`, `NODE_VALIDATION_FAILED`, `GLOB_RESULT_TOO_LARGE`).
- `node_execution_failed` — нода упала на исполнении (`validationFailure=false`: большинство кодов).
- `node_validation_ignored` — nonfatal-валидация (`fail_on_missing_*=false`): рана не роняет, это warning.
- `node_auto_retry_scheduled` — `retry_policy.on_errors` покрыл код → будет Revisit; затем либо успех, либо `node_auto_retry_exhausted`.
- Спец. события, уточняющие код: `transition_not_found` (→ `TRANSITION_NOT_FOUND`), `ai_rework_loop_exhausted`/`rework_loop_exhausted` (→ `MAX_LOOP_COUNT_EXCEEDED`), `checkpoint_creation_failed`/`checkpoint_command_failed` (→ `CHECKPOINT_CREATION_FAILED`), `agent_session_load_failed` (→ `AGENT_SESSION_RESUME_FAILED`), `checkout_failed` (→ `CHECKOUT_FAILED`).

### Легенда ретраябельности (тег в «что делать»)
- `[retry]` — покрывается `retry_policy.on_errors` либо транзиентно: Revisit/Retry run без правки flow.
- `[flow]` — требует правки `flow_yaml` + переиздания `FlowVersion` + новый run (FAILED-ран не восстановим правкой на лету).
- `[settings]` — правка Runtime/Project Settings, затем retry (без переиздания flow).
- `[block]` — терминальный для этого run, не авто-retryable; только новый run после устранения.

## Каталог error_code

### (a) Оркестрация / runtime
| код | сигнал (ноды) | почему | что делать |
|---|---|---|---|
| `RUNTIME_TICK_OVERFLOW` | RUN FAILED, msg «Max tick iterations exceeded», audit `run_failed`; ни одна нода не FAILED (run-level) (all) | `processRunStep` исполнил ≥128 синхронных переходов без блокировки (default 128, `runtime.max-tick-iterations`); `failRun` трогает только рана (RunStepService) | Разорвать rework-цикл / длинную цепочку в графе; при легитимно длинном flow — поднять `runtime.max-tick-iterations` (админ), новый run `[flow]`/`[settings]` |
| `INVALID_FLOW_SNAPSHOT` | RUN FAILED на старте, msg «Invalid run flow_snapshot_json»/«Flow nodes are empty»/«Node not found in flow»; run-level (all) | `flow_snapshot_json` не парсится либо `currentNodeId` отсутствует в nodes (RunStepService) | Переиздать `FlowVersion`, новый run; snapshot неизменен после create; не править snapshot руками `[flow]` |
| `UNSUPPORTED_NODE_KIND` | нода FAILED, audit `node_validation_failed`, msg «Unsupported node kind: <k>» (all) | `NodeExecutionRouter` не имеет executor'а для нормализованного kind | Заменить kind на `ai|command|human_approval|human_input|terminal`, переиздать `[flow]` |
| `INVALID_TRANSITION` | нода FAILED, audit `node_execution_failed`, msg «Transition target is missing for <label>»/«Node not found in flow: <id>» (ai,cmd; гейты при авто-skip) | `handler.transition` пуст/blank либо ссылается на отсутствующий nodeId (RunStepService.applyTransition) | Указать существующий target у on_success/on_approve/handler, переиздать `[flow]` |
| `MAX_LOOP_COUNT_EXCEEDED` | нода FAILED; перед этим audit `ai_rework_loop_exhausted`/`rework_loop_exhausted` {completed_count, max_loop_count}; msg «Max loop count exceeded for handler <h> on node <id>» (ai,cmd) | Число SUCCEEDED-попыток ноды превысило `handler.max_loop_count` (AiNodeExecutionService / CommandNodeExecutionService) | Разорвать rework-цикл (gate/route постоянно возвращает сюда) ИЛИ поднять `max_loop_count`, переиздать `[flow]` |
| `PATH_POLICY_VIOLATION` | нода FAILED, audit `node_execution_failed`, msg «Absolute path is forbidden»/«Path escapes root/node dir»/«Path is required»/«...repository alias...» (ai,cmd) | Путь декларации (produced/expected_mutation/execution_context) абсолютный, `..`-escape, пуст или вне scope (RunWorkspacePaths / ArtifactPathResolver / ProjectWorkspacePathResolver) | Только относительные непустые пути в пределах scope; для multirepo — `<alias>/<rel>`; переиздать `[flow]` |
| `MISSING_EXECUTION_CONTEXT` | нода FAILED, audit `node_execution_failed`, msg «Missing required artifact_ref: node_id=..., path=...»/«glob is ambiguous»/«node_id is required for run-scoped artifact_ref» (ai,cmd) | `required=true` artifact_ref не разрешается: апстрим не произвёл файл / glob дал 0 или >1 матча / для run-скопа нет node_id (NodeExecutionSupportService / ArtifactPathResolver) | Обеспечить артефакт от SUCCEEDED-апстрима, ИЛИ `required=false`, ИЛИ уточнить glob/node_id; переиздать `[flow]` |
| `CHECKPOINT_CREATION_FAILED` | нода FAILED в начале attempt, audit `node_execution_failed` (git/IO-пути) или `checkpoint_creation_failed` (ValidationException-путь); msg «Runtime local git identity is empty»/«<op> failed with exit code N»/«Failed to resolve checkpoint ... SHA» (ai,cmd) | Пустые `localGitUsername`/`localGitEmail`; git exit≠0; повреждён .git/нет места; SHA не парсится; FS-IOException (CheckpointService). ⚠ Любая `ValidationException` из executeCurrentNode маскируется под этот код — смотрите реальную причину в `errorMessage`/audit payload | Settings → Runtime заполнить git-identity; починить git/FS воркспейса; затем retry `[settings]`/`[retry]`. Сначала читайте payload.error — там истинная причина |
| `REVISIT_WORKSPACE_RESET_FAILED` | нода FAILED, msg про git checkout/clean/«Rollback left work branch context: expected ... actual ...»; либо аномалия: RUN `RUNNING` + нода `FAILED` + `currentNodeId` не двинулся (ai) | Git-откат к pre-attempt checkpoint не удался при auto-retry/revisit; при auto-retry исключение уходит мимо catch → рана зависает `RUNNING` с `FAILED`-нодой (RevisitWorkspaceService) | Resume (Re-tick) создаст свежую попытку; если повторяется — rework с `keep_changes` или отмена + новый run; не вмешиваться в .git воркспейса `[retry]`/`[block]` |

### (b) Определение AI-ноды
| код | сигнал (ноды) | почему | что делать |
|---|---|---|---|
| `INVALID_ROUTING_TYPE` | нода FAILED, msg «Unsupported routing_type for AI node: <id>» (ai) | `routing_type` после normalize не `static`/`dynamic` (AiNodeExecutionService) | Поставить `routing_type=static|dynamic`, переиздать `[flow]` |
| `TRANSITION_NOT_FOUND` | нода FAILED; audit `transition_not_found` {requested_route, available_routes} затем `node_execution_failed`; msg «Requested route not declared in flow»/«step-summary route is required for AI dynamic node»/«Invalid session_policy ...» (ai,cmd) | route из step-summary отсутствует в `handlers`; dynamic-нода без route; `session_policy` не парсится (AiNodeExecutionService / CommandNodeExecutionService) | Сверить route с `available_routes` (в audit): добавить handler ИЛИ поправить промпт/вывод агента; `session_policy` = lower-case api (`new_session`/`resume_previous_session`); переиздать `[flow]` |
| `NODE_SUMMARY_VALIDATION_FAILED` | нода FAILED после оборота, audit `node_execution_failed`, msg «Step summary validation failed...»/«not a valid JSON object»/«step-summary route is required for command node» (ai,cmd) | step-summary не проходит схему `step-summary-<kind>.schema.json` / не JSON; для command наличие summary включает route-режим (StepSummaryService) | Скорректировать промпт/structured-output/command, чтобы summary соответствовал схеме (с route для routed command); иногда просто retry — агент переформирует `[flow]`/`[retry]` |
| `NODE_VALIDATION_FAILED` | нода FAILED, audit `node_validation_failed`, msg «Required expected_mutation not detected: <p>»/«Required produced artifact missing: <p>»/«Required produced artifact has no new or changed matches (glob): <p>»/«...unchanged during keep rework...»/«Glob evaluation failed» (ai,cmd) | После оборота обязательный produced/expected_mutation не создан/не изменён (`required=true`, `fail_on_missing_*=true`); glob-вариант — снимок чексумм матчей берётся перед попыткой: файл уже существовал с тем же содержимым (напр., создан ранней нодой) либо агент не отредактировал ни один матч; для keep-rework — baseline missing/unchanged (ArtifactMaterializer / ProducedArtifactValidationContext) | Заставить агента реально создать/изменить файл; ИЛИ `required=false` / `fail_on_missing_declared_output=false` / `fail_on_missing_expected_mutation=false`; переиздать `[flow]` |
| `GLOB_RESULT_TOO_LARGE` | нода FAILED, audit `node_validation_failed`, msg «Glob pattern matched more than 1024 files: <pattern>» (ai,cmd) | produced-artifact glob совпал >1024 файлов (lim 1024) (ProducedArtifactValidationContext) | Сузить glob (конкретная директория/расширение), не «**/*»; переиздать `[flow]` |
| `TEMPLATE_SYNTAX_ERROR` | нода FAILED (ai,cmd) ИЛИ `PUBLISH_FAILED` audit `publish_failed` (terminal, шаг `commit`/`create_pr`); msg «Instruction template syntax error...»/«...rendering failed...» | FreeMarker ParseException/TemplateException/IOException в instruction или в `publish_commit_message`/`publish_pr_title`/`publish_pr_body` (InstructionTemplateRenderer) | Для ноды: поправить FreeMarker-синтаксис instruction, переиздать `[flow]`. Для публикации: поправить шаблон в Settings, Retry publish `[settings]`/`[retry]` |
| `TEMPLATE_VAR_UNRESOLVED` | нода FAILED (ai,cmd) ИЛИ `PUBLISH_FAILED`; msg «Instruction template variable is unresolved: ...» | FreeMarker `InvalidReferenceException` — ссылка на отсутствующую переменную `step.*/run.*/env.*` | Добавить default `${var!""}`/`${(step.x.f)!}`; для env — задать переменную в Settings; для публикации — правка шаблона Settings `[settings]`/`[flow]` |
| `CODING_AGENT_MISMATCH` | нода FAILED до запуска агента, msg «Flow coding_agent does not match runtime settings: flow=<x>, runtime=<y>» (ai) | `flowModel.codingAgent` ≠ `settings.runtimeCodingAgent` (AiNodeExecutionService) | Выровнять: сменить Runtime coding_agent ИЛИ coding_agent в flow; переиздать `[settings]`/`[flow]` |
| `UNSUPPORTED_CODING_AGENT` | нода FAILED, msg «Runtime coding_agent is not implemented: <agent>» (ai) | Нет бина `CodingAgentPort` для runtime coding_agent (AiNodeExecutionService) | Выбрать в Runtime settings поддерживаемого агента (claude/qwen/gigacode/codex/opencode), retry `[settings]` |
| `AGENT_WORKSPACE_FAILED` | нода FAILED, msg «Failed to create directory/write file/clean: <path>» (ai) | IOException при materialize (skills/prompt/settings) ИЛИ `materializeAgentSettingsJson` (CodingAgentPort / AiNodeExecutionService) | Свободное место/права на run-workspace; проверить agent-settings JSON; retry — workspace пересоздастся `[retry]`/`[settings]` |
| `MCP_CONFIG_MATERIALIZATION_FAILED` | нода FAILED, msg «MCP secret is unavailable...»/«MCP config path escapes config root»/«...must not be a symlink»/«Failed to write MCP config»/«Invalid run mcp_snapshot_json» (ai) | MCP-конфиг невалиден: секрет удалён/не UUID, path-traversal, symlink, IOException, битый snapshot (McpWorkspaceMaterializer) | Пересохранить секрет MCP-сервера; убрать симлинки; место/права на workspace; пересоздать run (snapshot пересоберётся) `[settings]`/`[retry]` |
| `AGENT_SESSION_RESUME_FAILED` | нода FAILED; audit `agent_session_load_failed` {session_id, reason} (при LOAD_SESSION) либо без него (нет пред. сессии); msg «Requested resume_previous_session, but previous agent session was not found...» (ai) | (а) `session_policy=resume_previous_session`, но нет SUCCEEDED-попытки с `agentSessionId`; (б) `SHARED_RUN_SESSION` с протухшим `runSessionId`; (в) `connection.loadSession` упал. Исходный ACP-код теряется — он в `audit.reason` (AiNodeExecutionService) | Переключить `ai_session_mode` на `ISOLATED_ATTEMPT_SESSIONS` ИЛИ `session_policy=new_session`; для shared-сессии — новый run; смотрите `audit.reason` для истинной причины `[flow]`/`[retry]` |
| `REWORK_BASELINE_MISSING` | нода FAILED в начале attempt (до агента), msg «Previous successful attempt not found for keep rework: <id>»/«Required run-scoped produced artifact baseline missing for keep rework: <p>» (ai,cmd) | `keep_changes=true`, но нет предыдущей SUCCEEDED-попытки / baseline-файла для carry-forward (RunArtifactCarryForwardService) | Снять `keep_changes` (чистая попытка) ИЛИ `produced.required=false` ИЛИ убедиться, что пред. попытка оставила артефакт; переиздать `[flow]` |

### (c) Каталог skill / subagent (все ai, audit `node_execution_failed`)
| код | сигнал | почему | что делать |
|---|---|---|---|
| `SKILL_NOT_FOUND` | msg «Skill not found: <ref>»; audit `skills_materialized` отсутствует | `skill_refs` содержит canonical-имя, которого нет в каталоге | Опубликовать skill ИЛИ убрать/исправить ref, переиздать `[flow]` |
| `SKILL_PROVIDER_MISMATCH` | msg «Skill provider must match flow coding_agent <X>: <ref>» | `skill.codingAgent` ≠ `flow.codingAgent` | Подключить skill того же провайдера ИЛИ сменить coding_agent flow `[flow]` |
| `SKILL_PACKAGE_PATH_INVALID` | msg «Skill file path escapes package root: <path>» | Файл skill содержит `..`/абсолютный путь (path-traversal) | Убрать `..`/абсолюты из путей файлов skill, переиздать skill `[flow]` |
| `SUBAGENT_NOT_FOUND` | msg «Subagent not found: <ref>»; audit `subagents_materialized` отсутствует | `subagent_refs` ссылается на отсутствующий subagent | Опубликовать subagent ИЛИ исправить ref `[flow]` |
| `SUBAGENT_PROVIDER_MISMATCH` | msg «Subagent provider must match flow coding_agent <X>: <ref>» | `subagent.codingAgent` ≠ `flow.codingAgent` | Заменить subagent на того же провайдера `[flow]` |
| `SUBAGENT_FILE_PATH_INVALID` | msg «Subagent file path escapes agents root: <fileName>» | `subagentId` содержит `..`/`/` (path-traversal) | Исправить `subagent_id` (только безопасные символы) `[flow]` |

### (d) ACP-вызов (все ai, audit `node_execution_failed`)
Большинство ретраябельны. Сначала проверьте: установлен ли CLI агента и на PATH под `bash -lc`, валиден ли API-ключ/auth, адекватен ли `aiTimeoutSeconds`.
| код | сигнал | почему | что делать |
|---|---|---|---|
| `ACP_PROCESS_START_FAILED` | msg «Failed to start ACP process»/«Failed to initialize ACP process»/«Failed to prepare Codex auth» | Бинарник агента отсутствует/не на PATH; `initialize()` отклонён; нет `~/.codex/auth.json` (AcpProcessManager) | Settings: корректный `runtime agent launch command`, установлен CLI; для codex — auth; retry `[settings]`/`[retry]` |
| `ACP_TIMEOUT` | msg «ACP call timed out»; audit `agent_invocation_started` есть, `finished` нет; процесс остановлен | session/prompt не уложился в `aiTimeoutSeconds`; процесс убит (AcpClientSideConnection / AcpRuntimeAdapter) | Поднять `ai_timeout_seconds` (10..14400) ИЛИ упростить задачу/дробить; `on_errors=[ACP_TIMEOUT]`; retry `[settings]`/`[retry]` |
| `ACP_PROCESS_TERMINATED` | msg «ACP process terminated before responding»; обрыв stderr/stdout | Дочерний процесс упал (OOM/краш/auth expiry); reader поймал EOF (AcpJsonRpcClient) | Читать `agent.stderr.log`; поднять ресурсы; обновить CLI/auth; часто транзиентно — retry `[retry]` |
| `ACP_CALL_FAILED` | msg — generic; нарушение протокола ACP | `CompletionException`, cause не ACP/Timeout (напр. log-listener IOException) (AcpClientSideConnection) | Проверить место/права на workspace; совместимость версии ACP-протокола CLI; retry `[retry]` |
| `ACP_IO_FAILED` | msg «Failed to write ACP request: ...» (broken pipe) | IOException записи в stdin — процесс уже умер (AcpJsonRpcClient) | Сопутствует `ACP_PROCESS_TERMINATED` — чинить первопричину краша; retry `[retry]` |
| `ACP_REQUEST_FAILED` | msg «ACP agent error <code>: <message>» | Агент вернул JSON-RPC error; разбор по `<code>` — таблица ниже (AcpJsonRpcClient) | По `<code>` — см. «JSON-RPC code при ACP_REQUEST_FAILED» ниже; `on_errors` может включать код; retry `[retry]`/`[settings]` |
| `ACP_PROMPT_READ_FAILED` | msg «Failed to read prompt: ...» | `prompt.md` исчез/нечитаем между materialize и turn (AcpRuntimeAdapter) | Не чистить run-workspace во время turn; проверить FS/права; retry `[retry]` |
| `ACP_TURN_ALREADY_ACTIVE` | msg «Another ACP turn is already active» | `activeTurn` CAS не прошёл (зависший/параллельный turn на одном процессе) (AcpClientSideConnection) | Не открывать Ask-Agent поверх идущего AI-turn; новый run / рестарт backend сбрасывает in-memory процессы `[retry]`/`[block]` |
| `ACP_PATH_DENIED` | msg «ACP file path escapes run workspace» | Агент обратился по пути вне workspaceRoot (sandbox) | Instruction/skill должны оперировать относительными путями внутри workspace; retry `[flow]`/`[retry]` |
| `ACP_FILE_WRITE_FAILED` | msg «Failed to write file: <path>» | `Files.writeString` IOException — нет места/прав/длинный путь (AcpClientSideConnection) | Место/права на run-workspace; упростить путь; retry `[retry]` |
| `ACP_FILE_READ_FAILED` | msg «Failed to read file: <path>» | `Files.readAllLines` IOException — файл удалён гонкой/IO-ошибка (AcpClientSideConnection) | Убедиться, что файл существует на момент turn; retry `[retry]` |
| `AGENT_EXECUTION_FAILED` | нода FAILED, audit `node_execution_failed`; msg «<Agent> execution failed with exit code N» (ai) | CLI-кодинг-агент упал с ненулевым exit: краш CLI, OOM, протухший auth-токен, битый launch command. Throw-site удалён при переходе ai-нод на ACP (2026-07) — код встречается только в запусках до-ACP эпохи, каноне retry и тестовых стабах; живой аналог для новых запусков — семейство `ACP_*` | Читать `NODE_LOG`/`agent.stderr.log`, проверить launch command и auth агента; Retry run / `on_errors=[AGENT_EXECUTION_FAILED]` `[retry]`/`[settings]` |

Разбор `<code>` в msg `ACP_REQUEST_FAILED` («ACP agent error <code>: <message>»):

| JSON-RPC code | причина | действие |
|---|---|---|
| `-32603` «Internal error» | внутренняя ошибка кодинг-агента (CLI-краш, обычно транзиентно). Может быть эхом собственного отказа бэкенда на колбэк агента: запись вне workspace-root (ACP_PATH_DENIED) или без активного turn (ACP_WRITE_DENIED) — агент обрывает turn | истинная причина — в `NODE_LOG`/stderr агента и audit `agent_invocation_*` (после `agent_invocation_started` нет `finished` = падение внутри ACP-вызова); процесс агента жив и переиспользуется; как правило Retry/Revisit `[retry]` |
| rate-limit / 429 | лимиты провайдера | подождать, retry `[retry]` |
| invalid model | модель не существует/недоступна агенту | сменить `model` ноды `[settings]`/`[flow]` |
| context-length | промпт+контекст превысили окно модели | сократить prompt/историю, дробить задачу `[flow]` |
| tool denied | агент отказал в tool-вызове | проверить instruction/permissions `[flow]` |

### (e) Command-нода
| код | сигнал (ноды) | почему | что делать |
|---|---|---|---|
| `COMMAND_EXECUTION_FAILED` | нода FAILED, audit `node_execution_failed` {exit_code, stdout, stderr}; msg «Command node failed with exit code N»/«Process timeout after Ns»/«Process interrupted»/«Cannot run program "bash"» (cmd). ⚠ При наличии `failure_node_id` (terminal) RUN может стать `COMPLETED` через `implicit_failure` — это не успех | Exit не в `success_exit_codes` (default {0}); process timeout (`aiTimeoutSeconds`); shell/exe не на PATH; прерывание потока (CommandNodeExecutionService / DefaultProcessExecutionAdapter) | По `command.stderr.log`: починить instruction; добавить реальные коды в `success_exit_codes`; поднять timeout; указать доступный shell; retry `[flow]`/`[settings]`/`[retry]` |
| `REWORK_BASELINE_COPY_FAILED` | нода FAILED в начале attempt, msg «Failed to copy run-scoped produced artifact baseline: <src>»/«Failed to evaluate run artifact baseline glob» (cmd) | carry-forward копирование упало IOException при `keep_changes` (RunArtifactCarryForwardService) | Место/права/целостность workspace; часто транзиентно — Retry run; при повторе — `keep_changes=false` `[retry]`/`[flow]` |

### (f) Workspace / checkout
| код | сигнал (ноды) | почему | что делать |
|---|---|---|---|
| `CHECKOUT_FAILED` | RUN FAILED, audit `checkout_failed` {repo_url, target_branch, work_branch, stderr_path}; node_execution не создаётся; msg «Project repo_url is empty»/«git clone failed with exit code N; reason: ...» (напр. «Repository not found»)/«Failed to prepare work_branch at step ...»/«git clone I/O failure: Process timeout after Ns» (all) | Пустой `repo_url`; неверный/недоступный branch; нет SCM-авторизации; clone timeout; сбой clean/`git show-ref`/work-branch prepare (WorkBranchService / RunWorkspaceBootstrap). GitHub отвечает «Repository not found» и на несуществующий URL, и на приватный репо без/с протухшим токеном. SCM-токен читается live при каждом клоне, а `repo_url` заморожен в снимке run_repositories — правка URL упавший run не лечит | Проверить `repo_url`/target_branch в Project → Repositories; настроить SCM-провайдер/auth; различать: «Remote branch not found» → неверный target_branch, «could not read Username»/«Authentication failed» → авторизация, «Failed to prepare work_branch» → локальный git после успешного клона; читать checkout.stderr.log; поднять timeout для большого репо; новый run `[flow]`/`[settings]`/`[block]` |

## Симптом-карта (частые жалобы)
- «Зависло / не двигается» — сначала RUN.status, не спиннер. `RUNNING` + `acpProcessStatus=ACTIVE` + лог ноды не растёт → надвигается `ACP_TIMEOUT`; `RUNNING` + нода `FAILED` + `currentNodeId` стоит → auto-retry escape (`REVISIT_WORKSPACE_RESET_FAILED`), нажмите Resume. `CRASHED` → Recover, не retry.
- Остальные частые жалобы (гейт и роли, публикация, «спиннер стоит», «ран упал — что нажать») — каноническая симптом-карта в `run-status-triage`; пайплайн публикации — `run-publish-codes`.

## Подводные камни / заметки
- `CHECKPOINT_CREATION_FAILED` — категория-маска: любая `ValidationException` из `executeCurrentNode` маппится сюда, включая FS-ошибки materialize/validate и catalog-git-content-missing (organization-scope skill из протухшего git-mirror). Истинная причина — в `errorMessage`/`audit payload.error`; слово «checkpoint» может вводить в заблуждение.
- ACP capacity-коды (`ACP_CAPACITY_UNAVAILABLE`, `ACP_PROCESS_LIMIT_REACHED`; причины `acp_capacity` / `capacity_requeue`) НЕ роняют рана — рана уходит в `QUEUED` (markRunQueued), нода в `CANCELLED`. Их разбор — в `run-status-triage.md`, не здесь.
- `ACP_SESSION_MISSING` (AcpRuntimeAdapter: «ACP session id is required to load models») — **STUB**: код присутствует в source, но сценарий не разобран. Относите его к тому же семейству LOAD_SESSION-отказов, что и `AGENT_SESSION_RESUME_FAILED`, пока не зафиксирован реальный симптом.
- `COMPLETED` + `implicit_failure` — command-нода `FAILED` с `errorCode=COMMAND_EXECUTION_FAILED`, но run дошёл до terminal через `failure_node_id` и стал `COMPLETED`: это перехват отказа, не успех; смотрите audit `transition_applied` `transition=implicit_failure` для реальной упавшей ноды.
- Run-level vs node-level: `RUNTIME_TICK_OVERFLOW` и `INVALID_FLOW_SNAPSHOT` помечают только рана (`failRun` не трогает node executions) — не ищите `FAILED`-ноду. Остальные коды помечают конкретную ноду.
- AUTO-retry покрывает код, только если он перечислен в `node.retry_policy.on_errors`; иначе `FAILED` без попытки Revisit. `scheduleAutoRetryIfEligible` применяется только к AI-нодам.
- Все правки flow требуют переиздания `FlowVersion` и нового run — `flow_snapshot_json` неизменен после create. Settings (Runtime/Project) читаются live и могут лечить без переиздания.
