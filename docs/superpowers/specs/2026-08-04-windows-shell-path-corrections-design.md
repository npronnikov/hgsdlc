# Windows Shell And Logical Path Corrections Design

## Goal

Correct the uncommitted Windows shell and logical-path changes without expanding their scope or running the full test suite.

## Shell execution

Application services construct logical commands such as `bash -lc <instruction>` and do not resolve operating-system executables. The process adapter owns Git for Windows discovery, `ProcessBuilder` environment configuration, and temporary-script materialization.

Only three-element `bash -c/-lc` commands are materialized as temporary scripts. The adapter keeps the original `-c` or `-lc` mode and invokes a fixed wrapper that shifts the temporary-script argument before sourcing it. This preserves login-shell startup, `$0`, and the absence of positional arguments while avoiding arbitrary command text in the Windows process command line. Commands with additional arguments retain their original form. Temporary scripts remain best-effort cleaned up.

Git for Windows discovery checks standard installation directories, environment-derived `ProgramFiles`/`LOCALAPPDATA` locations, and Git roots inferred from `PATH`. The configured Bash executable remains the final fallback.

## Prompt paths

Workspace-relative prompt paths may be derived lexically for cross-platform path strings, but only after the relative suffix is checked for root escape. Benign `.` and internal `..` segments are normalized; a suffix that escapes the workspace is not returned as a workspace-relative path.

## Logical glob matching

Logical paths use `/` independently of the host file system. The matcher preserves the Java glob constructs previously accepted by the runtime: `*`, `**`, `?`, character classes, brace alternatives, and backslash escaping.

Filesystem scans compile a logical glob once per scan rather than once per visited file.

## Architecture

Windows shell discovery and `ProcessBuilder` manipulation move from `application.shared.util` to `adapters.plugin.shared`. Application command construction uses the logical executable name `bash`; adapters translate it to a host executable.

## Tests

Each correction follows an isolated red-green cycle. Only the single test that demonstrates the current defect is run before and after its implementation. The full backend suite is explicitly out of scope.

Quoted `#` fixture contents are retained so Windows command execution continues to exercise quote preservation.

The three-element Windows materialization branch has a direct regression test; the positional-argument test continues to prove that longer commands bypass materialization.

## Repository cleanup

The obsolete SCM hexagonal-refactor plan is deleted because it describes a different codebase state and is unrelated to these corrections. No `build.gradle.kts` cleanup is required after commit `af0c1225`, because that commit did not include the previously staged-only `testLogging` block.
