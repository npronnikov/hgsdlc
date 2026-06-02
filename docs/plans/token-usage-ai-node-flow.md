# AI Node Execution and Token Usage Capture

## Purpose

This document describes in detail:

- how an AI node should execute in runtime;
- which actions should happen in which transaction;
- where token usage parsing from agent logs should be invoked;
- how agent-specific parsing strategies should be resolved;
- how token usage persistence should be isolated so failures do not affect the main flow outcome.

The target feature is token usage capture for AI node executions with run-level aggregation.

## High-Level Positioning

Token usage capture is **not** a domain service.

It should be split into:

- **application orchestration service**: `TokenUsageCaptureService`
- **application transaction service**: `TokenUsageTxService`
- **agent-specific parser strategies**: `AgentTokenUsageParser` implementations

Why this is not a domain service:

- the logic depends on infrastructure concerns such as stdout/stderr log files;
- the logic depends on agent-specific wire formats;
- the logic persists denormalized JSON snapshots;
- the logic emits audit diagnostics;
- the logic must be best-effort and must never control domain success/failure of the node.

The domain model may contain a `TokenUsage` value object, but the orchestration around file reading, parsing, persistence, and audit belongs to the application layer.

## Proposed Components

### 1. `TokenUsage`

Location:

- `backend/src/main/java/ru/hgd/sdlc/domain/execution/TokenUsage.java`

Role:

- normalized immutable value object;
- safe representation of known or unknown usage;
- supports aggregation across node executions.

Example responsibilities:

- `unknown()`
- `plus(TokenUsage other)`
- `isKnown()`
- serialization/deserialization helper usage through existing JSON mapper utility

### 2. `AgentTokenUsageParser`

Location:

- `backend/src/main/java/ru/hgd/sdlc/application/execution/usage/AgentTokenUsageParser.java`

Role:

- application port for parsing agent-specific output formats.

Example contract:

```java
public interface AgentTokenUsageParser {
    boolean supports(String codingAgent);

    AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request);
}
```

Implementations:

- `CodexTokenUsageParser`
- `ClaudeTokenUsageParser`
- `QwenTokenUsageParser`
- `GigacodeTokenUsageParser`
- `FallbackTokenUsageParser`

### 3. `TokenUsageCaptureService`

Location:

- `backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageCaptureService.java`

Role:

- orchestrates capture after AI invocation;
- reads logs;
- resolves parser strategy by coding agent;
- converts parser result into normalized usage;
- delegates persistence to a separate transaction service;
- swallows all exceptions and never changes node/run outcome.

This service should be **non-transactional** or transaction-neutral.

### 4. `TokenUsageTxService`

Location:

- `backend/src/main/java/ru/hgd/sdlc/application/execution/TokenUsageTxService.java`

Role:

- persists `node_executions.token_usage_json`;
- recomputes and persists `runs.token_usage_json`;
- writes audit events about capture success, unavailability, or failure.

This service should use `@Transactional(propagation = Propagation.REQUIRES_NEW)`.

## Current AI Node Runtime Flow

The current orchestration lives in:

- [backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java)

The current flow is broadly:

1. Parse flow snapshot.
2. Resolve coding agent strategy.
3. Materialize workspace and prompt package.
4. Append startup audit events.
5. Run external agent process.
6. Handle cancellation or execution failure.
7. Validate outputs.
8. Extract step summary and route.
9. Mark node execution succeeded or fail later on routing logic.

Token usage capture should be inserted after step 5 and before steps 6-8 can short-circuit the flow.

## Proposed AI Node Flow with Transactions

Below is the proposed detailed runtime sequence.

### Phase A. Runtime enters AI node

Primary class:

- `AiNodeExecutionService`

Transaction:

- whatever current run-step orchestration transaction is active

Actions:

1. Load `FlowModel` from `run.flowSnapshotJson`.
2. Render instruction template if needed.
3. Resolve rework context if applicable.
4. Resolve execution context and workflow progress.
5. Resolve the runtime coding agent strategy using existing logic.
6. Select session mode and session id.
7. Persist selected session on `NodeExecutionEntity`.

Persistence step:

- `NodeExecutionTxService.assignAgentSession(...)`

Transaction:

- already implemented as `REQUIRES_NEW`

Result:

- session selection is durable even if later execution fails.

### Phase B. Workspace materialization

Primary class:

- `CodingAgentPort` implementation

Transaction:

- no special new transaction required here beyond current behavior

Actions:

1. Materialize rules.
2. Materialize skills.
3. Build prompt package.
4. Resolve stdout/stderr paths.
5. Resolve final launch command.

Result:

- runtime now knows:
  - `codingAgent`
  - `stdoutPath`
  - `stderrPath`
  - `workingDirectory`
  - `command`

### Phase C. Agent invocation start audit

Primary class:

- `AiNodeExecutionService`
- `AuditTxService`

Transaction:

- same pattern as current runtime audit writes

Actions:

1. Append `prompt_package_built`.
2. Append `agent_invocation_started`.

This stays unchanged.

### Phase D. Run external process

Primary class:

- `AiNodeExecutionService`
- `ProcessExecutionPort`

Transaction:

- no new DB transaction needed for process execution itself

Actions:

1. Invoke `runProcess(...)`.
2. Wait for completion, cancellation, or `IOException`.

Possible outcomes:

- process completed with exit code `0`
- process completed with non-zero exit code
- process cancelled
- process execution failed before normal completion

## Where Token Usage Capture Must Run

Token usage capture must run immediately after the agent process has either:

- completed normally;
- been cancelled;
- failed with `IOException` after log files may already contain partial data.

It must run **before**:

- `exitCode != 0` causes a `NodeFailureException`;
- output validation runs;
- step summary extraction or routing logic runs.

Reason:

- token usage belongs to the invocation attempt itself, not to whether the node later passed output validation or routing checks.

## Exact Integration Point

In `AiNodeExecutionService`, the call should happen right after `runProcess(...)` and inside the relevant catch branches.

Conceptually:

```java
try {
    agentResult = runProcess(...);
} catch (ProcessExecutionPort.ProcessCancelledException ex) {
    tokenUsageCaptureService.captureAfterAiInvocation(
            run,
            execution,
            flowModel.getCodingAgent(),
            agentInvocationContext.stdoutPath(),
            agentInvocationContext.stderrPath(),
            null
    );
    nodeExecutionTxService.markNodeExecutionCancelled(run.getId(), execution.getId(), ex.getMessage());
    return false;
} catch (IOException ex) {
    tokenUsageCaptureService.captureAfterAiInvocation(
            run,
            execution,
            flowModel.getCodingAgent(),
            agentInvocationContext.stdoutPath(),
            agentInvocationContext.stderrPath(),
            null
    );
    throw ...
}

tokenUsageCaptureService.captureAfterAiInvocation(
        run,
        execution,
        flowModel.getCodingAgent(),
        agentInvocationContext.stdoutPath(),
        agentInvocationContext.stderrPath(),
        agentResult.exitCode()
);

if (agentResult.exitCode() != 0) {
    throw ...
}

nodeExecutionSupportService.validateNodeOutputs(...);
```

## Detailed Behavior of `TokenUsageCaptureService`

This is an application orchestration service.

Suggested method:

```java
public void captureAfterAiInvocation(
        RunEntity run,
        NodeExecutionEntity execution,
        String codingAgent,
        Path stdoutPath,
        Path stderrPath,
        Integer exitCode
)
```

### Step 1. Normalize agent id

Actions:

1. Normalize `codingAgent` to the canonical internal key.
2. Example normalized values:
   - `codex`
   - `claude`
   - `qwen`
   - `gigacode`

This should use the same normalization style as existing runtime code.

### Step 2. Read logs best-effort

Actions:

1. Try to read stdout if path exists.
2. Try to read stderr if path exists.
3. If either file is absent, use `null` or empty string.
4. Do not throw if reading fails.

Rules:

- missing stdout is not a flow error;
- unreadable logs are not a flow error;
- extremely large logs may later need size guards, but the initial version can read local files directly after process end.

### Step 3. Resolve parser strategy

Actions:

1. `TokenUsageCaptureService` receives `List<AgentTokenUsageParser>`.
2. In constructor, build a map by normalized coding agent.
3. On capture, lookup parser by normalized `codingAgent`.
4. If not found, use `FallbackTokenUsageParser`.

Important:

- `AiNodeExecutionService` should pass only the agent id;
- parser strategy resolution belongs inside `TokenUsageCaptureService`;
- parser registry must be independent from `CodingAgentPort`.

### Step 4. Parse usage

Actions:

1. Build `AgentTokenUsageParseRequest`.
2. Pass stdout, stderr, exit code, and session id if needed.
3. Parser returns normalized parse result.

Example result:

```java
public record AgentTokenUsageParseResult(
        TokenUsage usage,
        String source,
        List<String> warnings
) {}
```

Contract:

- parser must never throw for malformed or unknown content;
- unknown formats produce `TokenUsage.unknown()`;
- warnings should explain why usage is unavailable or partial.

### Step 5. Persist in separate transaction

Actions:

1. Delegate to `TokenUsageTxService.persistCapturedUsage(...)`.
2. This method uses `REQUIRES_NEW`.

This is critical:

- failure in token usage persistence must not roll back main node logic;
- failure in main node logic must not roll back already captured token usage.

### Step 6. Swallow all exceptions

Actions:

1. `TokenUsageCaptureService` catches all exceptions from:
   - log reading
   - parser resolution
   - parser execution
   - persistence delegation
2. It then attempts a failure audit via transactional service.
3. It never rethrows.

Effect:

- token usage capture is fully best-effort.

## Detailed Behavior of `TokenUsageTxService`

This is an application transaction service.

Suggested responsibilities:

- persist node-level usage;
- recompute run-level aggregate;
- append diagnostic audit event.

### Method A. Persist successful or unavailable capture

Suggested signature:

```java
@Transactional(propagation = Propagation.REQUIRES_NEW)
public void persistCapturedUsage(
        UUID runId,
        UUID nodeExecutionId,
        String codingAgent,
        AgentTokenUsageParseResult result
)
```

Detailed steps:

1. Load `RunEntity`.
2. Load `NodeExecutionEntity`.
3. Serialize `result.usage()` into `node_executions.token_usage_json`.
4. Save the node execution row.
5. Load all node executions for the run.
6. Recompute aggregate usage from all execution rows.
7. Serialize aggregate into `runs.token_usage_json`.
8. Save the run row.
9. Append audit event:
   - `token_usage_captured` if usage is known
   - `token_usage_unavailable` if usage is unknown

### Method B. Persist capture failure diagnostic

Suggested signature:

```java
@Transactional(propagation = Propagation.REQUIRES_NEW)
public void persistCaptureFailure(
        UUID runId,
        UUID nodeExecutionId,
        String codingAgent,
        String message
)
```

Detailed steps:

1. Do not touch node usage fields if capture did not produce reliable output.
2. Append audit event `token_usage_capture_failed`.
3. Keep payload small and diagnostic-only.

Do not store full stdout or stderr in this audit.

## Aggregate Recompute Rules

Run aggregate should be recomputed from persisted node execution rows after every capture.

Reason:

- retries and reworks spend tokens too;
- incremental deltas are easy to corrupt;
- recompute is simpler and safer than rollback math.

### Aggregate input set

Use:

- `ExecutionNodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)`

Then filter to AI node executions if necessary.

### Aggregate semantics

For each node execution row:

1. If `token_usage_json` is valid and known, include it in totals.
2. If `token_usage_json` is absent, invalid, or unknown, increase `missingNodeExecutions`.
3. `knownNodeExecutions` is the number of executions with parseable known usage.

This allows the UI to show:

- known totals;
- partial aggregate warning;
- number of missing executions.

## Audit Events

Audit should remain diagnostic and lightweight.

### `token_usage_captured`

When:

- parser found known usage and persistence succeeded

Payload shape:

```json
{
  "node_execution_id": "...",
  "coding_agent": "codex",
  "source": "stdout:turn.completed.usage",
  "warnings": [],
  "run_aggregate_known": true,
  "missing_node_executions": 0
}
```

### `token_usage_unavailable`

When:

- parser completed normally but could not find reliable usage

Payload should include:

- coding agent
- parser source if any
- warnings
- aggregate partial state

### `token_usage_capture_failed`

When:

- orchestration failed unexpectedly

Payload should include:

- coding agent
- concise error message
- optionally which stage failed: `read_logs`, `parse`, `persist`

It should not include giant raw logs.

## Transaction Matrix

### Main AI node orchestration

Owner:

- `AiNodeExecutionService`

Transaction:

- existing runtime transaction

Contains:

- flow parsing
- agent strategy resolution
- process invocation
- output validation
- route computation
- throwing `NodeFailureException`

### Node lifecycle writes

Owner:

- `NodeExecutionTxService`

Transaction:

- `REQUIRES_NEW`

Contains:

- `assignAgentSession`
- `markNodeExecutionSucceeded`
- `markNodeExecutionFailed`
- `markNodeExecutionCancelled`

### Token usage persistence

Owner:

- `TokenUsageTxService`

Transaction:

- `REQUIRES_NEW`

Contains:

- persist node usage
- recompute run aggregate
- append token usage audit

### Why separate transactions are required

1. Agent output may contain useful usage even when node later fails.
2. Output validation may fail after the process exits successfully.
3. Parser or JSON serialization bugs must not break runtime execution.
4. Node failure must not erase already captured usage.

## Success, Failure, and Cancellation Scenarios

### Scenario 1. Process exits with `0`, outputs valid

Flow:

1. process completes
2. token usage capture runs
3. node outputs validated
4. step summary parsed
5. routing resolved
6. node marked succeeded

Result:

- node may succeed
- usage captured independently

### Scenario 2. Process exits with `1`, stdout contains usage

Flow:

1. process completes with non-zero exit
2. token usage capture runs
3. usage is persisted
4. runtime throws node failure
5. node marked failed by existing flow

Result:

- node is failed
- token usage is still preserved

### Scenario 3. Process exits with `0`, but output validation fails

Flow:

1. process completes
2. token usage capture runs
3. usage is persisted
4. `validateNodeOutputs(...)` fails
5. runtime marks node failed

Result:

- output contract failure does not erase token usage

### Scenario 4. Parser cannot understand format

Flow:

1. process completes
2. parser returns `TokenUsage.unknown()`
3. tx service stores unknown node usage or null-equivalent normalized structure
4. run aggregate becomes partial
5. runtime continues normally

Result:

- no runtime regression
- UI can show partial or unavailable state

### Scenario 5. Parser throws unexpectedly

Flow:

1. process completes
2. capture service catches exception
3. capture failure audit written in separate transaction
4. runtime continues as if token usage feature did not exist

Result:

- original node outcome remains source of truth

### Scenario 6. Process cancelled

Flow:

1. cancellation is raised
2. capture service attempts best-effort parsing from partial logs
3. cancellation status is persisted
4. flow returns without further node processing

Result:

- partial usage may be available
- if unavailable, cancellation still works correctly

## Recommended Separation of Concerns

### `AiNodeExecutionService`

Should know:

- when to invoke token capture
- which coding agent id was used
- where stdout/stderr are located

Should not know:

- agent log format details
- parser-specific field names
- aggregate recompute rules

### `TokenUsageCaptureService`

Should know:

- how to read logs
- how to resolve parser by coding agent
- how to handle best-effort semantics
- when to call transactional persistence

Should not know:

- node routing decisions
- node success/failure semantics
- how to launch coding agents

### `AgentTokenUsageParser`

Should know:

- only how to parse one family of agent output format

Should not know:

- repositories
- run aggregation
- audit persistence
- node lifecycle

### `TokenUsageTxService`

Should know:

- how to persist usage snapshots
- how to recompute aggregate
- how to append token usage diagnostics

Should not know:

- how to read log files
- how to interpret raw Codex or Claude JSONL

## Final Recommendation

The cleanest design is:

1. keep AI node execution orchestration in `AiNodeExecutionService`;
2. invoke token usage capture immediately after agent process completion or interruption;
3. pass only the effective `codingAgent` and log paths into `TokenUsageCaptureService`;
4. resolve parser strategy inside `TokenUsageCaptureService`;
5. persist usage and aggregate in `TokenUsageTxService` with `REQUIRES_NEW`;
6. treat the entire token usage feature as best-effort and non-blocking.

This gives the correct behavior under:

- success;
- non-zero exit;
- invalid outputs;
- retry/rework;
- cancellation;
- unknown parser formats;
- parser bugs.

It also keeps the layering clean:

- domain: `TokenUsage`
- application orchestration: `TokenUsageCaptureService`
- application transaction boundary: `TokenUsageTxService`
- agent-specific parsing: `AgentTokenUsageParser` implementations
- runtime entry point: `AiNodeExecutionService`
