# Manual Run Purge Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make «Очистить сейчас» purge runs created through a selected past date, while automatic workspace cleanup continues to preserve run records.

**Architecture:** The settings UI owns a confirmation dialog and converts a local calendar date to the next local midnight in UTC. Its hook sends that cutoff to the existing run purge API and reports `candidate_run_count`. The obsolete manual workspace cleanup route and its frontend client are removed; scheduled and prelaunch cleanup still call the workspace service directly.

**Tech Stack:** React, TypeScript, Ant Design, dayjs, Vitest; Java 21, Spring Boot, JUnit 5.

---

## File map

- `frontend/src/domains/platform/settings/ui/ServerStateSection.tsx`: dialog, date selection, irreversible warning.
- `frontend/src/domains/platform/settings/hooks/useWorkspaceCleanup.ts`: purge request state and toast handling; retained automatic cleanup status/settings.
- `frontend/src/domains/platform/settings/api/settingsApi.ts`, `api/index.ts`, `model/types.ts`, `model/index.ts`: typed purge API and removal of old manual cleanup API.
- `frontend/src/shared/i18n/locales/{ru,en}.json`: section explanation, dialog copy, result/error copy.
- `frontend/src/domains/platform/settings/ui/ServerStateSection.test.tsx`: user behavior and API contract tests.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/{RuntimeController,RuntimeRestMapper}.java`, `application/execution/{port/in/ExecutionCommandUseCase,service/RuntimeCommandService}.java`: remove the old manual route and unused forwarding method.
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`, `adapters/rest/runtime/RuntimeRestMapperTest.java`: remove old route contract assertions, retain purge and status coverage.
- `backend/src/main/resources/assistant/skills/settings.md`, `docs/product/product-ru/capabilities/observability/platform-state.md`, English counterpart and `docs/onboarding/developer-onboarding.md`: document split between manual purge and automatic workspace cleanup.

### Task 1: Frontend purge API and result handling

- [ ] **Step 1: Write a failing UI test** in `ServerStateSection.test.tsx`: clicking «Clean up now» opens a dialog; choosing yesterday and confirming posts `{delete_before: <next local midnight ISO>, dry_run: false}` to `/runs/purge`; a successful `{candidate_run_count: 2, workspace_directory_count: 2}` displays “Deleted 2 runs”. Assert that `/runtime/workspace-cleanup/run` is never requested.
- [ ] **Step 2: Run** `cd frontend && npm test -- --run src/domains/platform/settings/ui/ServerStateSection.test.tsx`. Expect a failure because the button currently posts to the workspace cleanup route without a dialog.
- [ ] **Step 3: Implement** `purgeRunsBefore(deleteBefore: string): Promise<RunPurgeResult>` in `settingsApi.ts` using `apiRequest('/runs/purge', {method:'POST', body: JSON.stringify({delete_before: deleteBefore, dry_run:false})})`. Define `RunPurgeResult` with `candidate_run_count` and `workspace_directory_count`; export it from model and API indices. Replace the hook's `runWorkspaceCleanup()` call with `purgeRunsBefore(deleteBefore)`, show `candidate_run_count` in the success toast, report errors via `message.errorFrom`, and return `boolean` so the dialog stays open on failure. Add a basic controlled `Modal` and `DatePicker` to `ServerStateSection.tsx`; compute the cutoff with `selectedDate.add(1, 'day').startOf('day').toISOString()` and add the success/result locale strings.
- [ ] **Step 4: Run the focused test and typecheck**: `cd frontend && npm test -- --run src/domains/platform/settings/ui/ServerStateSection.test.tsx && npm run typecheck`. Expect both to pass.

### Task 2: Date dialog and explanatory copy

- [ ] **Step 1: Add focused UI tests** to `ServerStateSection.test.tsx`: cancel sends no POST; no date prevents confirmation; `disabledDate` rejects today and future but accepts yesterday; warning mentions DB records, checkout directories and `.hgsdlc`; failed POST shows `message.errorFrom` and retains the dialog.
- [ ] **Step 2: Run the focused test** with the command from Task 1. Expect failures for absent dialog and date rules.
- [ ] **Step 3: Complete the dialog behavior** in `ServerStateSection.tsx`. Keep the button label. Set `disabledDate={(date) => date.isAfter(dayjs().subtract(1, 'day'), 'day')}`; disable OK until a date is selected; keep the modal open on failure and lock repeated confirmation while running. Update Russian and English section descriptions and warning/error strings without overwriting unrelated working-tree locale edits.
- [ ] **Step 4: Run** `cd frontend && npm test -- --run src/domains/platform/settings/ui/ServerStateSection.test.tsx && npm run typecheck`. Expect pass.

### Task 3: Remove obsolete manual workspace cleanup route

- [ ] **Step 1: Change `RuntimeControllerTest`** so the old `POST /api/runtime/workspace-cleanup/run` returns 404 while `GET /api/runtime/workspace-cleanup` and `POST /api/runs/purge` retain their existing tests.
- [ ] **Step 2: Run** `cd backend && ./gradlew test --tests 'ru.hgd.sdlc.runtime.RuntimeControllerTest'`. Expect the new 404 assertion to fail while the route exists.
- [ ] **Step 3: Remove** the `runWorkspaceCleanup` controller method and `WorkspaceCleanupRunResponse`; `toWorkspaceCleanupRunResponse` from `RuntimeRestMapper`; the `cleanupWorkspaces` method from `ExecutionCommandUseCase` and `RuntimeCommandService`; and the obsolete mapper test. Keep `RunWorkspaceCleanupService`, its scheduled job, prelaunch call, status GET route, and their tests.
- [ ] **Step 4: Run** `cd backend && ./gradlew test --tests 'ru.hgd.sdlc.runtime.RuntimeControllerTest' --tests 'ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapperTest' --tests 'ru.hgd.sdlc.runtime.application.service.RunWorkspaceCleanupServiceTest' --tests 'ru.hgd.sdlc.runtime.application.RunCleanupServiceTest'`. Expect pass.

### Task 4: Documentation and final verification

- [ ] **Step 1: Update docs** named in the file map: manual button purges runs through yesterday or an earlier chosen date; automatic cleanup preserves run DB records and `.hgsdlc`; old manual route is removed.
- [ ] **Step 2: Search all source and docs** with `rg -n 'runtime/workspace-cleanup/run|runWorkspaceCleanup|WorkspaceCleanupRunResult' backend/src/main backend/src/test frontend/src docs backend/src/main/resources/assistant/skills/settings.md`. Expect no references to the removed route/client except an intentional migration note, if one is added.
- [ ] **Step 3: Run** `cd frontend && npm test -- --run src/domains/platform/settings/ui/ServerStateSection.test.tsx && npm run typecheck && npm run build`; then `cd backend && ./gradlew test`. Confirm exit code 0 for each command.
- [ ] **Step 4: Inspect** `git diff --check` and `git diff --stat`, keeping unrelated pre-existing edits untouched. Commit only task files with a Conventional Commit message.
