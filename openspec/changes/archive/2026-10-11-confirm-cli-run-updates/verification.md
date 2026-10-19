# Verification

Date: 2026-09-24

## Implemented behavior

- Default/latest run checks remote metadata, falls back to verified local cache on check failures, and reports a readable error when no usable local version exists.
- Interactive updates display both versions and require explicit consent. Enter declines; invalid input repeats the prompt; Ctrl+C and EOF cancel without downloading or launching.
- Non-interactive run never reads a response, retains a usable local version, and reports available updates. Initial installation still downloads automatically.
- Explicit versions remain exact, including offline cached execution and errors instead of substitution when the requested version cannot be downloaded.
- Download/checksum/structure failures do not launch an unverified artifact or destroy the prior verified cache.
- Help and installation documentation describe the behavior and Jenkins deployment with an explicit version.

## Executed checks

All commands ran from the repository root with Node.js 24.19.0 in PATH. The npm CLI smoke suite also required the installed Temurin 21.0.12 in PATH.

- `node --test cli/tests/backend_jar_test.js cli/tests/update_prompt_test.js`: 51 passed, 0 failed.
- `python3 cli/tests/run_version_selection_test.py`: 9 passed. Real Linux PTY, local HTTP distribution fixtures and fake Java health server; covers yes/no/Enter, Ctrl+C/EOF, first install with and without TTY, redirected stdout, open non-interactive stdin, offline cache, and missing/corrupt cache.
- `node cli/tests/commands_profiles_test.js`: passed.
- `bash cli/tests/hgsdlc_npm_cli_test.sh`: passed; installation, setup, checksum rejection, application health/logs/stop and CLI update smoke checks.
- `bash cli/tests/hgsdlc_server_test.sh`: passed.
- `openspec validate confirm-cli-run-updates --strict`: passed.
- `git diff --check`: passed.

## Regression test maintenance

The distribution-server test initially failed on unchanged HEAD as well: its landing-page assertions still expected the former global npm installation command and setup text. Assertions now match the existing `npm exec ... -- hgsdlc install` command and automatic doctor text; production landing-page code was not changed.

The npm CLI smoke suite initially lacked Java on PATH; adding the already installed JDK resolved that environment prerequisite.

## Limits

PTY integration was exercised on Linux. Windows-specific existing smoke checks passed, but a native Windows interactive terminal was not exercised. No backend/frontend production code or dependencies changed. No commit, release, or deployment was performed.
