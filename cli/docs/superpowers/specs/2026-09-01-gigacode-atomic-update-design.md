# Gigacode Atomic Update Design

## Goal

Make managed Gigacode installation transactional and stop deleting executable files based on content heuristics.

## Staging and Validation

The archive is downloaded and checked against its SHA-256 before the live installation is touched. It is extracted into a unique staging directory under `~/.gigacode`. Launcher files are generated inside staging, `cli.js` must exist, and `node cli.js --version` must exit successfully before activation.

Internal installation failures will be represented as thrown errors rather than immediate `process.exit()` calls so cleanup and rollback always execute.

## Atomic Activation

If `~/.gigacode/bin` exists, it is renamed to a unique backup. The validated staging directory is then renamed to `bin`, and `.install-dir` is written atomically. If activation or marker creation fails, the incomplete new directory is removed and the backup is restored. The backup is deleted only after activation succeeds.

Shell or Windows `PATH` configuration runs after successful activation. A failed download, extraction, validation, or activation leaves both the working installation and profile unchanged.

## Legacy Shim Handling

`setup` will no longer scan `PATH` and delete files whose text happens to mention `hgsdlc` and `gigacode-proxy.js`. When such a legacy shim is detected outside the managed install directory, the CLI prints its path and a manual-removal instruction but does not modify it. Files owned by other tools are therefore preserved.

## Tests

Tests will verify rollback for invalid gzip data, a missing `cli.js`, a failing `--version`, and activation failure; successful replacement; cleanup of staging and backup directories; delayed `PATH` changes; and preservation of a user-owned executable resembling the historical shim. `server.py` remains unchanged.
