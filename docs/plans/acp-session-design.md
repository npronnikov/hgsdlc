# ACP Session Design — Идея

## Контекст

Идея переехать с текущей subprocess-модели запуска агентов (claude CLI, qwen CLI) на ACP (Agent Client Protocol) — протокол JSON-RPC 2.0 over stdio, который эти агенты поддерживают нативно:
- Claude: `npx @agentclientprotocol/claude-agent-acp`
- Qwen: `qwen --acp`
- Codex: `npx @zed-industries/codex-acp`
- Gigacode: форк Qwen, тот же флаг

## Ключевой принцип

**Один ACP процесс на весь run. Новая ACP сессия на каждую AI-ноду по умолчанию, с возможностью переиспользовать предыдущую (как заложено сейчас).**

- Процесс агента — один на `run` (живёт между нодами, держит рабочее дерево «тёплым»).
- Сессия — по умолчанию новая на каждый запуск AI-ноды (`session/new`). Это сохраняет текущую flow-semantics: каждая нода получает чистый контекст, а structured handoff между нодами идёт только через `step-summary.json`.
- Переиспользование сессии (`session/resume`) — только по явной node-level policy `resume_previous_session` (rework). Никакого run-level режима.

Убрать `AiSessionMode` (`SHARED_RUN_SESSION` / `ISOLATED_ATTEMPT_SESSIONS`) полностью. Выбор сессии остаётся ровно один — node-level `ReworkSessionPolicy` (`new_session` по умолчанию / `resume_previous_session`), который уже есть в коде.

## Сессионная модель

```
RunEntity.acpProcessStatus       ← статус живого процесса на run (см. lifecycle)
NodeExecutionEntity.acpSessionId ← authoritative ID ACP-сессии конкретного запуска ноды
```

- На уровне `run` ACP-сессия НЕ хранится — на run живёт только процесс.
- `acp_session_id` ноды — источник правды: `resume_previous_session` поднимает сессию предыдущего успешного запуска ТОЙ ЖЕ ноды; `ask-agent` проксирует в `acp_session_id` upstream AI-ноды гейта.

## Lifecycle процесса

Процесс живёт на уровне `run`; ACP-сессии создаются/возобновляются внутри него на уровне ноды.

`AcpProcessStatus` (ENUM на `runs.acp_process_status`):
```
IDLE       ← процесс жив, prompt не в полёте (стартовое состояние между нодами)
ACTIVE     ← prompt конкретной ноды/ask в полёте
SUSPENDED  ← процесс убит по keepalive timeout на долгом human gate; acp_session_id нод сохранены в БД
STOPPED    ← run завершён/отменён, процесс убит окончательно
```
(`null` = процесс ещё ни разу не стартовал — ленивый старт на первой AI-ноде.)

Переходы:
```
Run создан              → acp_process_status = null (процесс не спавнится заранее)
Первая AI-нода начата   → ensureProcess(run): spawn → IDLE → ACTIVE
                          внутри: session/new (или session/resume по policy ноды)
AI-нода завершена       → ACTIVE → IDLE
Human gate < keepalive  → остаётся IDLE (процесс жив, acpSessionId нод в БД)
Human gate > keepalive  → IDLE → SUSPENDED (SIGTERM), процесс убит
Gate resolved (после SUSPENDED) → ensureProcess: respawn → IDLE;
                          следующая нода делает session/resume по своему acp_session_id
Run завершён/отменён    → STOPPED (kill процесса, удаление из AcpProcessManager)
```

Ключевые требования:
- **Ленивый старт.** Процесс не спавнится при создании run — только на первой AI-ноде. Flow без AI-нод процесс не поднимает.
- **Keepalive.** Параметр `runtime.acp.keepalive_seconds`. Фоновый sweeper (по аналогии с `RunScheduleDispatchJob`) переводит `IDLE`-процессы, простаивающие дольше keepalive на human-гейте, в `SUSPENDED`.
- **Resume после SUSPENDED.** Так как сессия хранится на ноде, после respawn возобновляется сессия конкретной ноды по её `acp_session_id` (а не «сессия run»).
- **Concurrency.** Параметр `runtime.acp.max_concurrent_runs`. `AcpProcessManager` отказывает в `ensureProcess`, если лимит живых процессов исчерпан (run ждёт слота, как при `allow_parallel_runs=false`).

## Как решаются проблемы

### Rework (шаг 5 → шаг 1)

По умолчанию rework стартует **новую** сессию для ноды (`new_session`) — нода переисполняется с чистого контекста, а нужный handoff передаётся через `step-summary.json`. Это сохраняет текущую flow-semantics.

Если у ноды policy `resume_previous_session`, при возврате на неё поднимается сессия предыдущего успешного запуска этой ноды: `session/resume(node.acpSessionId)` — агент помнит свой прошлый проход. Policy задаётся в YAML ноды (`on_rework.session_policy`), как сейчас.

Вся run-level логика выбора сессии (`AiSessionMode`, `selectAgentSession()` с веткой `shared_run_session`) уходит. Остаётся ровно одна развилка по node-level `ReworkSessionPolicy`: `NEW_SESSION` → `acpRuntimePort.startNewSession(...)`, `RESUME_PREVIOUS_SESSION` → `acpRuntimePort.resumeSession(prevExecution.acpSessionId, ...)`.

### Ask agent (гейт-чат)

```
human gate открыт → процесс IDLE
пользователь задаёт вопрос →
  GateAskService (application) → acpRuntimePort.promptReadOnly(runId, upstreamNodeAcpSessionId, ...)
```

- Сессия берётся из **upstream AI-ноды** гейта (`node_executions.acp_session_id`), не из самого гейта.
- Никакого нового subprocess. Write-операции агента блокируются через read-only turn — пока стоим на гейте, агент не правит рабочее дерево.
- Стриминг ответа идёт через Spring MVC: эндпоинт `POST /gates/{gateId}/ask/stream` отдаёт `StreamingResponseBody` (ndjson). Фронтенд читает поток через auth-aware хелпер `apiStream` (тот же Bearer-токен, что и `apiRequest`), не сырым `fetch`.

### Параллельные runs

```
AcpProcessManager: Map<UUID runId, AcpRunSession>
Run A → AcpRunSession (процесс A)
Run B → AcpRunSession (процесс B)
```

Новый параметр `runtime.acp.max_concurrent_runs` (аналог MAISTER_MAX_CONCURRENT_RUNS=6).

## Что уходит из кода

- `AgentSessionCommandMode` (NEW_SESSION / RESUME_PREVIOUS_SESSION)
- `AiSessionMode` (SHARED / ISOLATED)
- `appendSessionCommand()` во всех стратегиях
- `selectAgentSession()` — вся логика
- `resolveReworkContext()` — вся логика
- `DefaultProcessExecutionAdapter` как механизм для агентных нод (остаётся для git и command-нод)
- `GateAskService` — переписывается в 10 строк

## Что появляется

```
AcpProcessManager          ← @Component singleton
  start(runId, worktreePath) → AcpRunSession
  resume(runId, acpSessionId) → AcpRunSession
  get(runId) → AcpRunSession
  suspend(runId)
  stop(runId)

AcpRunSession
  process: Process
  connection: AcpClientSideConnection
  acpSessionId: String
  status: ACTIVE | IDLE | SUSPENDED
  prompt(text, readOnly?, SessionUpdateListener) → PromptTurnResult   // blocking MVC, не reactive

AcpClientSideConnection    ← JSON-RPC 2.0 over stdio, ~200 строк Java
  initialize()
  newSession(cwd)
  resumeSession(acpSessionId, cwd)
  prompt(acpSessionId, text, SessionUpdateListener)
  onUpdate → Consumer<SessionUpdate>   // инкрементальные апдейты стримятся в ndjson через StreamingResponseBody
```

> Стек — Spring **MVC**, не WebFlux: стриминг идёт через `StreamingResponseBody` + `SessionUpdateListener` (callback), без `Flux`/реактивщины.

## DB-изменения

На `runs`:
- удалить `ai_session_mode`, `run_session_id` (run-level сессии больше нет);
- добавить `acp_process_status VARCHAR(32)` (nullable; null = процесс не стартовал), `acp_process_started_at`, `acp_process_last_seen_at` (для keepalive sweeper).

На `node_executions`:
- переименовать существующую `agent_session_id` → `acp_session_id` (одна колонка, не дубль; это authoritative ID сессии запуска ноды).

На `run_schedules`:
- удалить `ai_session_mode`.

(Подробный formatted-sql — в `065-acp-runtime.sql`, см. план Task 1.)

## Стратегии агентов и конфиг ACP-команд

Стратегии `ClaudeCodingAgentStrategy` / `QwenCodingAgentStrategy` / `GigacodeCodingAgentStrategy` / `CodexCodingAgentStrategy` остаются Spring-бинами (резолв per `coding_agent`, материализация rules/skills/prompt), но `appendSessionCommand()` из них уходит — выбор/возобновление сессии теперь делает ACP-транспорт, а не CLI-флаги.

ACP-запуск конфигурируется новым ключом настроек по аналогии с `runtime.agent_launch_command.<agent>`:

```
runtime.agent_acp_command.<agent>   ← как спавнить агента в ACP-режиме
```

Дефолты (в `AgentTemplateLoader.defaultAgentAcpCommand(agent)`, как уже сделано для launch/init):

| agent    | ACP-команда (default)                          |
|----------|------------------------------------------------|
| claude   | `npx -y @agentclientprotocol/claude-agent-acp` |
| qwen     | `qwen --acp`                                   |
| gigacode | `gigacode --acp`                               |
| codex    | `npx -y @zed-industries/codex-acp`             |

- Команда — это только spawn ACP-сервера; `{{MODEL}}`/`{{PROMPT}}` сюда не подставляются (prompt уходит через `session/prompt`, модель — параметр сессии).
- Ключи `runtime.agent_launch_command.*` / `runtime.agent_init_command.*` остаются для command-нод и `/init`, но для AI-нод не используются.
- Login-shell (`bash -lc`) и `runtime.agent_acp_command` оверрайдятся через настройки, как сейчас launch-команды.

## Транспорт

ACP транспорт — **stdio**, не HTTP. Агент спавнится как subprocess, общение через stdin/stdout с newline-delimited JSON (JSON-RPC 2.0). Spring выступает ACP-клиентом.

## Резюме

- Run-level режим сессий (`AiSessionMode`) убран; остаётся node-level `ReworkSessionPolicy` (new по умолчанию / resume по rework)
- Один процесс на run, новая ACP-сессия на каждую AI-ноду (resume — только по явной policy)
- `selectAgentSession()` / `resolveReworkContext()` → убраны
- `AcpProcessManager` держит живые сессии
- `AcpClientSideConnection` говорит JSON-RPC по stdio
- Стриминг ask-ответов через StreamingResponseBody (read-only turn)
