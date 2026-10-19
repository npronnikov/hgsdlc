# Tasks

## 1. Backend discussion contract

- [x] 1.1 Implement independent discussion authorization and verdict-only slot claiming; verify policy/query/comment/reviewer tests including post-verdict discussion and competing verdicts.
- [x] 1.2 Persist flat immutable replies with additive REST API, idempotency, finalization guards and purge cascade; verify service/controller/persistence tests.
- [x] 1.3 Include attributed roots and replies in Rework separately from assignee instruction; verify deterministic instruction and finalization tests and document API behavior.

## 2. Discussion interface

- [x] 2.1 Add reply types/API/hook with per-thread drafts, retry preservation and permissions independent of own verdict; verify focused hook/UI tests.
- [x] 2.2 Add compact review summary, detail history drawer, explicit immutable-verdict confirmation, resizable/collapsible discussion and file panels, exact-context navigation and narrow/compact layout; verify component tests and ru/en documentation.

## 3. Integration verification

- [x] 3.1 Verify desktop/narrow and compact/fullscreen browser scenarios with long history, navigation and replies; attach screenshot evidence.
- [x] 3.2 Run backend suite, frontend suite/typecheck/build, OpenSpec validation and final review; resolve findings before marking complete.
