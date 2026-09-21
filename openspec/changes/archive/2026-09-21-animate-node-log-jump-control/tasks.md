# Tasks

## 1. Control lifecycle and tooltip

- [x] 1.1 Retain the jump control across `showJump` changes in `NodeLogViewer.tsx`, with immediate pointer/keyboard exclusion on hide and appropriate editor focus restoration; verify component tests cover hidden-state activation, Tab eligibility, and unchanged click-to-end behavior.
- [x] 1.2 Add the cancellable two-second hover delay and scoped tooltip entrance motion; verify fake-timer component tests cover the delay boundary, leave/re-enter, activation, hide/show, run/node/source changes, unmount, and stale callbacks, plus tooltip hover and Escape dismissal behavior.

## 2. Presentation

- [x] 2.1 Add reversible 160ms opacity/6px translate transitions and 120ms face background/border transitions in scoped styles, retaining current geometry and theme tokens; verify real-browser entry/exit and rapid reversals, 32px face/40px target, 16px resting offsets, unchanged editor height, and readable hover/active/focus states in both themes.
- [x] 2.2 Add scoped reduced-motion overrides for the button and tooltip; verify in the browser that visibility changes immediately while the tooltip still waits two seconds and hidden controls cannot intercept input.

## 3. Integration verification

- [x] 3.1 Extend and run `e2e/ui-tests/node-log-following.spec.ts` using `e2e/playwright.ui.config.js`, waiting for resting transforms in existing geometry assertions; verify live/completed logs and the debugger retain scroll intent, tooltip cancellation works across visibility changes, and capture screenshots of the button and tooltip in both themes.
- [x] 3.2 Run the focused `NodeLogViewer` and `NodeDetailPanel` component suites, frontend typecheck, lint, and production build; record commands, outcomes, and screenshots in this change's `verification.md`, and confirm strict OpenSpec validation passes.
