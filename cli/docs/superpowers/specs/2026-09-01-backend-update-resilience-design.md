# Backend Update Resilience Design

## Goal

Keep `hgsdlc run` usable with a trusted local backend JAR when the distribution metadata cannot be checked, and prevent `hgsdlc update` from downgrading the CLI.

## Scope

Changes are limited to the npm CLI and its shell tests. `server.py` and its request-header behavior are explicitly out of scope and must not be modified. The previously reported server-side `Host`/`X-Forwarded-Host` risk therefore remains accepted.

## Backend JAR Resolution

Low-level metadata and checksum functions in `backend-jar.js` will throw `Error` objects instead of calling `die()` and terminating the process. For `run --version latest`, the resolver first locates a locally trusted JAR, then checks remote metadata. Any HTTP, transport, or parsing failure produces a warning and selects that local JAR. If no trusted local JAR exists, the same failure remains fatal.

A manually copied JAR without a checksum sidecar remains eligible only after its manifest and server-published SHA-256 are verified. An explicit `--version` continues to require the requested version and valid checksum; it does not silently fall back to another version.

## CLI Update Ordering

`hgsdlc update` compares the installed package version with the manifest version before installation. Equal versions report that the CLI is current. A remote version older than the installed version is rejected with an informational message and no filesystem changes. Only a newer version is installed.

## Tests

Regression coverage will include unavailable metadata, HTTP 404, metadata without `release/latest`, trusted-local fallback, first-install failure, and CLI downgrade prevention. Existing server-page assertions will be updated from the obsolete `npm install -g` command to the current `npm exec` command without changing `server.py`.
