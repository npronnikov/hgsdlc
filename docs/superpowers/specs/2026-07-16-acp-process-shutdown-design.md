# ACP Process Shutdown and Recovery Design

## Context

The backend starts ACP agents as subprocesses through `AcpProcessManager`. Each live ACP process is tracked in memory by run ID and persisted on the run record with process status, PID, start time, command, and a workspace marker file at `.hgsdlc/acp/process.json`.

Today `AcpProcessManager` already has a Spring `@PreDestroy` shutdown hook and startup recovery already scans recorded `ACTIVE` and `IDLE` ACP process PIDs. The gap is that process-tree termination is not deterministic enough: killing the parent shell can appear successful while descendant ACP agent processes remain alive.

## Requirements

1. On graceful Java backend shutdown, all tracked ACP processes must be stopped, regardless of whether they are `IDLE` or `ACTIVE`.
2. If the Java backend crashes or is killed, startup recovery must inspect the last recorded active ACP processes and ensure those OS processes are killed.
3. Process cleanup must include descendants, not just the parent process recorded by `Process.pid()`.
4. After cleanup, run records must no longer hold a live ACP PID.
5. Existing run status semantics must remain unchanged: terminal runs map to `STOPPED`; non-terminal recovered ACP processes map to `SUSPENDED`.

## Approach

Harden the existing `AcpProcessManager` lifecycle. It already owns ACP process state, stop/suspend operations, shutdown, marker files, and orphan cleanup. Keeping the logic there avoids splitting process ownership across multiple beans.

The shared termination routine will:

1. Capture the parent process handle and its current descendants before sending termination signals.
2. Close the JSON-RPC connection for tracked ACP processes.
3. Request graceful termination on descendants and parent.
4. Wait briefly for every captured handle to exit.
5. Force-kill any still-live handles.
6. Preserve thread interruption if waiting is interrupted.

The routine will be used by:

- `stop(runId, reason)` for explicit run cancellation, completion cleanup, failures, timeouts, and backend shutdown.
- `suspendIdle(runId)` for idle gate process suspension.
- `cleanupOrphan(runId, pid, startedAt, command)` for startup recovery after backend crash or kill.

## Data Flow

Graceful shutdown:

1. Spring invokes `AcpProcessManager.shutdown()` via `@PreDestroy`.
2. The manager snapshots all tracked run IDs.
3. Each run ID is passed to `stop(runId, "backend shutdown")`.
4. `stop` removes the tracked process, terminates its process tree, persists `STOPPED`, clears `acpProcessPid`, and updates the workspace marker.

Crash or kill recovery:

1. `RuntimeRecoveryInitializer` runs on backend startup.
2. `RunLifecycleService.recoverActiveRuns()` calls `cleanupRecordedAcpProcesses()`.
3. Runs with `ACTIVE` or `IDLE` ACP status and a non-null PID are passed to `AcpProcessLifecyclePort.cleanupOrphan(...)`.
4. `AcpProcessManager.cleanupOrphan(...)` terminates the recorded process tree by PID.
5. The run record is cleared of PID and marked `STOPPED` for terminal runs or `SUSPENDED` for non-terminal runs.

## Error Handling

Process termination should be best-effort but forceful. Missing PIDs are treated as already gone and still clear recorded state. If graceful termination fails within the wait window, the manager force-kills the parent and descendants. If interrupted, it restores the interrupt flag and force-kills live handles before returning.

Marker-file updates remain best-effort because marker files live in run workspaces and should not block shutdown.

## Testing

Unit coverage will be added around `AcpProcessManager`:

1. `shutdown()` stops all tracked ACP processes, including both `IDLE` and `ACTIVE`.
2. The shared terminator force-kills descendants that remain alive after graceful destroy.
3. `cleanupOrphan(...)` uses the same process-tree termination behavior for recorded PIDs.
4. Existing recovery behavior in `RunLifecycleServiceTest` continues to verify PID clearing and `SUSPENDED`/`STOPPED` state mapping.

## Out of Scope

- Changing ACP protocol behavior or adding a new graceful ACP shutdown RPC.
- Changing run cancellation semantics.
- Adding a new process supervisor service.
- Cleaning orphan processes that were never recorded in the database.
