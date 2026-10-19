# Tasks

## 1. Backend author projection

- [x] 1.1 Add batch lookup by author ids to the auth repository port and persistence adapter, then add the discussion result assembler/projections; verify unit coverage for distinct/repeated authors, equal display names, missing users, null/blank names, disabled users and no lookup for empty discussions.
- [x] 1.2 Wire projected root/reply results through ExecutionGateReviewUseCase, GateReviewQueryService, controller and mapper after authorized service reads or receipt completion; extend GateReviewControllerTest to verify CODE/GENERAL creation, direct reply creation, nested GET replies and current names after admin rename with an existing session. Verify saved usernames, ids, role snapshots and message content are retained.
- [x] 1.3 Add integration regressions for rename between acceptance and exact root/reply replay, replay of pre-change receipts, denied reads/replays after access revocation and closed history without a workspace; verify receipts and message rows stay unchanged and each retry retains one saved message.
- [x] 1.4 Update docs/gate-discussions-api.md with author_display_name on roots/replies, fallback and the derived-field exception to original acknowledgment replay; verify documented responses against controller assertions and run the focused backend tests for the changed services/controller and repository adapter.

## 2. Discussion headers and refresh

- [x] 2.1 Extend root/reply types and fixtures with optional author_display_name and update GateReviewComments headers to prefer nonblank names; verify GateReviewComments.test.tsx covers code/general roots, replies, legacy fallback, Cyrillic and plain-text rendering with logins distinct from display names.
- [x] 2.2 Reconcile fresh server root/reply metadata with acknowledged local messages in useGateReviewComments and its accepted cache; verify hook tests cover rename after local creation, repeated polling, duplicate-free ordering, locally accepted roots/replies absent from a fetch, preserved drafts and gate/request guards.
- [x] 2.3 Update ru/en human-gate product documentation to describe current profile names in discussion history; verify the docs match the chosen rename/fallback behavior and run focused discussion component/hook tests plus npm run typecheck.

## 3. Integration verification

- [x] 3.1 Extend e2e/ui-tests/gate-role-review.spec.ts with distinct author logins/display names and rename refresh/reopen coverage for roots and replies; verify desktop and narrow standalone/compact discussions and attach screenshots showing display names.
- [x] 3.2 Run the full backend suite with ./gradlew test, frontend npm test, npm run typecheck and npm run build, and openspec validate show-review-comment-display-names --strict; record results and confirm no regression in discussion retries, closed-history reading or code-context navigation.

## 4. Role status header completion

- [x] 4.1 Project current initiator/reviewer profile names in review reads and start/decision responses after authorization/receipt replay, preserving immutable receipt data; verify batch lookup, blank/missing/disabled profiles, rename with existing sessions, closed history and stable ids/statuses.
- [x] 4.2 Use the derived names in role tags, accessible labels and tooltips with legacy username fallback and unnamed unclaimed slots; cover refreshed/closed state and browser desktop/narrow views with screenshots. Update API/product docs.
- [x] 4.3 Run backend/frontend suites, typecheck/build and strict OpenSpec validation; record verification results.
