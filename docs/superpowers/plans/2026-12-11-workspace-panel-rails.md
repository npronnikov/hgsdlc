# Workspace panel rails implementation plan

**Goal:** Extend approved Run console concept 1 to Flow view/edit/create (`/flows/:flowId`, `/flows/create`, `/flow-editor`) and Flow Debug (`/flow-debug`).
**Architecture:** Promote RunCollapsiblePanel to the runtime library as CollapsiblePanel; preserve mounted content, keyboard focus, 30px labeled rails and existing Run test IDs. Editor and debugger keep independent visibility state; central workspace cannot collapse. Remove both Views menus. Problems retains its count and existing Show errors navigation.
**Tech stack:** React, TypeScript, Ant Design, Vitest, Playwright.
**Spec:** User-approved four-route inventory in this chat; original Run console concept and implementation.

## Constraints and review focus

- Work only in feature/run-panel-collapse, existing worktree at /home/ivano/.codex/worktrees/mcp-diagnostics/hgsdlc.
- Preserve editor drafts, selection, validation links and unsaved-change protection.
- Restore hidden debugger graph from legacy preferences; never remount Drafts/Code/Gate on collapse of a neighboring panel.
- Bottom Problems rail shows error count, even when zero. Do not fullscreen a collapsed panel.
- Editor stacks at 1180px, debugger/Run at 1100px: restore rails must stay 30px, with horizontal labels in stacked layouts.

## Tasks

- [x] Add failing tests for the shared retained-content/focus contract and editor/debugger restore controls, permanent workspace and absent Views menus.
- [x] Share the existing component and styles, retaining Run behavior and test IDs.
- [x] Update editor side and Problems panels and debugger side/Info panels. Preserve fullscreen for expanded Info and central workspace only.
- [x] Run focused tests, typechecks, lint, full frontend tests with bounded workers, production build and isolated H2 E2E for all four routes plus Run regression.
- [x] Independently review final changes, fix confirmed issues and record validation results.

User explicitly approved the four routes and requested execution on this branch. Execute inline; no further design approval is needed.

## Initial feature validation (before accessibility follow-up)

- RED: the editor/debugger UI suites failed with five expected assertions for missing direct restore controls and still-present Views menus (115 tests passed).
- GREEN focused: 164 tests passed across Flow editor, debugger and Run console suites.
- Frontend and E2E TypeScript checks passed. ESLint passed with 0 errors and the existing 21 warnings outside changed components.
- `e2e/scripts/run-local.sh --instance 2 -- tests/flow-panel-collapse.spec.ts tests/run-panel-collapse.spec.ts`: Chromium 5 passed, 0 failed on a disposable H2 backend. Covered all four routes, Run regression, editor 1180/1181 and debugger 1100/1101 breakpoints plus 390/1440px, centered 30px rails, keyboard focus, draft retention and Info fullscreen geometry. No screenshots/video/trace captured.
- Production build succeeded in 59.38s; existing large-chunk advisory only.
- Independent source review found no confirmed actionable defects.
- Full frontend suite: `npm test -- --maxWorkers=2 --minWorkers=1` — 149 files passed, 1 skipped; 2608 tests passed, 4 skipped, 0 failures (257.26s).

## Delivery state

All four approved routes are covered by implementation and browser tests. `git diff --check` passes. The user requested committing and publishing this extension on feature/run-panel-collapse after review and the accessibility fix.

## Accessibility review follow-up

- Confirmed review finding: replacing editor sidebars with the shared div wrapper removed both complementary landmarks on /flows/:flowId, /flows/create and /flow-editor.
- Added `as?: 'div' | 'aside'` to CollapsiblePanel, preserving its default div for Run/debugger. Editor sidebars opt into aside and receive translated accessible names from their panel labels.
- Regression test failed before the fix with no accessible complementary elements. After the fix, the focused editor/debugger/Run suites passed 165 tests. The test verifies both named landmarks and their retention through collapse/restore.
- Expanded all three editor-route E2E cases to assert both named complementary landmarks, including collapsed panels.
- Frontend and E2E typechecks passed; ESLint has 0 errors and the existing 21 warnings. Final revalidation is recorded below.

### Accessibility fix verification

- Isolated H2 E2E: `e2e/scripts/run-local.sh --instance 3 -- tests/flow-panel-collapse.spec.ts tests/run-panel-collapse.spec.ts` — 5 passed, 0 failed on Chromium (16.4s). All three editor routes expose two named complementary landmarks before and after collapse. Run/debugger and retained state remain covered.
- Frontend build passed in 59.87s; frontend/E2E typechecks and ESLint passed (21 pre-existing warnings, no errors).
- Full suite: 148 files passed, 1 failed, 1 skipped; 2608 tests passed, 1 failed, 4 skipped (248.31s).
- The full-suite failure is in unchanged `BenchmarkCasePage workbench > shows an evidence failure and retries preparation using the shared action (legacy=false)`: expected a tabpanel named Сравнение, observed an existing tabpanel with no accessible name yet. `rc-tabs/lib/Tabs.js` assigns its accessibility IDs asynchronously in an effect, while the test waits only for the page heading before its synchronous tabpanel assertion. This indicates a test synchronization race rather than an editor-sidebar regression.
- The unchanged BenchmarkCasePage file passed all 13 tests when run alone (`npm test -- src/domains/benchmark/ui/BenchmarkCasePage.test.tsx --maxWorkers=1 --minWorkers=1`, 8.21s). This does not erase the full-suite failure. No Benchmark code/tests were modified.
- `git diff --check` passes. Delivery branch: feature/run-panel-collapse; commit and push requested by the user.
