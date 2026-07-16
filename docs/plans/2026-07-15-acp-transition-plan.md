# ACP Transition Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** перевести AI-node и ask-agent с CLI subprocess-per-turn на Agent Client Protocol (ACP), сохранив текущие run/gate/rework semantics и добавив управление живыми ACP-процессами.

**Architecture:** backend становится ACP-клиентом: один ACP server process на run, рабочая директория процесса — workspace конкретного `runId`; ACP-сессии создаются/загружаются по скрытой run-level policy `ai_session_mode` и сохраняются в существующем `node_executions.agent_session_id`. Workspace/prompt materialization остаётся в существующих agent strategy classes, но запуск turn уходит из `ProcessExecutionPort` в `AcpRuntimePort`.

**Tech Stack:** Java 21, Spring Boot MVC, JPA/Liquibase, JSON-RPC 2.0 over stdio, React + Vite, Ant Design.

---

## Source Notes

- Локальный ACP-прототип: `acp/src/main/java/com/example/demo/acp` и `acp/src/main/java/com/example/demo/chat`.
- ACP SDK npm package `@agentclientprotocol/sdk` 1.2.1 описывает ACP как протокол между code editors и coding agents; package exposes `./schema/schema.json`.
- Claude ACP adapter: `@agentclientprotocol/claude-agent-acp` 0.59.0, bin `claude-agent-acp`, Node `>=22`.
- Codex ACP adapter: актуальный package `@agentclientprotocol/codex-acp` 1.1.4, bin `codex-acp`. Старое имя `@zed-industries/codex-acp` из прежнего плана не использовать.
- Qwen/GigaCode: запускать native ACP server command через настройку, по умолчанию `qwen --acp`; GigaCode считать Qwen dialect на уровне adapter/parser.
- OpenCode deliberately out of scope for this transition. Add it later as a separate adapter project after Qwen/GigaCode/Claude/Codex ACP migration is stable.
- Текущий код уже поддерживает скрытую run-level policy `ai_session_mode`: `isolated_attempt_sessions` = отдельная coding-agent session на node execution; `shared_run_session` = один `runs.run_session_id` на весь run. UI передаёт hidden `ai_session_mode=isolated_attempt_sessions` из `RunLaunch.jsx` и `Schedule.jsx`; backend хранит это в `runs`/`run_schedules` и учитывает в `AiNodeExecutionService.selectAgentSession(...)`.
- This plan is the single source for the ACP migration. Legacy ACP planning docs are intentionally superseded; do not restore links to them from implementation tasks.

---

## Architectural Decisions

- **Сохраняем существующую setting-команду.** Не вводить `runtime.agent_acp_command.*`. Использовать текущий ключ `runtime.agent_launch_command.<agent>`, но его значение в ACP-режиме теперь означает command to spawn ACP server, без `{{PROMPT}}` и без `{{MODEL}}`. Это прямо покрывает требование "сохрани команду вызова, только замени на acp".
- **Один process на run, session topology сохраняем.** `AcpProcessManager` держит in-memory `Map<runId, AcpRunProcess>` внутри одного backend JVM. `ai_session_mode=isolated_attempt_sessions` создаёт новую ACP session для каждой AI-ноды/attempt через `session/new`; `ai_session_mode=shared_run_session` создаёт или загружает одну shared ACP session на весь run и хранит её в `runs.run_session_id`.
- **Single-JVM runtime assumption.** `runtime.acp_max_live_processes` и `AcpProcessManager` являются глобальными только внутри одного JVM. Multi-instance backend deployment is out of scope for this migration; если появится горизонтальное масштабирование runtime, нужен отдельный distributed lock / DB lease design.
- **Node execution хранит фактическую session в существующем поле.** Не переименовывать `node_executions.agent_session_id`: это всё тот же id coding-agent session, только теперь backend получает его из ACP `session/new`/`session/load`, а не генерирует и передаёт в CLI. Текущий тип `VARCHAR(255)` из `046-runtime-ai-sessions.sql` подходит для ACP session ids. В isolated это уникальная session ноды, в shared это тот же `runs.run_session_id`. Это нужно для audit, ask-agent и отладки.
- **Рабочая директория процесса — run folder.** `ProcessBuilder.directory(...)` должен указывать на `RunWorkspacePaths.resolveRunWorkspaceRoot(run)`, то есть папку `runId`. Prompt, logs и `.hgsdlc` остаются внутри run scope.
- **ACP process state хранится в `runs`, отдельная таблица не нужна.** Для текущей модели достаточно snapshot-полей `runs.acp_process_status`, `runs.acp_process_started_at`, `runs.acp_process_last_seen_at`, `runs.acp_process_command`, `runs.acp_process_pid`: один live process соответствует одному run, историю process restarts не храним, live handles всё равно находятся только in-memory.
- **Orphan cleanup after backend restart.** Java restart loses stdio handles, so every previously live ACP subprocess must be treated as orphaned. The actual ACP status reset and orphan cleanup belongs in the `recoverActiveRuns()` implementation behind `ExecutionCommandUseCase`; `RuntimeRecoveryInitializer` remains a thin startup delegator. Continuation always respawns a fresh ACP process and reloads ACP session.
- **Prompt timeout и idle timeout разные.** `runtime.ai_timeout_seconds` ограничивает один ACP turn; новый `runtime.acp_idle_timeout_seconds` ограничивает живой idle process во время human gate. При idle timeout убивается только ACP process и `runs.acp_process_status` получает `SUSPENDED`; `run.status` остаётся `WAITING_GATE` или `HUMAN_TAKEOVER`. После gate action/ask/next node процесс respawn-ится и session reload выполняется через `session/load`.
- **Лимит живых процессов глобальный в рамках одного JVM.** Новый `runtime.acp_max_live_processes` ограничивает сумму всех живых `qwen --acp`, `claude-agent-acp`, `codex-acp` процессов в текущем backend process. Лимит применяется в `AcpProcessManager.ensureProcess`; при достижении лимита backend не ждёт слот, не запускает run дальше и fail-fast возвращает error code `ACP_PROCESS_LIMIT_REACHED`.
- **Модель хранится по факту.** Добавить `node_executions.effective_model` и показывать её как Node Model в `run-console`. Если YAML model недоступна в ACP `availableModels`, backend выбирает default/current model, пишет audit warning и сохраняет фактическую модель.
- **Log tab читает ACP NDJSON.** Заменить per-agent stdout parsers на один `AcpAgentLogParser`, потому что ACP `session/update` нормализует события. Старые parsers оставить временно только для legacy logs до завершения миграции.
- **Ask-agent использует held-open POST.** Для gate chat использовать long POST / chunked NDJSON (`ResponseBodyEmitter` или `StreamingResponseBody`) с выбором модели; user message сохранять сразу при получении запроса, agent message сохранять по завершении или с error summary при disconnect/timeout/cancel. Для вкладки Log использовать durable file writer + cursor polling, как в прототипе `AgentLogService`.

---

## Current Session Mode Behavior To Preserve

Current code path:
- `RunLaunch.jsx`, `Schedule.jsx`, `ProductPipelineMvp.jsx`, `FlowDebugger.jsx` submit hidden `ai_session_mode`, defaulting to `isolated_attempt_sessions`.
- `CreateRunValidator.resolveAiSessionMode(...)` requires and parses the value.
- `RunLifecycleService` stores `runs.ai_session_mode`; for `shared_run_session` it pre-generates `runs.run_session_id`.
- `RunScheduleService` stores `run_schedules.ai_session_mode` and copies it into created runs.
- `AiNodeExecutionService.selectAgentSession(...)`:
  - `shared_run_session`: uses the same `runs.run_session_id` for every AI node and switches CLI mode from new to resume after the first node execution with that session exists;
  - `isolated_attempt_sessions`: generates a fresh session id per non-Codex AI node; rework can resume previous node execution session through `session_policy=resume_previous_session`;
  - Codex has special fallback because the current CLI integration cannot always pass explicit session ids.
- `GateDecisionPolicyService` forces `resume_previous_session` when `ai_session_mode=shared_run_session`.

ACP target behavior:
- Keep the API/DB field names `ai_session_mode`, `run_session_id`, and `agent_session_id` for compatibility. Reinterpret `run_session_id` as shared ACP session id once `session/new` returns it. Do not pre-generate shared ACP session ids unless an adapter explicitly supports client-supplied ids.
- `isolated_attempt_sessions`: call `session/new` for normal AI node execution; on rework with `resume_previous_session`, call `session/load` for the previous successful execution of the same node.
- `shared_run_session`: first AI node calls `session/new`, saves returned id to `runs.run_session_id`, and every later AI node calls `session/load(run_session_id)` or reuses the in-process session handle. Each node execution records the same id in `node_executions.agent_session_id`.
- Shared ACP session loss is fatal. If `session/load(runs.run_session_id)` fails in `shared_run_session`, do not create a replacement session because that would silently lose run-level context. Audit `agent_session_load_failed` and fail with `AGENT_SESSION_RESUME_FAILED`.
- Ask-agent uses the upstream node execution `agent_session_id`; in shared mode this is the run shared session, in isolated mode it is the producing node session.
- Codex must support `shared_run_session` in ACP mode. Remove old "shared session unsupported for codex" validation from `RunLifecycleService`, `GateDecisionPolicyService`, and `AiNodeExecutionService`, and rewrite the corresponding tests.

---

## Adapter Matrix

| coding_agent | Default `runtime.agent_launch_command.<agent>` | ACP adapter | Notes |
| --- | --- | --- | --- |
| `qwen` | `qwen --acp` | native Qwen ACP server | Primary dialect for Qwen/GigaCode parsing and permission handling. |
| `gigacode` | `qwen --acp` | Qwen ACP dialect | If deployment exposes `gigacode --acp`, operator can override existing setting; code path remains Qwen-compatible. |
| `claude` | `npx -y @agentclientprotocol/claude-agent-acp` | official npm adapter | Requires Node >= 22 and Claude auth/environment outside backend. |
| `codex` | `npx -y @agentclientprotocol/codex-acp` | official npm adapter | Replaces old `@zed-industries/codex-acp` reference. |

Acceptance for every adapter:
- `initialize` succeeds.
- `session/new` returns `sessionId` and model state when the agent supports it.
- `session/set_model` succeeds for a supported model and fails predictably for unsupported model.
- `session/prompt` streams `session/update` chunks and returns a final stop reason.
- `session/load` reloads a persisted session. Explicit resume and shared-run session loss must fail; no silent fallback to `session/new`.
- `session/request_permission`, `fs/read_text_file`, `fs/write_text_file` callbacks are handled by backend policy.

---

## File Map

### Backend domain and persistence
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `backend/src/main/resources/db/changelog/083-acp-runtime.sql`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AcpProcessStatus.java`
- Keep: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AiSessionMode.java`
- Keep: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AiSessionModeConverter.java`

### Backend settings and configuration
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- Modify: `frontend/src/pages/Settings.jsx`

### Backend ACP runtime
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpRuntimePort.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpProcessLifecyclePort.java` — `ensureProcess`, `stop`, `suspendIdle`, `cleanupOrphan`; keeps application services off adapter classes.
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpRuntimeStatusPort.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/acp/AcpTurnListener.java` — includes `turnPolicy` for the active `session/prompt` call.
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/acp/AcpTurnResult.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/acp/AcpModelSelection.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/result/AcpRuntimeStatusSnapshot.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpJsonRpcClient.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpClientSideConnection.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java` — implements `AcpProcessLifecyclePort` (`ensureProcess`/`stop`/`suspendIdle`).
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRunProcess.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeAdapter.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpFileLogTurnListener.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessSweeper.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpOrphanProcessCleaner.java` — implements `AcpProcessLifecyclePort.cleanupOrphan(...)`.
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpRuntimeStatusService.java` — implements `AcpRuntimeStatusPort`.

### Backend execution changes
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/QwenCodingAgentStrategy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/GigacodeCodingAgentStrategy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/ClaudeCodingAgentStrategy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/CodexCodingAgentStrategy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeQueryService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/NodeExecutionTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunStepService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/NodeLogService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/log/AcpAgentLogParser.java`
- Keep: `backend/src/main/java/ru/hgd/sdlc/application/shared/port/out/ProcessExecutionPort.java` for command/git nodes only.

### REST and frontend
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `frontend/src/components/run/NodeDetailPanel.jsx`
- Modify: `frontend/src/components/run/gate/GateChat.jsx`
- Modify: `frontend/src/components/run/gate/useGate.js`
- Modify: `frontend/src/components/run/RunDetailView.jsx`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/Schedule.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `frontend/src/api/request.js`

### Tests
- Modify/create focused tests under:
  - `backend/src/test/java/ru/hgd/sdlc/runtime/`
  - `backend/src/test/java/ru/hgd/sdlc/application/settings/`
  - `backend/src/test/java/ru/hgd/sdlc/application/execution/service/`
  - `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/acp/`
  - `frontend/src/components/run/`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskServiceTest.java`
- Create: `frontend/src/pages/Settings.test.jsx`

---

## Implementation Tasks

### Task 1: Persist ACP runtime state and keep hidden session mode (high)

**Goal:** persist ACP process/session/model state while preserving the hidden run-level `ai_session_mode` choice.

**Steps:**
- [ ] Add `AcpProcessStatus` enum: `IDLE`, `ACTIVE`, `SUSPENDED`, `STOPPED`.
- [ ] Add Liquibase `083-acp-runtime.sql`:

```sql
--liquibase formatted sql

--changeset hgd:083-acp-runtime-runs
ALTER TABLE runs ADD COLUMN acp_process_status VARCHAR(32);
ALTER TABLE runs ADD COLUMN acp_process_started_at TIMESTAMP;
ALTER TABLE runs ADD COLUMN acp_process_last_seen_at TIMESTAMP;
ALTER TABLE runs ADD COLUMN acp_process_command TEXT;
ALTER TABLE runs ADD COLUMN acp_process_pid BIGINT;

--changeset hgd:083-acp-runtime-node-executions
ALTER TABLE node_executions ADD COLUMN effective_model VARCHAR(255);
ALTER TABLE node_executions ADD COLUMN requested_model VARCHAR(255);
```

- [ ] Keep `runs.ai_session_mode`, `runs.run_session_id`, `run_schedules.ai_session_mode`, and `node_executions.agent_session_id`.
- [ ] Verify existing DB fields from `046-runtime-ai-sessions.sql`: `runs.run_session_id VARCHAR(255)` and `node_executions.agent_session_id VARCHAR(255)` are sufficient for ACP session ids.
- [ ] Update `runs.run_session_id` documentation/comment/audit semantics: in ACP shared mode it is the ACP session id returned by `session/new`; it is nullable until the first AI node starts.
- [ ] Register the changelog in `db.changelog-master.yaml`.
- [ ] Update entities and repositories to add `acpProcessPid`, `effectiveModel`, `requestedModel`; keep existing `agentSessionId`.
- [ ] Update `NodeExecutionTxService.assignAgentSession(...)` into `assignAgentSessionAndModel(runId, executionId, sessionId, requestedModel, effectiveModel, selectionReason)`.
- [ ] Keep `ai_session_mode` in create/run/schedule contracts and baseline snapshots; do not remove the hidden frontend field.

**Verification:**
- `cd backend && ./gradlew compileJava compileTestJava`
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunRepositoryTest"`
- `rg -n "acpSessionId|acp_session_id" backend/src/main backend/src/test` returns no renamed node session field references.
- `rg -n "agent_session_id|run_session_id|ai_session_mode" backend/src/main/resources/db/changelog/046-runtime-ai-sessions.sql backend/src/main/java/ru/hgd/sdlc/domain/execution` confirms existing session fields remain mapped.

### Task 2: Preserve launch command setting but make it ACP-native (medium)

**Goal:** settings continue exposing `agent_launch_command`, but defaults and validation now describe ACP server startup.

**Steps:**
- [ ] Change `AgentTemplateLoader.defaultAgentLaunchCommand`:

```java
claude   -> "npx -y @agentclientprotocol/claude-agent-acp"
codex    -> "npx -y @agentclientprotocol/codex-acp"
qwen     -> "qwen --acp"
gigacode -> "qwen --acp"
```

- [ ] Update settings labels/help text in `frontend/src/pages/Settings.jsx`: field remains `Agent launch command`, helper text says "ACP server command; prompt/model are sent through ACP, not shell placeholders".
- [ ] Keep existing `runtime.agent_settings_json.*` behavior for materialized agent config files.
- [ ] Add settings for `runtime.acp_idle_timeout_seconds` and `runtime.acp_max_live_processes`.

**Verification:**
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.*"`
- `cd frontend && npm run build`

### Task 3: Split materialization from process execution (high)

**Goal:** keep strategy-specific workspace/rules/skills/subagents, remove CLI session command logic.

**Steps:**
- [ ] Remove `CodingAgentPort.appendSessionCommand(...)` and `AgentSessionCommandMode`.
- [ ] Change `CodingAgentPort.MaterializationRequest` to remove `sessionCommandMode`/`sessionId`; keep `model` as requested model.
- [ ] Change `AgentInvocationContext` meaning: command can be removed or replaced with `agentCommandForAudit`; stdout/stderr paths remain.
- [ ] Keep `materializeWorkspace(...)` writing `prompt.md`, rules, skills, subagents and returning `promptPath`, `stdoutPath`, `stderrPath`, `promptPackage`.
- [ ] Do not add OpenCode in this migration; leave provider enums, templates, reserved aliases, and UI dropdowns unchanged for OpenCode.

**Verification:**
- `cd backend && ./gradlew compileJava compileTestJava`
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.*CodingAgentStrategyTest"`

### Task 4: Implement ACP JSON-RPC stdio adapter (high)

**Goal:** port the useful parts of the local prototype into production adapter package without leaking process I/O into application layer.

**Steps:**
- [ ] Implement `AcpJsonRpcClient` based on `acp/src/main/java/com/example/demo/acp/AcpClient.java`: newline-delimited JSON-RPC, request/response correlation, incoming request handlers, notification handlers, stderr drain, close/destroy.
- [ ] Implement `AcpClientSideConnection`: `initialize`, `newSession(cwd)`, `loadSession(cwd, sessionId)`, `setModel(sessionId, model)`, `prompt(sessionId, text, turnPolicy, listener)`, `cancel(sessionId)`.
- [ ] Make permission/write behavior turn-scoped, not session-scoped or process-scoped. Callback policy (`AI_NODE` = allow writes in run workspace, `ASK_AGENT` = read-only) is passed as `turnPolicy` into `prompt(sessionId, text, turnPolicy, listener)` and also exposed on `AcpTurnListener`; callback handlers resolve policy from the currently active turn scope, not from the ACP connection/session. In `shared_run_session`, AI-node and ask-agent share one session/process, so policy must switch per turn.
- [ ] Handle callbacks:
  - `session/request_permission`: for AI-node turns accept all permission requests for the first ACP migration phase and audit `agent_permission_auto_accepted`; for ask-agent turns deny mutation-related permission requests and audit `agent_permission_denied`.
  - `fs/read_text_file`: allow reads inside run workspace for both AI-node turns and ask-agent turns.
  - `fs/write_text_file`: allow writes inside run workspace for AI-node turns; deny all ask-agent writes and audit `agent_write_denied`.
  - path guard: reject any path that normalizes outside `RunWorkspacePaths.resolveRunWorkspaceRoot(run)` even when AI-node permission mode is permissive.
- [ ] Implement timeout handling around `session/prompt`: on `runtime.ai_timeout_seconds`, send `session/cancel`, then destroy process if call does not resolve quickly.
- [ ] Use `ProcessBuilder` directly in adapter package, never in `application`.

**Verification:**
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.*"`
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeArchitectureTest"`
- Callback policy test: on the same ACP process and same ACP session id, `prompt(..., AI_NODE, ...)` allows `fs/write_text_file`, then `prompt(..., ASK_AGENT, ...)` denies the same write because policy comes from the active turn scope.

### Task 5: Add run-scoped process manager, limits, and status API (high)

**Goal:** one live ACP process per run, single-JVM live process cap, observable live counts.

**Steps:**
- [ ] Keep ACP process persistence on `runs.acp_process_*`; do not introduce a separate process table in this migration.
- [ ] Implement `AcpProcessManager.ensureProcess(run, codingAgent)`:
  - resolve command from `settingsService.getRuntimeAgentLaunchCommand(codingAgent)`;
  - process cwd = run workspace root;
  - set child environment markers `HGSDLC_ACP_RUN_ID=<runId>` and `HGSDLC_ACP_WORKSPACE_ROOT=<runWorkspaceRoot>`;
  - if no process already exists for this run and current JVM `liveCount >= runtime.acp_max_live_processes`, throw typed `AcpProcessLimitReachedException`;
  - exception payload: `error_code=ACP_PROCESS_LIMIT_REACHED`, details `{max_live_processes, live_processes, run_id, coding_agent}`;
  - do not wait/queue for a slot and do not launch the run further in this migration;
  - after `ProcessBuilder.start()`, record `Process.pid()` in `runs.acp_process_pid`;
  - write `.hgsdlc/acp/process.json` under run workspace with `run_id`, `pid`, `command`, `started_at`, `backend_pid`;
  - initialize connection and set `runs.acp_process_*`.
- [ ] Expose `ensureProcess`, `stop(runId, reason)`, `suspendIdle(runId)` through `AcpProcessLifecyclePort` (implemented by `AcpProcessManager`); application-layer callers (`GateAskService`, gate-resolution path, recovery) depend on the port, never on `AcpProcessManager` directly. `killAllForShutdown()` and `snapshot()` stay adapter-internal.
  - `stop`/`suspendIdle` must destroy process descendants first, then the process, wait briefly, then force-destroy survivors;
  - successful stop/suspend clears `runs.acp_process_pid` and removes or marks `.hgsdlc/acp/process.json` as stopped.
- [ ] Add orphan cleanup helper used by startup recovery, exposed via `AcpProcessLifecyclePort.cleanupOrphan(...)` (implemented by `AcpOrphanProcessCleaner`) so the application recovery service calls the port, not the adapter:
  - input: `runId`, recorded `acp_process_pid`, recorded `acp_process_started_at`, recorded command;
  - if PID is alive, verify it is plausibly the recorded ACP process by checking `ProcessHandle.Info.startInstant()` against recorded start time and `commandLine()`/`command()` against the recorded command where available;
  - destroy descendants and process, with force-destroy fallback;
  - audit `acp_orphan_process_killed` or `acp_orphan_process_cleanup_skipped` with reason.
- [ ] Add application DTO `AcpRuntimeStatusSnapshot` under `application.execution.result`:

```json
{
  "max_live_processes": 4,
  "live_processes": 2,
  "by_agent": {"qwen": 1, "codex": 1},
  "processes": [
    {"run_id": "...", "coding_agent": "qwen", "command": "qwen --acp", "status": "IDLE"}
  ]
}
```

- [ ] Add `AcpRuntimeStatusPort.snapshot()` returning `AcpRuntimeStatusSnapshot`; adapter `AcpRuntimeStatusService` implements this port and reads `AcpProcessManager.snapshot()`.
- [ ] `RuntimeQueryService.getAcpProcessesStatus()` delegates to `AcpRuntimeStatusPort`; `RuntimeController` calls only `RuntimeQueryService` for `GET /api/runtime/acp/processes` and must not depend on adapter package classes.
- [ ] Add `GET /api/runtime/acp/processes` for admin/runtime operators through `RuntimeController` -> `RuntimeQueryService` -> `AcpRuntimeStatusPort`.
- [ ] Protect `GET /api/runtime/acp/processes` with `AuthorizationService.requirePlatformOperator(user, "ACP runtime status is available only to platform operators")` or equivalent `@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")`.
- [ ] Show live count in Settings/Runtime status area.
- [ ] Document that the process manager and live process limit are single-JVM only; multi-instance runtime requires a future DB/distributed-lock design.
- [ ] API surfacing:
  - when the process limit is hit during AI-node execution, map it to node/run failure with `error_code=ACP_PROCESS_LIMIT_REACHED`;
  - expose the error through existing `RunResponse.error_code`, `RunResponse.error_message`, `NodeExecutionResponse.error_code`, and `NodeExecutionResponse.error_message`;
  - if the exception is thrown before a node execution exists, map it to HTTP `409 Conflict` with the same code/message/details.

**Verification:**
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManagerTest"`
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeArchitectureTest"`
- Process manager test: with `runtime.acp_max_live_processes=1` and one live process for run A, `ensureProcess(runB, agent)` throws `AcpProcessLimitReachedException` with `ACP_PROCESS_LIMIT_REACHED`, does not spawn a process, and does not start/continue the run.
- Architecture test: `RuntimeController` is whitelisted to call `RuntimeQueryService` only for ACP process status; it must not depend on `adapters.plugin.agent.acp.AcpRuntimeStatusService` or any other adapter implementation class.
- API/runtime smoke: create two fake runs with max=1; second AI-node attempt fails fast with `ACP_PROCESS_LIMIT_REACHED` and no second process is started.
- API auth smoke: non-platform user gets 403 from `/api/runtime/acp/processes`; platform operator gets 200.

### Task 6: Execute AI nodes through ACP sessions and `ai_session_mode` (high)

**Goal:** replace AI-node subprocess execution with ACP session lifecycle and log writer while preserving isolated-vs-shared session behavior.

**Steps:**
- [ ] In `AiNodeExecutionService`, after materialization call `acpRuntimePort.executeNodeTurn(...)` instead of `runProcess(...)`.
- [ ] Catch `AcpProcessLimitReachedException` from `acpRuntimePort.executeNodeTurn(...)` and convert it to `RunStepService.NodeFailureException("ACP_PROCESS_LIMIT_REACHED", "ACP process limit reached", false, details)` so existing runtime failure persistence and API responses carry the limit error and do not launch the run further.
- [ ] Session selection:
  - `isolated_attempt_sessions` normal AI execution: `session/new`;
  - `isolated_attempt_sessions` rework with `resume_previous_session`: find previous succeeded execution for the same node with `agent_session_id`, then `session/load`;
  - `shared_run_session` first AI execution: `session/new`, save returned session id to `runs.run_session_id`, and assign it to the node execution;
  - `shared_run_session` later AI executions: `session/load(runs.run_session_id)` or reuse the live session handle, then assign the same id to the node execution;
  - if requested resume is missing, fail with `AGENT_SESSION_RESUME_FAILED`;
  - if `session/load` fails for isolated rework with `resume_previous_session`, audit `agent_session_load_failed` and fail with `AGENT_SESSION_RESUME_FAILED`;
  - if `session/load(runs.run_session_id)` fails for `shared_run_session`, audit `agent_session_load_failed` with `run_id`, `run_session_id`, `node_execution_id`, `node_id`, `coding_agent`, and adapter error, then fail with `AGENT_SESSION_RESUME_FAILED`;
  - never fall back from failed `session/load` to `session/new`; the only `session/new` paths are normal isolated execution and first shared-run AI execution.
  - remove Codex-specific `shared_run_session` rejection from `RunLifecycleService`, `GateDecisionPolicyService`, and `AiNodeExecutionService`; Codex ACP must use the same session topology as other agents.
- [ ] Model selection:
  - requested model = `node.model`;
  - after `session/new/load`, inspect ACP model state;
  - if requested model exists, call `session/set_model`;
  - if missing, use current/default model, audit `agent_model_fallback`, save `requested_model` and `effective_model`.
- [ ] `AcpFileLogTurnListener` writes ACP NDJSON lines to existing `agent.stdout.log`.
- [ ] Preserve `step-summary.json` extraction from workspace file; do not rely on stdout for summary.
- [ ] Capture token usage from ACP logs if available; otherwise return unknown usage without failing the node.

**Verification:**
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"`
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeGateDecisionServiceTest"`
- Integration with fake ACP server: new session, model fallback, resume previous session, timeout destroys process.
- Integration with fake ACP server: `shared_run_session` creates one ACP session id and records it on all AI node executions.
- Integration with fake ACP server: shared `session/load` failure audits `agent_session_load_failed` and fails the run with `AGENT_SESSION_RESUME_FAILED` without calling `session/new`.
- Integration with fake ACP server: isolated rework `session/load` failure audits `agent_session_load_failed` and fails with `AGENT_SESSION_RESUME_FAILED` without calling `session/new`.
- Codex ACP test: `shared_run_session` is accepted by run creation, gate rework policy, and AI execution session selection.

### Task 7: Gate ask-agent over long POST with model selection (medium)

**Goal:** ask-agent uses the same run ACP process and upstream session, not a new CLI subprocess.

**Steps:**
- [ ] Before executing an ask turn, call `acpProcessLifecyclePort.ensureProcess(run, codingAgent)`: if `acp_process_status=SUSPENDED` because gate idle timeout killed the process, respawn the process and load the upstream session through `session/load` before sending the user message to ACP. Application services depend on the port, not on `AcpProcessManager`.
- [ ] Add request field `model` to gate ask endpoint.
- [ ] Add streaming endpoint, keeping old non-streaming endpoint only as compatibility wrapper:
  - `POST /api/runs/gates/{gateId}/ask/stream`
  - response content type `application/x-ndjson`
- [ ] Resolve upstream ACP session from the AI node execution that opened the gate; if the gate execution itself is human, follow `gate.node_execution_id` to the prior/upstream AI execution already used by gate payload.
- [ ] Call ask-agent `prompt(sessionId, text, ASK_AGENT, listener)` with read-only turn policy so permission/write callbacks deny mutations for this turn even when the same shared ACP session was previously used by an AI-node turn.
- [ ] Reuse prototype pattern from `ChatAgentService.streamMessage`: long POST emits `thought`, `message`, `tool_call`, `tool_call_update`, `done`, `error`.
- [ ] Persist the user message to existing `GateChatMessageEntity` immediately when the ask request is accepted.
- [ ] Persist the agent message after successful completion. On client disconnect, timeout, cancel, or ACP error, cancel the ACP turn when possible and persist an agent message containing the error summary plus any partial assistant text already streamed.
- [ ] Frontend `GateChat.jsx` adds model selector and reads NDJSON chunks via auth-aware request helper.

**Verification:**
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.GateAskServiceTest"`
- Ask-agent after idle-suspend on gate: process respawns, `session/load` restores the upstream session, and the answer streams successfully.
- `cd frontend && npm run build`

### Task 8: Durable ACP log tab via file listener and parser (medium)

**Goal:** Log tab continues polling a file, but the file format becomes ACP-normalized.

**Steps:**
- [ ] Implement `AcpAgentLogParser` for NDJSON lines:
  - `agent_message_chunk` -> visible assistant text;
  - `agent_thought_chunk` -> optional thought prefix/section, matching current UI expectations;
  - `tool_call` and `tool_call_update` -> compact tool status lines;
  - `done`/`error` -> final status lines.
- [ ] Change `NodeLogService` to use ACP parser for AI nodes. Keep old parsers behind legacy detection if older stdout starts with vendor-specific JSON.
- [ ] Make `AcpFileLogTurnListener` flush complete lines only; current `NodeLogService.consumedLineDelimitedBytes` can then stay.
- [ ] Add tests with partial-line chunks, repeated tool updates, message chunks and errors.

**Verification:**
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.service.NodeLogServicePortTest"`

### Task 9: Idle timeout, gate suspension, resume after gate (high)

**Goal:** kill idle processes during long human gates and resume safely later.

**Steps:**
- [ ] Add `AcpProcessSweeper` scheduled job:
  - checks live `IDLE` processes;
  - if run status is `WAITING_GATE` or `HUMAN_TAKEOVER` and idle age exceeds `runtime.acp_idle_timeout_seconds`, call `suspendIdle(runId)`;
  - update `runs.acp_process_status` to `SUSPENDED`; do not change `run.status`.
- [ ] Before any ACP turn launched from a gate flow, call `acpProcessLifecyclePort.ensureProcess` so a suspended process respawns (application code uses the port, not `AcpProcessManager`):
  - ask-agent requests during `WAITING_GATE`/`HUMAN_TAKEOVER`;
  - gate approve/rework/submit/takeover-complete before the next AI node.
- [ ] On run final states (`COMPLETED`, `FAILED`, `CANCELLED`, `CRASHED`), stop process and mark `STOPPED`.
- [ ] In the `recoverActiveRuns()` implementation behind `ExecutionCommandUseCase` (`RuntimeCommandService`/`RunLifecycleService` path), clean up orphaned ACP processes before status recovery; `RuntimeRecoveryInitializer` must only delegate to `executionCommandUseCase.recoverActiveRuns()`:
  - query runs with `acp_process_status IN ('ACTIVE','IDLE')` and non-null `acp_process_pid`;
  - call `acpProcessLifecyclePort.cleanupOrphan(...)` for each recorded PID (application service depends on the port, not on `AcpOrphanProcessCleaner`);
  - clear `runs.acp_process_pid` after successful kill or when the PID no longer exists;
  - mark non-terminal `ACTIVE`/`IDLE` rows as `SUSPENDED` because in-memory stdio handles are gone after backend restart;
  - mark terminal rows as `STOPPED`.
- [ ] Recovery after backend restart:
  - existing runtime recovery may first mark active runs as `CRASHED`, matching current behavior;
  - if user/operator invokes recovery and the run uses `shared_run_session`, the next AI turn must attempt `session/load(runs.run_session_id)`;
  - if that load fails, audit `agent_session_load_failed` and fail recovery/run with `AGENT_SESSION_RESUME_FAILED`; do not create a replacement shared session.

**Verification:**
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest"`
- `cd backend && ./gradlew test --tests "ru.hgd.sdlc.ArchitectureTest"` — application services call `AcpProcessLifecyclePort`, not `AcpProcessManager`/`AcpOrphanProcessCleaner`.
- Fake clock/sweeper test: waiting gate process is killed after timeout, `run.status` remains `WAITING_GATE`, `acp_process_status` becomes `SUSPENDED`, and both ask-agent and the next AI node respawn through `ensureProcess`.
- Startup recovery test: create a fake long-running ACP process, persist its PID with `acp_process_status=IDLE`, invoke `recoverActiveRuns()` through `ExecutionCommandUseCase`, assert process is no longer alive, `acp_process_pid` is cleared, `acp_process_status=SUSPENDED`, and `run.status` is unchanged; keep `RuntimeRecoveryInitializer` test limited to delegation.
- Startup recovery safety test: persist a stale/nonexistent PID and assert recovery clears PID, marks `SUSPENDED`, and does not fail startup.
- Recovery session-loss test: for a `CRASHED`/recovering `shared_run_session` run with `runs.run_session_id`, fake ACP `session/load` fails; assert audit `agent_session_load_failed`, run recovery fails with `AGENT_SESSION_RESUME_FAILED`, and no `session/new` call is made.

### Task 10: UI/API model truth and process observability (medium)

**Goal:** run-console shows actual model and live ACP process status.

**Steps:**
- [ ] Add `requested_model` and `effective_model` to `RuntimeController.NodeExecutionResponse`.
- [ ] In `NodeDetailPanel.jsx`, compute Node Model from `nodeExecution.effective_model || nodeExecution.requested_model || nodeModel.model || 'default'`; show fallback tag when requested differs from effective.
- [ ] Add run-level ACP process fields to `RunResponse`: `acp_process_status`, `acp_process_started_at`, `acp_process_last_seen_at`, `acp_process_command`, `acp_process_pid`.
- [ ] In Run Info, show ACP process status and command for admins/operators.
- [ ] In Settings page, show `live/max` ACP processes and per-agent counts from `/api/runtime/acp/processes`.
- [ ] In Run Console / Flow Debugger failure surfaces, render `ACP_PROCESS_LIMIT_REACHED` using existing error display/message plumbing instead of a generic execution failure.

**Verification:**
- `cd frontend && npm run build`
- Frontend tests for Node Model fallback display.
- Frontend test: run/node error with `error_code=ACP_PROCESS_LIMIT_REACHED` is displayed through the existing run/node error surface instead of a generic execution failure.

### Task 11: Cleanup legacy session mode and final verification (medium)

**Goal:** remove dead CLI session code and prove the migration end-to-end.

**Steps:**
- [ ] Rewrite `selectAgentSession` as ACP session topology selection; do not delete `AiSessionMode`.
- [ ] Remove `appendSessionCommand` tests or rewrite them as ACP command/default tests.
- [ ] Keep `agent_session_id` naming in DB/API for compatibility; remove only CLI-specific assumptions around caller-supplied session ids.
- [ ] Treat this plan as the single migration source. Do not restore or update superseded legacy ACP planning docs; remove any remaining references to them.
- [ ] Update runtime docs for the final ACP behavior after implementation, deriving them from this plan.
- [ ] Add runtime docs for settings:
  - `runtime.agent_launch_command.<agent>`
  - `runtime.ai_timeout_seconds`
  - `runtime.acp_idle_timeout_seconds`
  - `runtime.acp_max_live_processes`
- [ ] Run full verification.

**Verification:**
- `cd backend && ./gradlew test`
- `cd frontend && npm run build`
- Manual fake ACP run:
  - launch run with AI node;
  - verify process cwd is runId folder;
  - verify `agent.stdout.log` contains ACP NDJSON;
  - verify Node Model shows effective model;
  - wait at human gate past idle timeout;
  - ask agent from the gate chat and verify process respawns before the ask turn;
  - approve/rework and verify process respawns;
  - verify live process count returns to zero after run completion.

---

## Risks and Mitigations

| Risk | Probability | Impact | Mitigation |
| --- | --- | --- | --- |
| ACP method names/schema drift | medium | high | Generate DTOs or validate against `@agentclientprotocol/sdk` schema; keep fake ACP server tests close to production calls. |
| Process leaks after timeout/backend crash | medium | high | Centralize all process ownership in `AcpProcessManager`, add `@PreDestroy`, persist PID/marker file, kill orphaned recorded PIDs in the `recoverActiveRuns()` implementation behind `ExecutionCommandUseCase`, and expose live status endpoint. |
| PID reuse causes wrong process kill | low | high | Before killing startup orphan PID, compare `ProcessHandle.Info.startInstant()` and command/commandLine against recorded `acp_process_started_at` and `acp_process_command`; if verification is ambiguous, skip kill, clear no state automatically, and audit `acp_orphan_process_cleanup_skipped`. |
| Single-JVM process limit assumption becomes invalid | low | high | Document single-JVM runtime scope now; if backend runtime becomes multi-instance, add DB/distributed lease before enabling multiple runtime nodes. |
| Process limit failure is hidden as generic agent failure | medium | medium | Use explicit `ACP_PROCESS_LIMIT_REACHED` code, details payload, API conflict mapping for pre-node failures, and frontend copy for run/node failures. |
| Shared ACP session is lost but run silently continues with new context | medium | high | Treat failed `session/load(runs.run_session_id)` as fatal: audit `agent_session_load_failed`, fail with `AGENT_SESSION_RESUME_FAILED`, and never replace the shared session with `session/new`. |
| Model fallback hidden from user | medium | medium | Persist `requested_model` and `effective_model`; display fallback tag in Info tab and audit `agent_model_fallback`. |
| Ask-agent mutates workspace during gate | medium | high | Add read-only turn mode; permission and write callbacks deny mutations for ask. |
| Legacy log parser regressions | medium | low | ACP logs use new parser; legacy parser fallback remains for existing historical runs. |
| Hidden `ai_session_mode` behavior regresses | medium | high | Preserve API/DB fields, add fake ACP tests for isolated and shared session modes, and keep frontend hidden fields. |
| OpenCode scope creeps into migration | medium | medium | Keep OpenCode out of this plan; add it later as a separate provider/template/wrapper project. |

---

## Critical Points

- Do not add a second settings namespace for ACP commands unless product explicitly reverses this decision. Existing `agent_launch_command` must remain the editable command.
- Store run-level ACP session id only for `ai_session_mode=shared_run_session` in existing `runs.run_session_id`; still copy the actual session id to each `node_executions.agent_session_id`.
- Do not fallback from failed `session/load` to `session/new`. Explicit rework resume and shared-run session loss both audit `agent_session_load_failed` and fail with `AGENT_SESSION_RESUME_FAILED`.
- Do not rename `agent_session_id` during ACP migration. It remains the coding-agent session id field and now receives ids returned by ACP.
- Codex must follow the same ACP session topology as Qwen/GigaCode/Claude; remove legacy shared-session rejection after adding fake ACP coverage.
- Do not add OpenCode in this migration.
- Persist `runs.acp_process_pid` and write `.hgsdlc/acp/process.json` for every spawned ACP process; startup recovery must kill recorded orphan processes before respawning new ones.
- Gate ask-agent must call `ensureProcess` before its ACP turn, because idle timeout can suspend the process while the run is waiting at a gate.
- Application-layer services must reach ACP process lifecycle (`ensureProcess`/`stop`/`suspendIdle`/`cleanupOrphan`) only through `AcpProcessLifecyclePort`; depending on `AcpProcessManager`/`AcpOrphanProcessCleaner` directly breaks `ArchitectureTest.applicationMustNotDependOnAdaptersOrWebJpaDetails`.
- When `runtime.acp_max_live_processes` is reached, fail fast with `ACP_PROCESS_LIMIT_REACHED`; do not wait for a process slot and do not launch the run further in this migration.
- Do not show `node.model` as the truth after ACP migration. The UI must prefer `nodeExecution.effective_model`.
- Do not run ACP server processes through `ProcessExecutionPort`; that port remains for command nodes and short-lived processes.
- Do not rely on stdout text for step summary. The agent must still write `step-summary.json` in the workspace.

---

## Final Acceptance Criteria

- [ ] All in-scope coding agents are supported in ACP mode: `qwen`, `gigacode`, `claude`, `codex`.
- [ ] Existing runtime settings still use `agent_launch_command`; defaults are ACP commands.
- [ ] Each run has at most one live ACP process, cwd is the runId workspace folder.
- [ ] Hidden `ai_session_mode` remains supported: `isolated_attempt_sessions` creates separate ACP sessions per AI node/attempt, `shared_run_session` uses one ACP session id for the whole run.
- [ ] Lost shared ACP session fails the run/recovery with `AGENT_SESSION_RESUME_FAILED` and audit `agent_session_load_failed`; no fallback `session/new` is performed.
- [ ] Single-JVM live ACP process limit is enforced and visible through API/UI.
- [ ] Hitting the live ACP process limit returns/surfaces `ACP_PROCESS_LIMIT_REACHED` in API and UI without starting another process or continuing the run.
- [ ] Backend startup kills recorded orphan ACP processes from previous JVM runs and clears stale `acp_process_pid`.
- [ ] Prompt timeout kills/cancels stuck ACP turns.
- [ ] Idle gate timeout suspends live process; later gate ask-agent and gate resolution both respawn through `ensureProcess`.
- [ ] Rework supports both new session and resume previous node session using DB session id.
- [ ] Ask-agent uses long POST streaming with model selection and read-only permissions.
- [ ] Log tab reads ACP-normalized file output.
- [ ] Node Info shows actual effective model, including fallback from missing YAML model.
- [ ] `cd backend && ./gradlew test` passes.
- [ ] `cd frontend && npm run build` passes.
