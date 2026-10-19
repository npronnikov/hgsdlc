# Verification — 2026-10-11

## Role status header completion

The initial decision author and claimed reviewers now use current profile names in role tags, accessible labels and tooltips. A separate response view keeps stored cycle/slot snapshots and command receipts unchanged. The controller regression renames both participants using the admin API with their existing sessions, verifies exact start/decision replay with fresh labels and unchanged receipt strings, and reads closed history without a workspace. Assembler tests cover one batch lookup for repeated authors, disabled users, missing/blank profiles and empty/unclaimed state. Independent review found no important or critical issues.

Final verification after the header changes:

- `cd backend && ./gradlew test` — 2475 tests, 0 failures/errors, 6 skipped.
- `cd frontend && npm test -- --maxWorkers=2 --minWorkers=2` — 1783 passed, 4 skipped.
- `cd frontend && npm run typecheck` — passed.
- `cd frontend && npm run build` — passed (31.33s; large-chunk warning).
- `cd e2e && LD_LIBRARY_PATH=/tmp/hgsdlc-browser-libs/usr/lib/x86_64-linux-gnu PLAYWRIGHT_BROWSERS_PATH=/tmp/hgsdlc-playwright npx playwright test --config playwright.role-review.config.js --grep 'discussion author display names'` — all 4 desktop/narrow standalone/compact scenarios passed, extended to check role tags, a focused status tooltip, profile rename through polling, and closed-history reopening. Screenshots below were refreshed with the role header names.
- Strict OpenSpec validation and `git diff --check` — passed.

## Earlier discussion verification

- Backend: `cd backend && ./gradlew test` — 2471 tests, 0 failures/errors, 6 skipped.
- Frontend: `cd frontend && npm test -- --maxWorkers=2 --minWorkers=2` — 1776 passed, 4 skipped (186 test files passed, 1 skipped). The unrestricted run overlapped the backend/build/browser checks and had timeouts/DOM cleanup errors; the complete rerun with two workers passed.
- `cd frontend && npm run typecheck` — passed.
- `cd frontend && npm run build` — passed; existing large-chunk warning remains.
- `openspec validate show-review-comment-display-names --strict` — passed.
- `git diff --check` — passed.
- Browser: `cd e2e && LD_LIBRARY_PATH=/tmp/hgsdlc-browser-libs/usr/lib/x86_64-linux-gnu PLAYWRIGHT_BROWSERS_PATH=/tmp/hgsdlc-playwright npx playwright test --config playwright.role-review.config.js --grep 'discussion'` — 14 passed. Includes the four name scenarios plus existing code-context navigation, uncertain reply retries, draft preservation, responsive panel reopening and general discussion creation/replies.

Focused regressions cover current profile names after admin rename with an existing session, old receipt replay, access revocation, closed history, missing/blank/disabled profiles, unchanged stored message/receipt data, and plain-text Cyrillic rendering. All 53 discussion component/hook tests passed after the final change.

Independent code review identified two races in pending acknowledgments: stale captured reply state and an older POST response arriving after a fresh GET. Deferred-response regression tests reproduced both, and passed after preserving fresh fetched attribution and merging replies against current state.

The browser name scenarios passed at 1440px and 390px in standalone and compact fullscreen views. They verify CODE/GENERAL roots, replies, rename through polling, and renamed authors after reopening closed history. Browser API fixtures model mutable profile names; actual admin API rename and authorization are exercised by backend integration tests.

Screenshots:

- [Desktop standalone](1440-standalone-display-names.png)
- [Desktop compact fullscreen](1440-compact-fullscreen-display-names.png)
- [Narrow standalone](390-standalone-display-names.png)
- [Narrow compact fullscreen](390-compact-fullscreen-display-names.png)
