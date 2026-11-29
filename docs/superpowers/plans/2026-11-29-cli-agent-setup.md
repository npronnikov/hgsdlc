# CLI agent setup implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Install the selected coding agent through `hgsdlc setup`.
**Architecture:** Static provider catalog, terminal selection, user-scoped npm
installation and existing GigaCode distribution. Runtime settings remain untouched.
**Tech Stack:** Node.js CommonJS, built-in readline/child_process, node:test, Bash.
**Spec:** `docs/superpowers/specs/2026-11-29-cli-agent-setup-design.md`.

## Global constraints

- No removal or automatic upgrade of existing agents; no Runtime/config.env edits.
- npm installs require Node.js 22+; the base HGSDLC CLI still supports Node.js 18+.
- No real provider installation or login in regression tests.
- Work in the current checkout; preserve the user's application.yml modification.

## Review focus

- EOF and interrupts must not install a default agent.
- A broken existing executable must not be overwritten.
- Spaces in home directories and Windows command wrappers must work.
- Installing an adapter must not reinstall its already available agent.
- Partial installation failures must not report success or change other agents.

## Task 1: Selection and installation

Files: `lib/agents.js`, `lib/agent-tools.js`, `lib/main.js`, `lib/commands.js`,
`lib/output.js`, `lib/gigacode.js`, under `cli/npm/hgsdlc-cli/`.
Tests: `cli/tests/agent_setup_test.js`, `cli/tests/agent_prompt_test.js`.

- [x] Add failing subprocess tests: help and validation must avoid installation;
  explicit agent installs required packages into temporary HOME and repeats offline;
  existing agent plus missing adapter installs only the adapter; failed executable,
  npm failure and post-install check failure return errors; preserve config and peers.
- [x] Add failing stream tests for numeric/name selection, retry, blank/EOF/SIGINT,
  and non-TTY rejection without reading stdin.
- [x] Implement `setupAgent(args, embeddedBaseUrl, options)` and
  `selectAgent(options)`; use `agent-tools` for bounded command probes and PATH.
- [x] Wire setup arguments/help and diagnostics, make GigaCode setup idempotent.
- [x] Run `node --test cli/tests/*_test.js`.

## Task 2: Distribution regression and documentation

- [x] Update shell suite invocations to explicit `--agent gigacode`, replacing
  implicit update expectations with preservation assertions.
- [x] Update CLI README and installation/coding-agent guides with usage, package
  sources, manual login/Runtime steps and platform limitations.
- [x] Run both CLI Bash suites and `cli/tests/run_version_selection_test.py`.
- [x] Review changes and run `git diff --check`; record evidence below.

## Execution record

- Baseline: `node --test cli/tests/*_test.js`: 52 passed.
- User authorized implementation of the discussed flow; routine implementation
  choices follow the spec above. No additional approval or worktree requested.

- Implementation: static catalog + terminal menu; user npm prefix; native Windows
  OpenCode ZIP path; idempotent GigaCode; PATH forwarding and per-component doctor.
- Ruling: Windows OpenCode uses the vendor's standalone ZIP instead of rejecting
  installation, because official docs provide x64/arm64 downloads. Extract only
  the named executable to a fixed staging path, verify, copy exclusively, clean up.
- Ruling: print direct ACP commands for manual Runtime configuration; existing
  npx defaults do not necessarily reuse packages in a custom prefix.
- Review: independent reviewer identified ACP guidance and missing GigaCode
  launcher validation; both fixed with regressions. Follow-up review found no
  critical/important issues in the fixes or native Windows installer.
- Final verification: `node --test cli/tests/*_test.js` — 94 passed, 0 failed.
- `bash cli/tests/hgsdlc_npm_cli_test.sh` — passed after final code changes.
- `bash cli/tests/hgsdlc_server_test.sh` — passed.
- `python3 cli/tests/run_version_selection_test.py` — 9 passed.
- `git diff --check` — clean.
- Validation boundary: Linux host; Windows process/download/extraction boundaries
  use fixtures. No real provider installs, authentication or model calls tested.
- Changes remain in the working tree; no commit, merge or publication performed.
