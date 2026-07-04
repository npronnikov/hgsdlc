# Gate Workbench Smoke Test — flow & gate driving notes (Task 4 spike)

Deterministic flow `gate-workbench-smoke-test-1@0.1` (`docs/aidlc/flows/gate-workbench-smoke-test/1.0/FLOW.yaml`)
was driven **twice, end-to-end, to `completed`**, on a live stand:

1. **Pure API** (curl) — run `a7d86f51-08b9-4300-82a0-f1106840a792`.
2. **Live UI** (Playwright-style browser driving, admin user) — run `6eb355bd-db4f-4fe9-8d78-188c65595ca2`.

Both confirm the happy path (`command` → `human_input` → `human_approval` → `terminal`) needs **no coding
agent**. This file records the exact, copy-pastable recipe for Task 5.

Stand used: backend on `:8080` (already running against **PostgreSQL**, `docker compose -f
deploy/compose.dev.yaml`, NOT H2/fresh) + `frontend && npm run preview` on `:4173` (vite proxies `/api` →
`:8080`). Login: `admin/admin` → `authToken` in localStorage (see `e2e/global-setup.js` /
`e2e/storageState.json`).

---

## 1. How the flow appears in the catalog

**Finding: on THIS stand the flow was already present in the catalog** (`GET /api/flows` returns
`gate-workbench-smoke-test-1`, `canonical_name: gate-workbench-smoke-test-1@0.1`, `status: draft`,
`publication_status: draft`, `saved_by: admin`). It shows up in the **Flows page** (`/flows`) as a card
titled "Gate Workbench Smoke Test", tag `DRAFT`. This is NOT a fresh-H2-auto-seed — the backend here is a
persistent Postgres instance where someone previously ran the import. **The seed/bootstrap does NOT load
flows from `docs/aidlc/flows/` automatically** — confirmed no bootstrap code references that path.

**The exact working import mechanism** is `POST /api/flows/{flowId}/save` (`FlowController.java:111`,
`@PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")`, requires an `Idempotency-Key` header because of
`@Idempotent(scope = "flows.save")`). Body shape (`FlowSaveRequest.java` — **confirmed exact JSON shape by
calling it live**, see below) wraps the raw YAML text; the important field is the flow YAML content itself
(same content as `docs/aidlc/flows/gate-workbench-smoke-test/1.0/FLOW.yaml`, with `flow_id:
gate-workbench-smoke-test-1`, `version: "0.1"` as actually stored — **note the catalog copy is versioned
`0.1`, not `1.0`** as the on-disk `docs/aidlc/flows/.../1.0/FLOW.yaml` folder name might suggest;
canonical_name in this environment is `gate-workbench-smoke-test-1@0.1`).

**Exact request body fields** (`FlowSaveRequest` record, all top-level, `flowId` inside body is separate
from the `{flowId}` path segment and can duplicate it):
```json
{
  "flow_id": "gate-workbench-smoke-test-1",
  "coding_agent": "claude",
  "team_code": null,
  "platform_code": "BACK",
  "tags": [],
  "flow_kind": null,
  "risk_level": null,
  "scope": "team",
  "lifecycle_status": "active",
  "forked_from": null,
  "forked_by": null,
  "source_ref": null,
  "source_path": null,
  "flow_yaml": "<contents of FLOW.yaml as a string>",
  "publish": false,
  "release": false,
  "base_version": null,
  "resource_version": 0
}
```
`resource_version` is **mandatory** (`0` for a brand-new flow_id; omitting it → `400 validation_error:
"resource_version is required"`). `Idempotency-Key` header is also mandatory (any UUID).

```bash
curl -X POST "http://localhost:8080/api/flows/gate-workbench-smoke-test-1/save" \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: $(uuidgen)" \
  -d @payload.json   # payload.json = the JSON body above
```

**IMPORTANT DISCREPANCY FOUND:** the on-disk `docs/aidlc/flows/gate-workbench-smoke-test/1.0/FLOW.yaml`
currently has `modifiable: true` on the `command-seed-changes` node's `produced_artifacts` entries (lines
131 and 136: `src/demo/Sample.java` and `input/questionnaire.json`). **This fails import validation** —
verified live by attempting to import a copy of this exact on-disk YAML under a throwaway flow_id
(`gate-workbench-smoke-test-1-verify`), which was rejected with:
`400 validation_error: "produced_artifacts modifiable=true is not supported for ai/command nodes:
command-seed-changes"`. The version actually stored in this stand's catalog (`gate-workbench-smoke-test-1`,
fetched via `GET /api/flows/gate-workbench-smoke-test-1`) does **NOT** have `modifiable` set on the command
node's `produced_artifacts` at all (only `scope`/`path`/`required`) — `modifiable` only appears on the
`human-input-review` node's `execution_context` entries, which is valid. **If Task 5 (or a fresh-stand setup
script) tries to import the on-disk FLOW.yaml as-is, it will fail** — the `modifiable: true`/`modifiable:
false` keys must be stripped from the `command-seed-changes` node's `produced_artifacts` list before
importing (they can stay on `execution_context` entries of `human_input`/`human_approval`/`ai` nodes).

**Critical UI caveat:** the flow's `status` is `draft` (never published). The **Run Launch page
(`/run-launch`) only lists flows where `flow.status === 'published'`** (see
`frontend/src/pages/RunLaunch.jsx` lines ~81-87: `publishedFlows = flowData.filter(flow => flow.status ===
'published' ...)`). Live-verified: opening the `Flow` select on `/run-launch` only offered
`team-restore-architecture-java-flow@1.0` (the one published flow) — **`gate-workbench-smoke-test-1@0.1` is
NOT selectable via the Run Launch UI dropdown.** Task 5 must launch this flow via direct API call (`POST
/api/runs` or `POST /api/projects/{projectId}/runs`), not via the Run Launch UI form.

---

## 2. Project/workspace requirements

**A pre-existing Project with a configured git workspace IS required** to launch any run (command node does
`git`-backed workspace bootstrap — see `RunWorkspaceBootstrap.java`). On this stand, two projects already
existed:
- `AiAdmin` (`b8378a2f-fec4-4a6d-adba-fa1f985e1d94`, repo `git@gitverse.ru:snape/ai-admin.git`, branch `master`)
- `Osiris` (`2620a358-b26d-483d-8bd9-3bda38640fd5`, repo `git@gitlab.com:okv-dev/osiris.git`, branch `main`)

Both were used successfully as the run's project (`project_id`) for this flow — the command node clones/uses
the project's configured repo workspace under `/tmp/workspace/{runId}`, and `command-seed-changes` writes
files there directly (no agent, no network calls needed beyond git clone of the target repo).

For Task 5, prefer reusing one of these existing projects via `GET /api/projects` and picking the first
`status: active` one, OR create a project first via `POST /api/projects` if none exist — the important
constraint is `repo_url` + `default_branch` must be a reachable git repo (local bare repo is fine; the runs
observed here only did **local** `publish_mode` — no push/PR — so the repo just needs to be clonable, it
does not need write access for this smoke flow).

Run creation requires (learned by trial/error against `POST /api/projects/{projectId}/runs`):
- Header `Idempotency-Key: <uuid>` — **mandatory**, else `400 validation_error: "Idempotency-Key is required"`.
- Body field `ai_session_mode` — **mandatory** even though this flow has no working AI happy-path node
  (`"isolated_attempt_sessions"` works fine).
- `flow_canonical_name` — must be the full canonical name incl. version, e.g.
  `"gate-workbench-smoke-test-1@0.1"` (NOT `@1.0`).
- `feature_request` — free text, becomes the run's `feature_request` field (also seeded into
  `input/questionnaire.json`'s context doc by the command node, though not used by validation).
- `publish_mode: "local"` — avoids any push/PR side effects; recommended for a hermetic E2E test.
- `debug_mode: true` — was used in the sample calls (also exposed as a `debug` badge in Run Console). Not
  strictly required but keeps the run out of "production" bookkeeping; harmless either way.
- `target_branch` — must be provided (e.g. `"main"`); matched project's `default_branch`.

**Working example (exact call that succeeded):**
```bash
IDK=$(uuidgen)
curl -s -X POST \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -H "Idempotency-Key: $IDK" \
  "http://localhost:8080/api/projects/2620a358-b26d-483d-8bd9-3bda38640fd5/runs" \
  -d '{
    "target_branch": "main",
    "flow_canonical_name": "gate-workbench-smoke-test-1@0.1",
    "feature_request": "spike-task4-e2e-notes",
    "publish_mode": "local",
    "ai_session_mode": "isolated_attempt_sessions",
    "debug_mode": true
  }'
```
Response: `201 Created`, `{"status":"ok","data":{"run_id": "<uuid>", "status":"created", ...}}`.

(The generic `POST /api/runs` endpoint also exists and takes `project_id` in the body instead of the path —
same required fields.)

---

## 3. Launch a run

**Confirmed: `command-seed-changes` runs WITHOUT any agent and completes in well under a second** (observed
`started_at`/`finished_at` ~200ms apart). It seeds `src/demo/Sample.java`, `docs/demo/notes.md`,
`docs/demo/diagram.mmd`, `docs/demo/schema.dbml`, `docs/demo/logo.svg`, `input/questionnaire.json`, and
immediately transitions `on_success` to `human-input-review`. By the time the create-run API call returns
(plus ~1s), `GET /api/runs/{runId}` already shows `status: "waiting_gate"`, `current_node_id:
"human-input-review"`.

**UI path (as admin, NOT a PRODUCT_OWNER):**
1. Log in (`admin`/`admin`) → lands on `/overview`.
2. Since the flow is a draft, do **NOT** use the `/run-launch` page (flow won't be in the dropdown). Instead
   launch via API (section 2) — Task 5's test can call the backend directly with `request.post` /
   `apiRequest`-equivalent from the Playwright test, using the same `authToken` bearer.
3. Navigate to the run: either
   - Overview page → "Recent Runs" list → click the row containing the new `run_id` (each list item is an
     `<li class="ant-list-item overview-list-item">` containing the run id text), which routes to
     `/run-console?runId=<runId>`, or
   - directly go to `/run-console?runId=<runId>`.
4. **Important role-based redirect** (`frontend/src/pages/RunConsole.jsx`): if the logged-in user
   `isProductOwner(user)` (has role `PRODUCT_OWNER`), it redirects to `/product-pipeline?runId=<runId>`
   instead. **admin has role `ADMIN`, not `PRODUCT_OWNER`, so admin stays on `/run-console?runId=<runId>`**
   which renders `RunDetailView` (the full graph/code/gate debugger view). Task 5 (using `admin`) should
   expect `/run-console?runId=...`, not `/product-pipeline`.
5. On `RunDetailView`, a **"Gate" tab auto-appears and auto-activates** next to "Graph"/"Code" tabs
   whenever `run.current_gate` is set and `shouldShowRunConsoleGate(run)` is true (see
   `RunDetailView.jsx` — `centerTab` state defaults to `'gate'` automatically once a gate opens, no click
   needed, though clicking the "Gate" tab label also works for a re-render/refresh case).

---

## 4. human_input gate: selectors

Reached automatically after run creation. In `RunDetailView`'s "Gate" tab (component
`frontend/src/components/run/HumanGatePanel.jsx` + `gate/GatePanel.jsx` + `gate/GateActionRail.jsx` — this
is the SAME component tree used by the standalone `/gate-input` route, since `HumanGate.jsx` just wraps
`HumanGatePanel`):

- Top summary bar shows: `"<N> files changed"`, `+<added>` / `-<removed>`, a status `Tag` reading
  **"Awaiting input"**, and action buttons: `Ask Agent`, **`Submit input`**, `Rework` (buttons are plain
  `<button>` elements with exact visible text — most robust selector is
  `page.getByRole('button', { name: 'Submit input' })`).
- Center-left: `Changes (<N>)` file list; each row is a changed file (`.gitignore`, `docs/demo/diagram.mmd`,
  `docs/demo/logo.svg`, `docs/demo/notes.md`, `docs/demo/schema.dbml`, `input/questionnaire.json`,
  `src/demo/Sample.java`). Clicking a row selects it and shows it on the right (with a `Форма`/`JSON` toggle
  for the questionnaire, since it is JSON with `"kind": "human-form"`; this is rendered by
  `HumanFormViewer.jsx`).
- The questionnaire form (`input/questionnaire.json`, the ONLY `required: true` editable artifact) renders
  as: a text input labelled "Release readiness questionnaire" heading, `textarea` for **"Change summary"**,
  radio group **"Risk level"** (`low`/`medium`/`high`, plain `<input type=radio>` under antd Radio, values
  exactly `low`/`medium`/`high`), checkbox group **"Affected areas"** (`backend`/`frontend`/`docs`), and a
  text input **"Reviewer"**.
- **Submit input is REJECTED (with a toast message) unless the required artifact was actually changed**:
  clicking "Submit input" without editing `input/questionnaire.json` shows an orange warning toast:
  `"Перед отправкой нужно изменить обязательные файлы: input/questionnaire.json"` ("You must change the
  required file(s) before submitting"). Task 5 MUST perform at least one field edit (e.g. fill the
  "Change summary" textarea, or pick a Risk level radio, or check an Affected area) before clicking Submit.
  A confirmation toast `"Правки применены. Нажмите «Submit input»"` appears once an edit is registered.
- Click **`Submit input`** button (top action rail) — no drawer/dialog, it submits immediately with the
  edited content (base64-encoded) via `POST /api/gates/{gateId}/submit-input`. On success: green toast
  **"Input submitted"**, and the panel auto-refreshes into the next gate.
- Concrete selectors used successfully in this spike (via raw DOM/JS, translate to Playwright locators):
  - Submit button: `button` with exact text `Submit input` → `getByRole('button', { name: 'Submit input' })`.
  - Textarea (Change summary): the sole `<textarea>` in the panel at that point →
    `locator('textarea').first()` (scope to the gate panel container to be safe, e.g. inside `.ant-card` /
    the panel with the file list, or scope by proximity to "Release readiness questionnaire" text).
  - Risk level "low" radio: `input[type=radio][value=low]`.
  - Affected areas checkbox (first = backend): `input[type=checkbox]` (nth 0).
  - Reviewer text input: the sole `<input type=text>` at that point.

**Note:** admin does **NOT** need to go through `/gates-inbox` to act on this gate. In fact — see next
section's important caveat — admin currently CANNOT see this gate in `/gates-inbox` at all (role mismatch),
but CAN still act on it via the Run Console "Gate" tab or by navigating straight to
`/gate-input?runId=<runId>&gateId=<gateId>&gateKind=human_input` (backend authorization
`requireGateRespond` explicitly allows platform operators — ADMIN/FLOW_CONFIGURATOR — to act on ANY gate
regardless of `assignee_role`; see `AuthorizationService.requireGateRespond` and the frontend's
`isGateWaitingForAnotherRole` computation in `frontend/src/components/run/gate/useGate.js` line ~67, which
is forced `false` for platform operators).

**API equivalent** (used successfully in this spike):
```bash
curl -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  "http://localhost:8080/api/gates/{gateId}/submit-input" \
  -d '{
    "expected_gate_version": 0,
    "artifacts": [
      {
        "artifact_key": "questionnaire",
        "path": "input/questionnaire.json",
        "scope": "run",
        "content_base64": "<base64 of the edited JSON>"
      }
    ],
    "comment": "Filled via API"
  }'
```
Response: `{"status":"ok","data":{"gate_id":"...","status":"submitted","resource_version":1,
"next_run_status":"running","transition":"on_submit"}}`. The run then immediately advances to the
`human-approval-review` node/gate (observed within ~1s).

---

## 5. human_approval gate: selectors

Reached right after `on_submit` transition. Same panel/component (`HumanGatePanel` /
`GateActionRail.jsx`), now with `isApproval = true`:

- Top action rail buttons: `Ask Agent`, **`Approve`**, `Rework`, `Human Takeover` (all plain `<button>`
  elements — `getByRole('button', { name: 'Approve' })`).
- Center panel switches to a diff viewer with tabs **Diff / Source / Side by side / Inline / Patch** (as
  described in the flow's `human_approval` instruction) plus a file list identical in shape to the
  human_input gate's file list (`Changes (<N>)`).
- Clicking **`Approve`** opens a right-side **Drawer** titled **"Approve Project Changes"** (verified via
  DOM: `.ant-drawer` with `.ant-drawer-title` text `"Approve Project Changes"`), containing:
  - Static text: "CURRENT ACTION" / "You are approving this human gate."
  - A `Comment` `<textarea>` (optional; fill with any string, e.g. `"LGTM"`).
  - A final **`Approve`** button in the drawer footer (`.ant-drawer button` with text `Approve` — there are
    now TWO buttons with text "Approve" on the page simultaneously: the rail trigger and the drawer's
    confirm button; scope the second one to `.ant-drawer` to disambiguate,
    e.g. `page.locator('.ant-drawer').getByRole('button', { name: 'Approve' })`).
- Clicking the drawer's **`Approve`** button calls `POST /api/gates/{gateId}/approve` and, on success,
  immediately advances the run to `terminal-done` and the run status becomes **`completed`**.

**API equivalent:**
```bash
curl -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  "http://localhost:8080/api/gates/{gateId}/approve" \
  -d '{"expected_gate_version": 0, "comment": "LGTM - approved"}'
```
Response: `{"status":"ok","data":{"gate_id":"...","status":"approved","resource_version":1,
"next_run_status":"running","transition":"on_approve"}}` — run then flips to `completed` /
`terminal-done` within ~1s.

---

## 6. How to read the final run status

- **Run Console header breadcrumb** (top bar): shows a status `Tag` right after the run id breadcrumb
  segment (e.g. `<run-id-prefix>...` followed by a colored tag). Observed values during the flow:
  `Waiting Gate` (orange) → ... → **`Completed`** (green) once `terminal-done` is reached.
- **Left "Run" info panel** inside Run Console: a `RUN STATUS` label with value tag, transitions from
  `Waiting Gate` to **`Completed`**; also `CURRENT NODE` becomes **`terminal-done`**, and `CURRENT GATE`
  becomes empty/`—` (no more open gate).
- **Execution Timeline panel** (right side of Run Console): lists all node executions bottom-to-top or
  top-to-bottom with per-node status chips; after approval it shows all 4 nodes
  (`command-seed-changes`, `human-input-review`, `human-approval-review`, `terminal-done`) each tagged
  **`Succeeded`** (the terminal node itself shows `Succeeded` too, distinct from the overall run's
  `Completed` tag).
- **Graph tab**: renders the flow graph with green checkmarks/highlighted borders on each completed node
  and the terminal node highlighted, once the run is done.
- **Overview page** ("Recent Runs" widget) and the **Runs list page** (`/run-console` with no `runId`, i.e.
  `RunListView`) both show a status tag column/badge per run row — value **`Completed`** (rendered via a
  shared `StatusTag` component that lower-cases/maps the backend's `status: "completed"` enum value).
- **API ground truth** (most reliable for assertions in Task 5):
  `GET /api/runs/{runId}` → `data.status === "completed"` AND `data.current_node_id === "terminal-done"`
  AND `data.finished_at` is non-null. Example observed response fields:
  ```json
  { "status": "completed", "current_node_id": "terminal-done",
    "finished_at": "2026-07-04T20:18:28.584156Z", "publish_status": "succeeded" }
  ```

---

## Appendix: pitfalls discovered in this spike (read before writing Suite B)

1. **`gate-workbench-smoke-test-1@0.1` is a DRAFT flow** on this stand — it will never appear in the
   `/run-launch` UI dropdown (published-only filter). Suite B must launch it via a direct API call from the
   test (using the same bearer token Playwright's `storageState.json`/`authToken` provides), then navigate
   the browser to `/run-console?runId=<runId>` to interact with gates.
2. **`/gates-inbox` will show ZERO items for `admin`** for gates whose `assignee_role` is `PRODUCT_OWNER`
   (both flow gates in this smoke flow use `PRODUCT_OWNER`/`TEAM_MEMBER` — human_input is
   `PRODUCT_OWNER`, human_approval had `assignee_role: TEAM_MEMBER` in the observed payload). This is because
   `RuntimeQueryService.findGateInbox` filters by exact role membership and does NOT special-case platform
   operators. Do not rely on `/gates-inbox` to locate/interact with the gate as `admin` — go straight to
   `/run-console?runId=...` (Gate tab auto-opens) or directly to `/gate-input`/`/gate-approval` with
   `runId`+`gateId` query params.
3. Backend authorization (`requireGateRespond`) DOES allow `admin` (platform operator) to act on any gate
   regardless of `assignee_role` — so the UI action buttons (Submit input / Approve) are fully enabled and
   functional for admin; only the Inbox *listing* is role-filtered, not the ability to act.
4. **`Submit input` silently no-ops with a warning toast** if the required artifact content wasn't actually
   changed from its seeded value — Task 5's test must perform a real edit (e.g. fill in the "Change
   summary" textarea or toggle a radio/checkbox) before clicking Submit, or assert on/handle the
   `"Перед отправкой нужно изменить обязательные файлы..."` toast.
5. Creating a run via API requires an `Idempotency-Key` header (any UUID) and `ai_session_mode` in the body,
   even though this flow's happy path never touches AI.
6. This stand runs Postgres (`docker compose -f deploy/compose.dev.yaml`), not H2 — state (flows, projects,
   prior runs) persists across backend restarts here. A genuinely fresh/CI H2 stand will NOT have the flow
   in its catalog nor any Project — Suite B setup will need to (a) import the flow via
   `POST /api/flows/{flowId}/save` (exact confirmed request body in section 1) and (b) create a Project with
   a valid/clonable git repo before a run can be launched.
7. **The on-disk `docs/aidlc/flows/gate-workbench-smoke-test/1.0/FLOW.yaml` will fail import as-is** — it
   has `modifiable: true` set on `command-seed-changes`'s `produced_artifacts` entries, which the backend
   rejects (`modifiable` is only valid on `execution_context` entries of human_input/human_approval/ai
   nodes, not on a command/ai node's own `produced_artifacts`). Confirmed live via a throwaway import
   attempt. Whoever imports this flow on a fresh stand must strip those two `modifiable:` keys from the
   `command-seed-changes` node first (or fix the source FLOW.yaml file itself, out of scope for this spike).
