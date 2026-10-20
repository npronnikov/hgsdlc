# Multiapproval review UI implementation plan

> **For agentic workers:** Use focused parallel agents for editor and rework-selection components, with parent integration and a final independent code review. Track completed work below.

**Goal:** Implement the UI approved in `docs/prototypes/multiapproval-review.html`, including all follow-up corrections.

**Architecture:** Keep gate permissions and command contracts intact. Reuse the existing code workbench and persist review comments through existing endpoints; render comment threads in Monaco view zones. Compose selected code comments into the existing rework instruction field on both submission paths.

**Tech Stack:** React, TypeScript, Ant Design, Monaco, Vitest / Testing Library, existing Spring Boot API.

**Spec:** `openspec/specs/gate-review-comments/spec.md` and `openspec/specs/human-approval-role-review/spec.md`. Visual reference: `docs/prototypes/multiapproval-review.html`; implementation follow-ups are recorded below.

## Constraints

- No Files/Discussions toggle buttons or right discussion pane.
- No page-title block; file/change summary and actions start the approval screen.
- Participant status icon immediately precedes the green Actions dropdown, using existing project styles.
- Preserve Diff/Source, existing diff modes, input-gate behavior, permissions, retry and stale-state safeguards.
- Keep automatic viewed tracking; no manual Viewed checkbox.
- Only anchored file/line comments and their replies appear in rework. No general-comment composer or group is introduced.
- Root selection controls its branch; partial reply selection displays an indeterminate checkbox.
- Root comment is retained as context for selected replies; no selected replies means root deselected.
- Rework instruction preview and actual submitted instruction must agree.
- Footer actions share one row and remain available while drawer contents scroll.
- All UI copy is localized in Russian and English.

## Review focus

- Multi-repository files sharing a relative path must remain distinct in filters and instructions.
- Comments for another revision/side must never attach to the wrong code or line.
- Polling and gate/actor transitions must preserve or reset selections appropriately.
- Reviewer decisions and assignee decisions must continue honoring server permissions.
- Monaco zones, React portals and resize observers must be cleaned up through editor and file switches.

## Tasks

### 1. Inline review threads and commented-file filter

Files: `frontend/src/domains/runtime/code/ui/{CodeChangesWorkbench,FileEditorPane,DiffViewer}.tsx`, new inline-zone helper and focused tests.

- [x] Add optional `inlineThreads` UI descriptors with id, selection context and React content.
- [x] Render revision-validated, side-specific view zones with portals and resize cleanup.
- [x] Add optional commented-file checkbox, repository-safe filtering and stable viewed denominator.
- [x] Verify editor behavior, view switching and filter isolation with focused tests.

### 2. Rework comment selection and composition

Files: new gate selection model/hook/component/tests, `frontend/src/domains/runtime/gate/hooks/useGate.ts`.

- [x] Implement selected-root/reply state, defaults, partial selection and gate/actor resets.
- [x] Add scrollable grouped picker with file links and collapsible replies.
- [x] Compose manual instruction and selected comments for direct rework and start-review rework.
- [x] Verify payloads, empty instructions, polling retention and exclusion of general comments.

### 3. Gate screen, dropdowns and decision drawers

Files: `GatePanel.tsx`, `GateActionRail.tsx`, `GateReviewPanel.tsx`, participant/inline-thread components, locale files, project styles and integration tests.

- [x] Replace summary action buttons with one dropdown; place participant status popover first.
- [x] Move all existing assignee/reviewer actions into the dropdown with permission gating.
- [x] Remove title block and auxiliary discussion panel/toggles.
- [x] Supply inline-thread UI and reply controllers to the code workbench.
- [x] Insert rework picker and instruction preview, retain row footer actions and responsive layouts.
- [x] Update meaningful integration tests for the agreed UI and request payloads.

### 4. Verification and review

- [x] Run frontend tests, typecheck and production build; run backend tests if backend behavior changes.
- [x] Exercise rendered UI at desktop and narrow widths and capture screenshots where available.
- [x] Request an independent code review and resolve important findings.
- [x] Report changes, checks and remaining limitations without merging or publishing.

## Integration rulings and evidence

- Backend composition: existing approval rework automatically appended every stored comment. Added optional `review_comments_included` to preserve the client-composed instruction exactly for approval gates; absent flags and input gates keep legacy behavior. Both direct and start-review paths are covered, including automatic finalization. Full backend suite: 2542 tests, zero failures/errors, six skipped.
- Inline deleted-code placement: public Monaco view zones address modified-model lines, not individual original-code rows inside its deleted-code zone. The default side-by-side mode places BASE discussions exactly; Inline mode places a validated BASE range and exact selected-text excerpt after the containing hunk. Independent review accepted this explicit fallback. Multiline regression distinguishes original lines 1 and 2 and verifies precise side-by-side placement.
- Monaco accessibility: the editor marks its view-zone container aria-hidden. While interactive threads exist, expose that container and restore the original attribute after the last thread is removed. Regression covers accessible reply controls and cleanup.
- Code domain verification: 217 tests passed. Real Edge/Monaco checks cover both sides, polling draft retention, disclosure sizing, Inline/Source and 390px stacking with zero page errors. Interactive view zones sit above Monaco's text layer; portals render current controlled values without losing typed characters. Native reply-field context menus remain isolated from code-selection actions.
- Final browser verification: all 12 Edge scenarios passed using ordinary pointer and keyboard input, including Russian 390px and English 1440px layouts, participant statuses, branch selection, both submission paths and exact instruction payloads. Screenshots are saved in the task's visualization directory.
- Final frontend suite: 201 files passed, one skipped; 1929 tests passed, four skipped. Frontend and e2e TypeScript checks pass; production build passes. Changed-file ESLint has zero errors and three existing hook-dependency warnings.

## HTML parity follow-up

- Restored the concept's outlined action icons, explanatory menu subtitles and divider. Project primary-button colors remain in use.
- Participant popover now has a caption and individual avatar/name/role/status rows. Saved display names take precedence over usernames; unclaimed roles remain explicit rather than inventing users. Popup horizontal shifting keeps all rows inside narrow viewports.
- Inline discussions now use the concept's blue disclosure header, avatars, role chips, separated reply rows and an inline reply composer. The rework picker uses disclosure arrows beside roots, metadata above message text, indented replies and checkboxes on the right; tri-state selection remains intact.
- Approval rework has one editable additional-instruction field. The removed decision-comment field previously wrote separate decision metadata; it is no longer displayed or submitted, including stale buffered values. Input gates retain their existing fields. Review policy uses the concept's Keep changes checkbox and session selector.
- Follow-up verification: 1931 frontend tests passed, four skipped; all 271 focused gate/run-detail tests passed. Frontend/e2e typecheck, scoped ESLint and production build pass. Browser screenshots cover open menus, participants, inline threads and rework at desktop and narrow widths.

## Participant profile names and list positioning follow-up

- The user confirmed that participant headings must show user profile display names, including before a slot is claimed. Authorized review GET now supplies `role_candidates` from enabled members of the project's team in configured approval roles. Current cycle/slot owners take precedence over candidates; querying never claims slots.
- Direct closed decisions resolve the actual human actor's display name independently of current enabled state/team membership. This prevents a final verdict from being attributed to other users sharing the assignee role. Added controller and UI regressions for current profile names, team/role isolation, candidate-to-owner transitions and direct closed decisions. Focused independent review confirmed the attribution fix and found no remaining issues.
- Replaced the rework toolbar's extra layout wrapper and matched the HTML's heading/paragraph/toolbar line heights and spacing. Browser measurements put the list 86.5px below the heading in both the rendered UI and the concept; evidence is saved as `rework-layout-comparison.json` in the task visualization directory.
- Run only one Gradle test task against this checkout at a time: overlapping verification runs collided while writing test reports. The final backend verification uses one sequential full-suite run.
- Final verification for this follow-up: 1934 frontend tests passed, four skipped; 2544 backend tests, zero failures/errors, six skipped; all 12 Edge browser scenarios passed. Frontend/e2e typecheck, scoped ESLint, production build and whitespace checks passed. Refreshed Russian/English screenshots show profile-name headings before review starts and the aligned rework picker.

## Collapsed thread centering follow-up

- Collapsed inline threads have equal vertical margins between their code anchor and the next row. Account for the extra alignment whitespace Monaco adds when the opposite diff column has an expanded discussion; move threads sharing an anchor together.
- Use matching viewport coordinates for the zone and next code row, and recalculate on zone layout and scrolling. Independent review caught the earlier absolute/DOM coordinate mismatch in long files; a 27,000-line real-browser regression reproduced it before the correction and passed afterward.
- Isolate thread pointer presses from Monaco's code hit testing so a shifted header still opens and reply inputs retain focus. Added a focused interaction regression and real-browser centering/reopening scenarios.
- Independent review of the final coordinate calculation and resource cleanup found no remaining issues.
- The browser recovery check now locates Refresh review with its optional loading icon; strict accessible-name matching had stalled during the icon transition. The focused recovery scenario passes with the corrected locator.
- Frontend verification: 1935 tests passed, four skipped; frontend/e2e typecheck, scoped ESLint and production build passed.
- Final Edge run: all 14 scenarios passed, including both centering scenarios, reopening, drafts, file switching, rework selection and explicit conflict recovery. Saved `collapsed-thread-centered.png` with the opposite column expanded. Whitespace checks passed.

## Adversarial review fixes 2 and 3

- New replies inherit their root's selection unless the user explicitly chose the reply. Excluding a branch now persists when its first or subsequent replies arrive; selecting a reply can still make the branch partial, and selecting the root again includes future replies. Regression tests failed before the fix and pass afterward.
- Inline discussion content uses the visible Monaco content width minus scrollbar and zone padding, and compensates horizontal code scrolling. Layout and scroll subscriptions update the dimensions without replacing the vertical centering transform. Existing resize observation recalculates zone height after wrapping changes.
- Added a real Edge scenario that waits for the long code line to produce a horizontal scroll range, then checks cards, reply inputs and buttons remain inside their panes before/after scrolling, resizing and switching Inline/Source. The geometry assertion failed before the fix and passes afterward.
- Independent reviews of both fixes found no remaining issues in the requested scope.
- Final verification: 1936 frontend tests passed, four skipped; all 15 Edge scenarios passed on localhost, including long-line widths and both centering regressions. Frontend/e2e typecheck, scoped ESLint, production build and whitespace checks passed. Saved `long-line-thread-width.png` showing both reply controls within their panes during horizontal code scrolling. The earlier browser run over the WSL IP stalled on page reloads; the final localhost run completed successfully.

## Reviewer decision reasons in the assignee rework drawer

- The assignee rework drawer now shows a separate Reasons for rework block above the code comment picker. It reads saved `decision_comment` values from current reviewer slots with `REWORK_REQUESTED` status, includes all nonblank reasons and identifies each author by profile name (username fallback) and role.
- These decision reasons are displayed as read-only text with preserved line breaks; the selected file/line comment picker and existing instruction payload remain unchanged. Approval-only remarks and empty reasons are omitted, and the block is absent when no reasons exist.
- Added Russian/English integration regressions for multiple reviewers, profile names, username fallback and filtering. New tests failed before implementation and pass afterward. Real Edge scenarios submit a reviewer REWORK comment, switch to the final assignee phase and verify the persisted reason in the drawer at desktop and narrow widths.
- Independent review of the display, current-slot propagation and permission scope found no issues.
- Final verification: 1938 frontend tests passed, four skipped; all 17 Edge scenarios passed, including both reviewer-to-assignee locale/viewport cases. Frontend/e2e typecheck, production build and whitespace checks passed. Scoped ESLint reported zero errors and the pre-existing `parentConfig` dependency warning in GatePanel. Saved Russian narrow and English desktop screenshots as `reviewer-rework-reasons-ru.png` and `reviewer-rework-reasons-en.png`.

## Selectable reviewer rework reasons

- Reviewer reasons now have individual checkboxes, selected by default. Their choices use separate namespaced keys in the existing gate/actor selection state: polling and reopening preserve choices, switching gate or actor resets them, and Select all in the file picker affects file comments only.
- The final instruction combines manual text, selected reviewer reasons attributed to their authors/roles, and selected anchored comments. Unchecked reasons are absent from the preview and submitted instruction. A reason alone enables rework; an entirely empty selection without manual text blocks submission. The existing inclusion marker prevents the backend from reintroducing exclusions.
- Added regressions for default choices, polling, identity changes, independent file choices, literal instruction payloads and checkbox interactions. Four tests failed before the change and the focused 36-test set passes afterward. Browser scenarios verify both locales/viewports, excluding another reviewer, polling/reopening, reason-only submission and the exact submitted instruction.
- Independent review of the selection and payload flow found no issues in the requested scope.
- Final verification: 1940 frontend tests passed, four skipped; all 17 Edge scenarios passed. Frontend/e2e typecheck, production build and whitespace checks passed. Scoped ESLint has zero errors and the existing GatePanel dependency warning. The initial full run hit the unrelated SuitePage token-toggle/header-portal test; its isolated seven-test rerun and the final full-suite rerun both passed without source changes. Refreshed screenshots show one reviewer reason selected, another excluded, and the matching final instruction.

## OpenSpec reconciliation after review

- Updated the main gate-review-comments and human-approval-role-review specifications to describe the implemented UI and follow-ups. Archived change artifacts remain historical.
- Explicit approval rework with `review_comments_included: true` preserves the client instruction verbatim on direct, final and start-review/automatic paths. Only legacy absent/false markers compose all persisted messages on the server; finalization still records accepted root ids and freezes the effective instruction in both modes.
- Discussions use inline editor threads without Files/Discussions toggles, a right discussion pane or a general-comment composer. GENERAL API persistence remains supported.
- Participant names before slot ownership come from authorized `role_candidates`; actual saved actors take precedence and reads never claim slots.
