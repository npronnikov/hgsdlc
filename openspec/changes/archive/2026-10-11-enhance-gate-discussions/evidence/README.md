# Enhanced gate discussion browser evidence

Chromium runs the real React application and Monaco editor against deterministic mocked HTTP responses. No live comments or verdicts are submitted. API, database and finalization behavior are verified by the separate backend suite.

The browser fixture persists CODE and GENERAL roots, immutable replies, root request receipts and reviewer slots across page reloads. GENERAL requests contain only `body` and `client_request_id`; responses have `context_type: GENERAL` and null context fields. A lost root response commits once, and an exact retry returns its receipt without duplication, including after gate closure.

| Evidence | Coverage |
| --- | --- |
| `1440-standalone-discussions.png`, `390-standalone-discussions.png` | Code blocks and linked file/range context in standalone discussions with long history. |
| `1440-compact-fullscreen-discussions.png`, `390-compact-fullscreen-discussions.png` | The same discussion presentation in the Run Console fullscreen graph panel. |
| `1440-standalone-code.png`, `390-standalone-code.png`, `1440-compact-fullscreen-code.png`, `390-compact-fullscreen-code.png` | Usable Monaco after discussion collapse and file navigation. |
| `1440-compact-general-composer.png`, `390-compact-general-composer.png` | Inline general composer in the compact Run Console before fullscreen, with controls fitting the viewport. |
| `1440-standalone-general-saved.png`, `390-standalone-general-saved.png`, `1440-compact-fullscreen-general-saved.png`, `390-compact-fullscreen-general-saved.png` | Saved general roots with persisted replies across both widths and layouts. |
| `general-uncertain-retry-retains-new-draft.png`, `general-retry-observations.json` | Lost GENERAL response, independent CODE submission, exact GENERAL replay and retention of a newer draft. |
| `general-closed-read-only-retained-draft.png` | Closed discussion history with the unsent general draft retained and disabled. |
| `persisted-reply-after-verdict.png` | Existing code discussion and replies remain writable after a personal reviewer verdict. |
| `compact-layout-before-fix.json`, `compact-layout-observations.json` | Measured narrow compact column overflow before the fix and the contained layout afterward; the final scenario asserts containment. |
| `ru-approval-route-1440.png`, `ru-approval-route-390.png`, `en-approval-route-1440.png`, `en-approval-route-390.png` | Initial assignee and configured reviewer roles before a review cycle exists, using active/pending clocks in both languages and widths. |

`live-sa-discussions-1440.png`, `live-sa-discussions-390.png` and `live-sa-discussions.json` are separate read-only live SA inspection artifacts recorded by the integration owner; they do not prove live general-comment persistence.

Legacy role-review captures and newly rerun approval-label screenshots go to `/tmp/hgsdlc-role-review-legacy-evidence/`. Existing `clarify-approval-review-actions/evidence` artifacts are preserved.

Run from `e2e/`:

```sh
LD_LIBRARY_PATH=/tmp/hgsdlc-browser-libs/usr/lib/x86_64-linux-gnu PLAYWRIGHT_BROWSERS_PATH=/tmp/hgsdlc-playwright npx playwright test --config playwright.role-review.config.js
npm run typecheck
```

The suite preserves thirteen existing scenarios and adds six general-discussion scenarios. These cover create/reload/reply, selected-file filtering with general roots retained and reset to All after save, draft retention across file navigation/collapse/errors, isolated general/inline requests, exact uncertain retry, closed read-only drafts, desktop/narrow, compact/fullscreen, keyboard link navigation and historical snippet safety.

Final verification: **19 passed (2.8m)**; `npm run typecheck` exited 0. Every scenario asserts an empty application `pageerror` list.

Final verification: backend 2459 passed / 6 skipped, frontend 1764 passed / 4 skipped, Chromium 19 passed; frontend and e2e typechecks, production build and product documentation build/test passed. Scoped and integration reviews found no blocking issues. `backend-summary.json`, `frontend-summary.json` and `browser-summary.json` record totals. Inherited uncertain-save error copy was clarified in ru/en and its 15 covering tests pass. The existing Vite chunk-size and JVM/React test advisories are nonblocking.

Follow-up: general discussions now remain visible under selected-file filtering, including without a selection. The general composer follows all visible threads in normal scroll flow. Four Chromium layout cases verify that the form starts below the viewport in a long list and is reachable by scrolling to the bottom. Updated compact composer and saved-general screenshots capture this layout. Full frontend suite: 1765 passed, 4 skipped; focused UI: 29 passed; four browser cases passed (38.9s); both typechecks, production build and product docs tests passed. Details: `filter-and-composer-followup.json`. No server changes or live writes.

Status-row follow-up: removed the review heading and details button/drawer/local state. Initial verdicts show the saved review initiator; reviewer statuses show the saved slot username. Pending unclaimed roles keep only their role/clock. Refreshed desktop/narrow screenshots show the headerless row. Full frontend: 1765 passed, 4 skipped; focused50 passed; Chromium19 passed (2.7m); both typechecks, production build and product docs tests passed. Details: `review-toolbar-followup.json`. No backend changes or live writes.

Approval-route follow-up: the initial row now shows the assignee with a blue active clock and all configured reviewer roles with gray pending clocks from the saved gate payload. Observers see the same route without claims or commands; once started, persisted verdicts/slots take precedence. Full frontend with two workers: 1768 passed, 4 skipped; focused UI42 passed; Chromium5 passed (36.2s), including initial/active/final/closed transitions and ru/en at1440/390px. Both typechecks, production build, product docs tests and strict OpenSpec validation passed. The first unconstrained frontend run alongside other checks hit four timeouts and one DOM cleanup error; the complete rerun passed without changing tests or timeouts. Details: `approval-route-followup.json`. No backend changes or live writes.
