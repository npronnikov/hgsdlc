# Suite D — Gate rework + takeover: mini-spike findings (Task 2)

Live stand: backend on `:8080` (Postgres, already running), frontend `npm run build && npm run preview`
on `:4173` (proxies `/api` → `:8080`). Admin (`ADMIN` role) — confirmed via `GET /api/auth/me` throughout.
Driven both via raw `curl` (ground truth first) **and** via the actual Playwright-style browser (Claude
Preview tools) clicking the real `Rework` / `Human Takeover` buttons, to confirm the finding is reachable
through normal UI, not a curl-only artifact.

Setup used for every run in this spike: `setupSmokeRun`-equivalent (import flow if missing, `POST
/api/projects` with a fresh local bare repo from `make-fixture-repo.sh`, `POST
/api/projects/{projectId}/runs` with `gate-workbench-smoke-test-1@0.1`), then `POST
/api/gates/{gateId}/submit-input` on the `human-input-review` gate (same body shape as
`flow-gate-notes.md` §4) to advance to `human-approval-review`, which has `rework`/`takeover` actions.

---

## 0. `submitInputGate` — reused, not extracted

`suite-b-setup.js`'s `setupSmokeRun` already drives the run to the **first** gate (`human_input`,
`waiting_gate` / `current_gate.gate_id` set) and stops there — it does NOT submit it. For Suite D we need
to go one step further, to `human_approval`. Rather than add a new exported helper, `gate-actions.spec.js`
inlines the two API calls needed (`GET /api/runs/{runId}` to read `current_gate.gate_id`, then `POST
/api/gates/{gateId}/submit-input` with a minimal edited `questionnaire.json` payload — same shape as
`flow-gate-notes.md` §4's curl example) directly in a local `submitInputGate(request, token, runId)`
function defined in the spec file itself. **`suite-b-setup.js` was NOT modified** — its exported surface
(`setupSmokeRun` → `{ runId, flowCanonicalName, teamId }`) is unchanged and `tests/flow-gate.spec.js`
continues to pass unmodified (re-verified live, see Step 3 below).

Rationale for inlining rather than extracting into `suite-b-setup.js`: the brief allowed either; the
submit-input body needs a `Content-Type` + bearer token pattern identical to what `flow-gate.spec.js`
already inlines locally (`authToken()` helper reading `storageState.json`), so mirroring that local pattern
keeps `suite-b-setup.js`'s API-only, no-token-reading contract intact (it deliberately reads its own token
internally per its top-of-file comment) while avoiding a shared-helper coupling for a single call site.

---

## 1. Rework (`human-approval-review` → requested ai-node) — genuinely BROKEN agent-less, confirmed via UI

**Finding: rework on `human_approval` throws a backend validation error AFTER already mutating state,
leaving the run permanently stuck in `waiting_gate` with `current_gate: null` — a dead end.** This is NOT
the "rework decorations" the design anticipated; it is an unrecoverable stuck state. Confirmed twice
independently: once via raw `curl` sequence, once by literally clicking `Rework` → filling the drawer →
clicking `Request rework` in the live browser (Claude Preview tool), which reproduced the identical error.

### Exact sequence and observed state

1. `POST /api/gates/{gateId}/request-rework` body:
   ```json
   {
     "expected_gate_version": 0,
     "comment": "...",
     "instruction": "please improve Sample.java",
     "keep_changes": true,
     "session_policy": "new_session"
   }
   ```
   `session_policy` **must** be `new_session` or `resume_previous_session` (enum
   `ReworkSessionPolicy`, see `backend/src/main/java/ru/hgd/sdlc/domain/execution/ReworkSessionPolicy.java`)
   — any other value (e.g. `"keep"`) is rejected with `400 validation_error: "Unsupported session_policy:
   keep"` before anything is mutated. The UI's own default (`useGate.js` line 59) is `new_session`, so the
   real button path never hits this particular error.

2. With a valid `session_policy`, the API call returns:
   ```json
   {"status":"error","error":{"code":"validation_error",
    "message":"PRE_ATTEMPT_SHA_NOT_FOUND: execution not found for node ai-apply-approval-rework"}}
   ```
   Root cause (read from source): `RevisitOrchestrationService.revisit()` →
   `RevisitWorkspaceService.apply()` (`backend/.../application/execution/support/RevisitWorkspaceService.java`
   lines 40-51) does an **unconditional** lookup —
   `nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), targetNodeId)` — for
   the target ai node (`ai-apply-approval-rework`), and throws `ValidationException` if no
   `NodeExecutionEntity` exists yet for it. This lookup happens **before** the `keepChanges` check (which
   would otherwise short-circuit at line 70 and skip the checkpoint-restore path entirely). Since the ai
   rework node has never executed on a fresh run (no coding agent configured, first-ever rework request),
   this lookup always fails — **rework is unconditionally broken agent-less, regardless of
   `keep_changes`/`session_policy` values.**

3. **Despite the exception, the DB was already partially mutated before the throw** (this is the critical
   finding — the operation is NOT transactionally atomic w.r.t. this validation):
   - The gate (`GET /api/runs/{runId}/gates`) shows `status: "rework_requested"`, `closed_at` set,
     `payload.mode/comment/instruction/session_policy_requested/session_policy_effective` all recorded.
   - The node execution for `human-approval-review` (`GET /api/runs/{runId}/nodes`) shows
     `status: "succeeded"`, `step_summary_json` containing `"route":"on_rework","decision":"rework"`.
   - Audit log (`GET /api/runs/{runId}/audit`) shows `gate_rework_requested` (actor `human`/`admin`) then
     `node_execution_succeeded` for `human-approval-review` — but **no subsequent `transition_applied`
     event** (contrast with the `on_submit` transition, which DOES get a `transition_applied` event
     immediately after `node_execution_succeeded`). The transition into `ai-apply-approval-rework` never
     completes.
   - The **run** itself (`GET /api/runs/{runId}`) is left with: `status: "waiting_gate"` (unchanged),
     `current_node_id: "human-approval-review"` (stale — still the node that just "succeeded"),
     **`current_gate: null`** (no open gate at all).
   - `POST /api/runs/{runId}/resume` was tried — it increments `resource_version` but does not change
     `current_gate`/`current_node_id`/`status`. **The run is permanently stuck**, with no gate to act on and
     no automatic recovery.

4. **UI observation (both a raw-navigation check and a live button-click check, same result):**
   - Navigating to `/#/run-console?runId=...` for a run in this state renders **no "Gate" tab** at all
     (only `Graph` / `Code` remain) — confirmed via accessibility snapshot listing exactly `Graph`, `Code`
     (no `Gate` entry), where a healthy gate-open run always has a third `Gate` tab.
   - Left "Run" info panel: **`CURRENT GATE` shows `—`** (em dash / empty), `CURRENT NODE` still shows
     `human-approval-review`, `RUN STATUS` shows `Waiting Gate`.
   - Execution Timeline: `human-approval-review` `human_approval #1` tagged **`Succeeded`** (not `Rework` or
     any special decoration — just the generic "succeeded" chip, timestamp frozen at whenever
     rework was requested).
   - **Clicking the real `Rework` button** (`button` with exact text `Rework`, `.ant-btn-dangerous` class —
     NOTE: the top-right header `Stop`/`Cancel` button is ALSO `.ant-btn-dangerous`, so scope by exact text
     `Rework`, not by class) opens a right `Drawer` titled **"Request Project Rework"** — same drawer
     component as approve, `activeActionPanel === 'rework'`. It contains an `Instruction` `<textarea>`
     (must be non-empty or the request is silently blocked — `canSubmitRework` requires either a non-empty
     instruction or an existing rework-request entry), a "Changes handling policy" `Keep` toggle (default
     ON), a `Session policy` select (default **"Start New Session"** = `new_session` — valid, avoids the
     `session_policy` 400), and a `Comment` textarea. The drawer's confirm button reads **`Request rework`**
     (lowercase "r"), distinct text from the rail's `Rework` — scope via `.ant-drawer` to disambiguate if
     needed, though in practice only one `Request rework`-labelled button exists.
   - Clicking `Request rework` (after filling Instruction) produced, live, **two toast notifications** in
     immediate succession:
     1. Red error toast: `"validation_error: PRE_ATTEMPT_SHA_NOT_FOUND: execution not found for node
        ai-apply-approval-rework"` (the raw backend exception message, surfaced verbatim to the end user).
     2. Orange warning toast: `"Gate is no longer active"` (the frontend's own poll noticing the gate
        disappeared / gate_id no longer resolves).
   - The UI then settles into the exact same stuck state as the pure-API repro: `Gate` tab gone, `CURRENT
     GATE: —`, `CURRENT NODE: human-approval-review`, `RUN STATUS: Waiting Gate`, timeline chip `Succeeded`.

### What we assert in the test, and why

Since there is **no distinct "rework" or "ai-node" state to reach** — the design's "assert transition into
rework/ai state OR decorations" is not achievable, because the platform's actual agent-less behavior is a
**stuck dead-end**, not a graceful rework/ai transition and not even a stable "rework-decorated gate" — we
assert the concrete, reproducible, stable observable symptoms of this stuck state rather than force a
false-positive "success" assertion:
- **Ground truth via API** (`GET /api/runs/{runId}`): `current_gate` becomes `null` (poll until this is
  true) while `status` stays `waiting_gate` and `current_node_id` stays `human-approval-review` (does NOT
  become `ai-apply-approval-rework`). This triple is exactly the stuck symptom and is 100% reproducible.
- **UI confirmation**: after clicking `Rework` → fill instruction → `Request rework`, the `Gate` tab
  disappears from the tablist (only `Graph`/`Code` remain) — polled via `expect.poll` on the tablist text,
  since the toast text itself is transient (antd message auto-dismisses) and thus not a durable selector
  target for a `toBeVisible` assertion, but the resulting **absence of the `Gate` tab is durable** as long
  as the run isn't manually resumed/retried.

This is recorded here as a **BLOCKED/DONE_WITH_CONCERNS-worthy platform finding**, not a test-authoring
gap: rework genuinely cannot succeed on this flow without a configured coding agent, and the failure mode
is a silent stuck run rather than a clean rejection — worth a bug ticket against
`RevisitWorkspaceService.apply()` (move the `keepChanges` early-return before the node-execution lookup, or
handle "target node never executed" as an expected/valid state when `keep_changes=true` since no rollback
is needed in that case).

---

## 2. Takeover (`human-approval-review` → `takeover/start`) — WORKS cleanly, clean stable transition

**Finding: takeover works correctly and produces a clean, stable, directly-assertable transition — no
issues, no agent needed** (takeover is explicitly a human-only path, so this is expected to work
agent-less).

1. `POST /api/gates/{gateId}/takeover/start` body:
   ```json
   {"expected_gate_version": 0, "comment": "..."}
   ```
   Response: `{"status":"ok","data":{"gate_id":"...","status":"takeover_in_progress","resource_version":1,
   "next_run_status":"human_takeover","transition":"takeover_start"}}`.

2. `GET /api/runs/{runId}` immediately (no polling delay even needed) shows:
   - **`run.status` becomes `"human_takeover"`** — a distinct, dedicated run-level status value (not
     reused from `waiting_gate`/`running`). This is the single most stable, ground-truth-API assertable
     value for D2.
   - `current_node_id` stays `human-approval-review` (expected — takeover doesn't change the node, it
     changes the interaction mode on the same gate).
   - `current_gate.status` becomes `"takeover_in_progress"`.

3. **UI observation** (navigated fresh + also reachable by clicking the rail's `Human Takeover` button,
   `button` with exact text `Human Takeover`, plain non-danger button, sits next to `Rework` on the action
   rail when `canStartTakeover` is true and takeover not yet in progress):
   - Clicking the rail's `Human Takeover` button does **NOT** call the API directly — it opens a
     confirmation `Drawer` titled **"Human Takeover"** (`GateTakeoverPanel.jsx`, `mode='start'`) with body
     text "You are starting human takeover for this gate. Runtime will freeze this gate, snapshot and push
     the current work branch, then hand control to you..." and an optional `Comment` textbox. The actual
     `POST /api/gates/{gateId}/takeover/start` call only fires after clicking the drawer's confirm button,
     labelled **`Start takeover`** (`page.locator('.ant-drawer').getByRole('button', { name: 'Start
     takeover' })`). Missing this confirm step is a real pitfall — a raw `.click()` on the rail button alone
     leaves the run in `waiting_gate` (test initially failed this way; fixed by clicking through the
     drawer).
   - Header breadcrumb tag changes to **`Human Takeover`** (was `Waiting Gate`).
   - Left "Run" info panel: **`RUN STATUS`: `Human Takeover`**, **`CURRENT GATE`: `Takeover In Progress`**.
   - The `Gate` tab (still present, now showing takeover UI) displays `Pull Diff` and **`End Takeover`**
     buttons (replacing `Approve`/`Rework`/`Human Takeover`), "0 files changed", and a message "No human
     commits pushed yet" / "Diff is empty for now — Make changes in the remote repository, commit and push
     them, then click Pull Diff here to load the latest changes."
   - Execution Timeline: `human-approval-review` `human_approval #1` chip reads **`Waiting Gate`** (NOT
     `Succeeded` — contrast with the rework case, confirming the node execution is still genuinely open/in
     progress, not spuriously marked done).
   - A new **`Takeover`** tab appears in the "Information (Flow)" panel tab list, alongside
     `Run Info`/`Publish`/`Audit`/`Hooks`.

### What we assert in the test, and why

- **Ground truth via API**: `GET /api/runs/{runId}` → `data.status === 'human_takeover'`. This is the single
  cleanest, most stable value — a dedicated enum value that only exists for this state, immediately
  present (no flakiness / no polling race needed beyond the normal short propagation delay), and directly
  documents intent ("run is in human-takeover mode").
- **UI confirmation**: the breadcrumb/status tag text `Human Takeover` becomes visible, and the
  `End Takeover` button (`getByRole('button', { name: 'End Takeover' })`) appears on the gate rail —
  both durable, non-transient DOM state (no toast-timing dependency), confirming the takeover session
  genuinely started from the user's point of view.

---

## 3. Selectors summary (for `gate-actions.spec.js`)

- Rail `Rework` button: `page.getByRole('button', { name: 'Rework', exact: true })` — scope to the gate
  panel area if needed; do NOT rely on `.ant-btn-dangerous` alone (the header `Stop` button also uses it).
- Rework drawer: `.ant-drawer` with title `Request Project Rework`; textarea for instruction is
  `.ant-drawer textarea` (first one, `Instruction` field is the first textarea in the drawer); confirm
  button `page.locator('.ant-drawer').getByRole('button', { name: 'Request rework' })`.
- Rail `Human Takeover` button: `page.getByRole('button', { name: 'Human Takeover' })` — opens a confirm
  `Drawer` (see above); the actual API call needs `.locator('.ant-drawer').getByRole('button', { name:
  'Start takeover' })` clicked too.
- Post-takeover `End Takeover` button: `page.getByRole('button', { name: 'End Takeover' })`.
- Gate tab presence/absence: tablist item with name `Gate` — `page.getByRole('tab', { name: 'Gate' })` (or
  equivalent text lookup); absence indicates the stuck-rework state, presence (with `End Takeover`)
  indicates active takeover.
- Header status tag text: breadcrumb area text — simplest via `page.getByText('Human Takeover', { exact:
  true })` scoped near the breadcrumb, or read via the "Run" info panel's `RUN STATUS` value which is
  simpler to scope (`page.locator('text=RUN STATUS').locator('..')` region, or just poll the API — the API
  is the primary assertion, UI is a secondary confirmation only).

## 4. Cleanup note

Runs/projects created purely for this spike (`e2e-spike-gate-actions`, `e2e-spike-takeover`,
`e2e-spike-rework-ui`, `e2e-spike-rework-ui2` projects and their runs) are throwaway local-repo-backed
fixtures on the shared dev Postgres stand; not cleaned up (consistent with how `suite-b-setup.js`'s
`e2e-smoke-project` is also left in place — this stand accumulates fixture projects/runs by design, see
`flow-gate-notes.md` pitfall #6).
