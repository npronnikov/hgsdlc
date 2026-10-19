# Gate discussion browser evidence

Captured on 2026-10-11 with real Chromium, the production React routes and the installed Monaco editor. HTTP API responses are deterministic Playwright fixtures; these screenshots do not demonstrate a live backend mutation or a live SA session. Backend authorization, persistence and finalization require their separate backend tests.

Separately, [live-sa-toggle.json](live-sa-toggle.json) records a read-only check under the actual SA account on the user-provided gate: repeated hide/reopen and window widths 1440, 1000, 860 and 390px passed. No live comments or decisions were submitted. The running backend still returned the old root-comment contract without `replies`; restart the backend to load the new API and Liquibase migration before using live replies.

The standalone route is `/#/gate-approval?runId=run-1&gateId=gate-1`. Compact screenshots use the actual `/#/run-console?runId=run-1` Gate tab and the browser's native fullscreen control. Viewports are 1440×1000 and 390×1000. The narrow run console is scrolled to the gate before entering fullscreen.

Each fixture contains four supported reviewer roles, a long initial decision, long reviewer rationale, twelve roots and persisted replies. The tests verify bounded code height, independent discussion scrolling, desktop resize/collapse, narrow full-width discussion/file controls, file selection and real Monaco inline comment creation. They check reply draft retention through file changes/collapse/error, request-id reuse on unchanged retry, persisted replies after reload, exact-context selection versus historical snippets, and confirmation before an immutable verdict. Discussion writes leave the mocked slot unclaimed. A separate browser regression crosses the actual narrow breakpoint and checks hide/reopen stability across animation frames.

| Screenshot | View |
| --- | --- |
| [1440-standalone-discussions.png](1440-standalone-discussions.png) | Desktop discussion alongside files/code |
| [1440-standalone-code.png](1440-standalone-code.png) | Desktop code after collapsing auxiliary panels |
| [1440-compact-fullscreen-discussions.png](1440-compact-fullscreen-discussions.png) | Real run console fullscreen discussion |
| [1440-compact-fullscreen-code.png](1440-compact-fullscreen-code.png) | Real run console fullscreen code |
| [390-standalone-discussions.png](390-standalone-discussions.png) | Narrow bounded discussion overlay and visible reviewer actions |
| [390-standalone-code.png](390-standalone-code.png) | Narrow code after file navigation and closing panels |
| [390-compact-fullscreen-discussions.png](390-compact-fullscreen-discussions.png) | Narrow native fullscreen discussion |
| [390-compact-fullscreen-code.png](390-compact-fullscreen-code.png) | Narrow native fullscreen code |
| [persisted-reply-after-verdict.png](persisted-reply-after-verdict.png) | Reloaded reply and continued discussion after personal verdict |

Run from `e2e/`:

```sh
LD_LIBRARY_PATH=/tmp/hgsdlc-browser-libs/usr/lib/x86_64-linux-gnu PLAYWRIGHT_BROWSERS_PATH=/tmp/hgsdlc-playwright npx playwright test --config playwright.role-review.config.js
npm run typecheck
```

The suite includes thirteen cases: six discussion/layout/reopen cases and seven retained role-review/action-label cases. Legacy role-review screenshots go to `/tmp/hgsdlc-role-review-legacy-evidence`; action-label tests retain their existing evidence destination.

Final validation: the complete suite passed **13/13 (1.7m)** after the fixture correction and Monaco stacking isolation, including viewport bounds, Discussion/Files overlay hit-tests and the responsive hide/reopen regression. `npm run typecheck` and `git diff --check` passed. Final narrow screenshots were visually checked: reviewer actions are clear and Monaco chrome does not cover discussion content. See [backend-summary.json](backend-summary.json) and [frontend-summary.json](frontend-summary.json) for the separate application-suite results.

## Compact summary revision

The later requested revision removes the persistent Refresh button and in-progress phase label, aligns verdict buttons with role-status icons and collects the decision comment inside the confirmation modal. Status icons are gray clocks for pending, blue clocks for in-progress, green checkmarks for approved and red crosses for rework, with hover and keyboard-focus tooltips. Narrow status tags scroll horizontally while the verdict buttons remain visible on the same line. Error recovery remains available inside the error alert.

Verification: full frontend suite **1754 passed, 4 skipped**; final component checks **14 passed**; typecheck, production build and product-doc tests passed. Browser run passed nine cases and exposed missing keyboard tooltip activation in four layouts; after explicitly enabling focus, all four affected layouts passed, including colors, tooltips, one-line geometry and discussion interactions. The verdict navigation case verified comment editing, retention on cancellation and the submitted payload. [browser-summary.json](browser-summary.json) records both runs.

Actual SA read-only verification at 1440/390px passed without submitting a comment or verdict: [metrics](live-sa-review-summary.json), [desktop summary](live-sa-review-summary-1440.png), [narrow summary](live-sa-review-summary-390.png), [decision modal](live-sa-review-modal-1440.png).

Final icon revision: approval uses a green checkmark, rework a red cross and pending keeps its gray clock. Existing component checks passed 14/14, typecheck passed, all four browser layouts passed (42.9s), and live SA read-only checks at 1440/390px passed. Screenshots and product documentation were refreshed.
