# Run panel collapse implementation plan

**Goal:** Implement approved concept 1 in the run console.
**Architecture:** Keep console permanent. Collapse the other panels into named edge buttons while retaining their mounted content and existing storage and fullscreen mechanisms. Scope styles to the run console; flow debug keeps its existing controls.
**Tech stack:** React, TypeScript, Ant Design, Vitest, Playwright.
**Spec:** Approved concept 1: 30px side and bottom rails, centered labels, directional collapse arrows, no Panels dropdown, fullscreen available only in expanded panels.

## Tasks

- [x] Add regression coverage for persistent console with legacy hidden graph settings, collapse/restore of each panel, retained Info state and fullscreen control visibility.
- [x] Make CenterCardShell hiding optional. Implement accessible edge restore buttons, preserved panel content, keyboard focus transfer, translated labels and scoped responsive styles.
- [x] Run frontend tests, typecheck, lint and build. Check browser layout at desktop and mobile widths and fullscreen behavior. Review the final diff.

## Review focus

- Legacy hidden graph settings must never hide the console.
- Collapsed content must leave keyboard navigation and the accessibility tree.
- Collapse/restore must retain Info state, selection, scroll and configured height.
- Browser fullscreen must restore correctly and cannot leave a hidden fullscreen panel.
- At the narrow-layout breakpoint, restore buttons must remain reachable without horizontal overflow.

## Execution

User requested implementation of the agreed concept; execute directly on feature/run-panel-collapse. The user subsequently requested committing and publishing feature/run-panel-collapse.

## Validation so far

- Focused Vitest suite: 44 passed, including the new collapse/state and legacy preference regressions.
- Frontend and E2E typechecks: passed.
- ESLint: no errors, 21 existing warnings outside the changed components. Changed components also lint cleanly.
- Frontend production build: passed through the isolated E2E launcher.
- `e2e/scripts/run-local.sh -- tests/run-panel-collapse.spec.ts`: 1 passed, 0 failed on Chromium with disposable H2. Validated rail dimensions and centering at 1440/1101/1100/390px, restored console from legacy preferences, fullscreen entry/exit, retained Info DOM, and persisted layout after reload. No visual captures.
- Independent diff review: no confirmed findings. Preserved the existing fullscreen instruction-editor sizing rule after moving the fullscreen ref.

## Initial full-suite interruption

The initial unrestricted Vitest run overlapped a production build and encountered timeouts/DOM failures across unrelated suites. It was stopped, its orphaned workers terminated, and the full suite restarted with two workers to resolve the resource-contention uncertainty. The initial run is not counted as green. Observed failed tests:

- CodeChangesWorkbench.viewToggle.test > переключатель видов > выбор листа в дереве открывает тот же diff, что выбор в списке 10133ms
- offers draft publication inside Actions only for a completed selected run 9965ms
- commit settings authorship > shows the persisted platform mode after saving and remounting settings 8912ms
- commit settings authorship > keeps authorship mode when templates are reset 12382ms
- HumanGatePanel.actions.test > HumanGatePanel — rework keep-vs-discard / session_policy (characterization) > keeps gate select portals inside the retained permission boundary and preserves the instruction on restore 11186ms
- HumanGatePanel.actions.test > HumanGatePanel — rework keep-vs-discard / session_policy (characterization) > Discard: clearing Keep changes sends keep_changes: false and session_policy: new_session 12608ms
- BenchmarkWizardPage localization > saves benchmark configuration without creating a run 5076ms
- BenchmarkWizardPage localization > shows read-only base columns and editable additions with matching E2E examples 6607ms
- McpServersSection > adds arguments, environment, and custom fields without placeholders 6138ms
- McpServersSection > renders selected coding agent preview through the backend renderer 5964ms
- ProjectRulesSection > shows only the coding agent name in the selected template chip in ru 15074ms
- launch profile application with the real form state > blocks launch, shortcuts and saving until the profile is applied 7082ms
- AnalyticsPage > shows separate error categories and shares of all runs 6348ms
- GatePanel.comments.test > keeps an uncertain reply visible and replays it exactly after the gate closes 13406ms

## Final verification

- `npm test -- --maxWorkers=2 --minWorkers=1`: 149 test files passed, 1 skipped; 2606 tests passed, 4 skipped, 0 failures (316.49s). This includes all previously failing test files from the interrupted unrestricted run. The initial resource-contention failures were not reproduced with bounded concurrency.
- Final frontend TypeScript check passed after JSX formatting cleanup.
- `npm run typecheck` from e2e passed.
- Isolated E2E command exited 0: 1 passed, 0 failed. Production build succeeded in 2m 7s, with the existing large-chunk advisory.
- `git diff --check` passed.
- Delivery branch: `feature/run-panel-collapse`; commit and push requested after implementation and review.
