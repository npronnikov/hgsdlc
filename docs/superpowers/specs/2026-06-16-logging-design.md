# Backend Logging Design

Date: 2026-06-16
Scope: backend application logs, runtime operation logs, and log storage layout under `workspaceRoot`

## Goal

The first iteration should solve two concrete problems:

1. Add a reliable system log for the backend application itself.
2. Move all run-specific runtime logs into the directory of the corresponding run.

This iteration does not redesign existing node execution log parsing and display. That part already works and remains in place.

## Target Log Structure

### Application Logs

Path:

```text
workspaceRoot/logs/
```

Purpose:

- stores backend process logs
- stores rolling log history for the application

Contents:

- `app.log`
- rolling files such as `app.2026-06-16.0.log`

### Run Runtime Operation Logs

Path:

```text
workspaceRoot/<runId>/.hgsdlc/logs/
```

Purpose:

- stores service-level runtime operation logs for a specific run
- stores output of orchestration subprocesses started by the backend

Contents may include:

- `checkout.stdout.log`
- `checkout.stderr.log`
- `work-branch.stdout.log`
- `work-branch.stderr.log`
- `git-head.stdout.log`
- `git-head.stderr.log`
- other runtime or git operation logs created by orchestration services

### Node Execution Logs

Path:

```text
workspaceRoot/<runId>/.hgsdlc/nodes/<nodeId>/attempt-<N>/
```

Purpose:

- stores stdout and stderr of a specific node execution attempt

Contents may include:

- `agent.stdout.log`
- `agent.stderr.log`
- `command.stdout.log`
- `command.stderr.log`
- related artifacts such as `prompt.md`

This layout already exists conceptually and should remain unchanged for node-level logs.

## Ownership Rules

### `app.log`

Written only by the backend application through the regular Java logger.

### `.hgsdlc/logs/`

Written by backend orchestration code when it starts service subprocesses such as git or runtime helper commands. These files are not written by the main Java logger.

### `.hgsdlc/nodes/...`

Written by child processes of node executions via redirected stdout and stderr.

## Invariants

- No run-specific logs may be created directly under `workspaceRoot`.
- All paths emitted in audit payloads, runtime diagnostic payloads, and error messages must point to the new log locations inside the run directory.
- Application logs and run logs must stay separated by scope:
  - application-wide logs under `workspaceRoot/logs/`
  - run-specific orchestration logs under `workspaceRoot/<runId>/.hgsdlc/logs/`
  - node execution process logs under `workspaceRoot/<runId>/.hgsdlc/nodes/...`

## `app.log` Policy

### Logging Backend

Use rolling file logging for backend application logs.

The logging backend should:

- write to `workspaceRoot/logs/app.log`
- rotate log files automatically
- preserve readable text format
- remain compatible with future structured logging improvements

### Severity Rules

#### `INFO`

Use for application lifecycle and important top-level state transitions.

Examples:

- application startup
- application shutdown
- run started
- publish completed
- active run recovery started or completed

#### `WARN`

Use for expected but undesirable situations where the application continues to function.

Examples:

- login failure
- scheduler lock conflict
- failed optional file read
- non-fatal parse failure
- fallback behavior

#### `ERROR`

Use for all cases that produce real failures or internal backend instability.

Must include stack trace for:

- unhandled HTTP exceptions that end as 5xx
- async task failures
- scheduled job failures
- orchestration failures at the application level
- unexpected runtime exceptions

## Log Message Style

Keep the log text-readable, but normalize messages to a consistent pattern:

```text
event_name key=value key=value
```

Examples:

```text
INFO run_started run_id=c7b10025... flow=project-autonomy actor=admin
WARN login_failed username=admin reason=password_mismatch
ERROR request_failed request_id=8f1d... method=POST path=/api/runs status=500 error_code=INTERNAL_ERROR
ERROR async_run_step_failed run_id=c7b10025... operation=process_run_step
ERROR checkout_failed run_id=b6603608... stderr_log=/workspaceRoot/b660.../.hgsdlc/logs/checkout.stderr.log
```

Context keys should be included where relevant:

- `run_id`
- `node_id`
- `node_execution_id`
- `gate_id`
- `schedule_id`
- `request_id`
- `path`

Do not copy full node stdout or stderr streams into `app.log`. Use compact summaries and log paths instead.

## Required Backend Changes

### File Logging

- add explicit file logging configuration for backend logs
- enable rolling files under `workspaceRoot/logs/`

### Unhandled Exception Logging

Add `log.error(..., ex)` before returning generic 500 responses from global exception handlers.

Important current hotspots include:

- `GlobalExceptionHandler`
- `InboundWebhookReceiverController`

### Async and Scheduled Error Logging

Ensure all async entry points and scheduled jobs log failures with:

- operation name
- relevant entity identifier such as `run_id` or `schedule_id`
- stack trace

### Runtime Log Relocation

Move runtime operation log paths from `workspaceRoot` root level into:

```text
workspaceRoot/<runId>/.hgsdlc/logs/
```

This includes current files such as:

- `<runId>.checkout.stdout.log`
- `<runId>.checkout.stderr.log`
- `<runId>.work-branch.stdout.log`
- `<runId>.work-branch.stderr.log`

These should become:

- `checkout.stdout.log`
- `checkout.stderr.log`
- `work-branch.stdout.log`
- `work-branch.stderr.log`

under the run-specific `.hgsdlc/logs/` directory.

### Payload and Error Path Updates

Update all runtime payloads and diagnostic messages so that logged file paths refer to the new in-run locations.

## Viewer Scope for First Iteration

Add an application log viewer for:

```text
workspaceRoot/logs/app.log
```

The existing node execution log viewer remains unchanged.

## Acceptance Criteria

- backend writes application logs to `workspaceRoot/logs/app.log`
- application logs rotate automatically
- unhandled backend errors are visible in `app.log` with stack traces
- no run-specific runtime log files appear directly under `workspaceRoot`
- checkout, work-branch, git-head, and similar runtime operation logs are stored inside `workspaceRoot/<runId>/.hgsdlc/logs/`
- existing node execution logging behavior continues to work
- application log viewer can read backend logs from `workspaceRoot/logs/app.log`
