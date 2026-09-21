# Verification — 2026-09-21

## Implementation

- Added `NodeLogJumpControl`, keyed by run/node/source, with a cancellable 2000ms hover timer. Leaving, hiding, activation, identity changes and unmount invalidate pending callbacks. Escape dismisses the tooltip until a fresh hover; moving onto the open tooltip keeps it available.
- Kept the button mounted for reversible 160ms opacity/6px translation transitions. Logical hiding immediately removes pointer interaction, Tab access and activation; focused controls return focus to Monaco without changing scroll intent.
- Added 120ms background/border transitions, theme-aware colors, and reduced-motion overrides for both button and popup. Retained the 32px face, 40px target and 16px visual offsets.
- Used Ant Design's `transitionName` because the installed version supplies its own `motion` configuration. The popup animation is scoped to this control.

## Automated checks

Commands use Node 24.19.0 from `/home/ivano/.nvm/versions/node/v24.19.0/bin`.

From `frontend/`:

```sh
npm test -- --run src/domains/runtime/run-detail/ui/NodeLogJumpControl.test.tsx src/domains/runtime/run-detail/ui/NodeLogViewer.test.tsx src/domains/runtime/run-detail/ui/NodeDetailPanel
npm run typecheck
npm run lint
npm run build
```

All passed: 40 tests across three files (7 control, 31 viewer, 2 panel), typecheck, lint, and production build. Vite retains its existing warning about chunks larger than 500kB.

From `e2e/`:

```sh
npx playwright test --config playwright.ui.config.js node-log-following.spec.ts
npx playwright test --config playwright.ui.config.js node-log-following.spec.ts --grep 'cancels hidden|reduced motion'
npx playwright test --config playwright.ui.config.js node-log-following.spec.ts --grep 'cancels hidden'
```

All 14 browser scenarios were verified across these runs. The first process reported 12 passes before terminating with exit 143 without a suite summary; the remaining two scenarios passed in the separate run (exit 0). Tests use Chromium, actual Monaco and deterministic API fixtures, without a backend or production data.

The final focused run passed after adding explicit browser `transitionrun` assertions for the tooltip's opacity and transform, confirming that its entrance animates rather than merely appearing.

Coverage includes live/completed console logs and the debugger, scroll history/selection, both sources, resize, final output, both themes and keyboard activation. The animation test pauses real CSS transitions midway to assert intermediate opacity, checks both directions and rapid reversals, and confirms hidden controls do not intercept editor input. Reduced-motion coverage verifies zero active animations and retains the tooltip delay. Component tests check 1999ms versus 2000ms and cancellation across identity boundaries.

The tooltip hover/Escape test reproduced a stale dismissal flag when Escape was pressed over the popup. Tracking whether the button is currently hovered fixed it; both component and browser regressions pass.

From the repository root:

```sh
openspec validate animate-node-log-jump-control --strict
git diff --check
```

Both passed.

## Screenshots

Captured from the real application in the browser and visually inspected:

- [Light button](verification/floating-light.png)
- [Light tooltip](verification/tooltip-light.png)
- [Dark button](verification/floating-dark.png)
- [Dark tooltip](verification/tooltip-dark.png)

## Scope

The previous `fix-node-log-scroll-intent` implementation remains in the working tree. This change adds presentation behavior; its only addition to the following hook exposes editor focus without changing following decisions. No backend changes or migrations are involved. Sync the previous change's spec delta before syncing this additive delta.
