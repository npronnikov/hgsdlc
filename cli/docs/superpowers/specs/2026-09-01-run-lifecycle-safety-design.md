# Run Lifecycle Safety Design

## Goal

Ensure concurrent `hgsdlc run` invocations cannot start multiple backends, `stop` never kills an unverified process, and readiness belongs to the spawned application.

## Run Lock

`run` will atomically create `~/.hgsdlc/hgsdlc.run.lock` before resolving or launching a JAR. The lock records the CLI PID. If the owner is alive, a second invocation exits with a clear “start already in progress” error. If the owner is dead, the stale lock is removed and acquisition is retried atomically. The owner releases the lock in `finally` after successful startup or cleanup.

The backend PID record is written with mode `0600` immediately after spawn with state `starting`, then atomically replaced with state `running` after readiness succeeds. Failed startup stops the child and removes its PID record.

## Process Ownership

Linux retains the `HGSDLC_RUN_ID` check through `/proc/<pid>/environ`. macOS verifies the command line, canonical JAR path, and process creation time obtained from `ps`. Windows verifies the same identity fields using PowerShell/CIM. The captured creation identity is stored in the PID record to prevent PID-reuse mistakes.

If an operating system query fails or any identity field differs, `logs` and `stop` refuse to treat the process as managed. No non-Linux platform may accept a live PID solely because a `runId` exists.

## Readiness

The actuator probe must return HTTP 200 with a bounded JSON body whose top-level `status` is exactly `UP`. A generic HTTP 200 response is ignored. The child PID is checked again immediately before readiness succeeds.

## Tests

Tests will cover simultaneous runs, stale lock recovery, failed-start cleanup, valid and forged process identities on supported platforms, PID reuse, a generic HTTP 200 service, and a valid actuator response. `server.py` remains unchanged.
