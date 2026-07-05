# Suite C — RBAC gate inbox: Step-1 spike notes

Live stand used: backend on `:8080` (already running, PostgreSQL profile — persistent data from prior
Suite B runs) + `frontend && npm run preview` on `:4173` (started for this spike via the Preview MCP tool,
then stopped). Logged in as `admin` (fresh `POST /api/auth/login`, not the stale `storageState.json` token —
see §3, same field either way).

All findings below were confirmed with live `curl`/fetch calls against the running backend, plus one full UI
pass (create user → login → `/#/gates-inbox` → open gate → fill form → submit) via the Preview browser tool.

---

## 1. `team_id` source

**`GET /api/projects` (list) and `GET /api/projects/{projectId}` (single) both return `team_id` directly as
a top-level field** on the project object (`ProjectSummaryResponse`/`ProjectResponse`,
`@JsonProperty("team_id") UUID teamId`). No extra call needed.

Confirmed live:
```json
GET /api/projects  (as admin)
{
  "status": "ok",
  "data": [
    {
      "id": "86a3a1e4-488c-4c7c-b9ca-d76c38fadbc9",
      "name": "e2e-smoke-project",
      "team_id": "00000000-0000-0000-0000-000000000001",
      "team_name": "Default Team",
      "status": "active",
      ...
    }
  ]
}
```

**Why the smoke project's `team_id` is always `00000000-0000-0000-0000-000000000001` ("Default Team"):**
`suite-b-setup.js`'s `ensureProject` creates the project via `POST /api/projects` **without** a `team_id`
field in the request body. Backend (`AuthorizationService.resolveProjectTeamIdForCreate`, called from
`ProjectController`) resolves: for an ADMIN/FLOW_CONFIGURATOR caller with no `requestedTeamId`, it falls back
to `getDefaultTeam().getId()` — the seeded default team. So every project Suite B creates lands in the
Default Team, and that is exactly the `team_id` a PRODUCT_OWNER must be assigned to see its gates.

**Recommended fixture change:** extend `setupSmokeRun` to also return the project's `team_id`, fetched via
`GET /api/projects/{projectId}` right after `ensureProject` resolves the id (single extra call, cheap,
same shape as the list endpoint). Kept **backward compatible**: the returned object gained a `teamId` key,
existing `{ runId, flowCanonicalName }` destructuring in `flow-gate.spec.js` still works unchanged.

---

## 2. `POST /api/admin/users` — creating a PRODUCT_OWNER, and the idempotency gotcha

Request body matches `CreateUserRequest` (`username`, `display_name`, `password`, `roles`, `global_role`,
`team_role`, `team_id`). **Important, NOT obvious from the skeleton in the task brief:**

- `roles` must be **`null`**, not `[]`. Sending `"roles": []` (empty array, non-null) throws
  `400 validation_error: "At least one role is required"` — `UserManagementRestMapper.parseRoles` only
  skips validation when the whole `roles` field is `null` (`request.roles() == null ? null : parseRoles(...)`),
  an empty *array* still reaches `parseRoles` and fails. Since we want the role model driven entirely by
  `team_role`/`global_role` (not the legacy `roles` list), always send `roles: null`.
- `global_role: null` is fine for a plain PRODUCT_OWNER (no ADMIN/FLOW_CONFIGURATOR needed) — confirmed live,
  201 Created.
- `team_role` value must be the enum name uppercase: `"PRODUCT_OWNER"` (also `"TEAM_MEMBER"`) — matches
  `TeamRole` enum exactly, case-insensitive on the backend (`.trim().toUpperCase()` before `valueOf`), but use
  uppercase to be safe.
- `team_id` — plain UUID string, matches the project's `team_id` from §1.

**Confirmed working payload (201 Created):**
```json
POST /api/admin/users
{
  "username": "po-e2e",
  "display_name": "po-e2e",
  "password": "po-e2e-pass",
  "roles": null,
  "global_role": null,
  "team_role": "PRODUCT_OWNER",
  "team_id": "00000000-0000-0000-0000-000000000001"
}
```
Response: `{"status":"ok","data":{"id":"...","username":"po-e2e","global_role":null,"team_role":"PRODUCT_OWNER","team_id":"00000000-0000-0000-0000-000000000001","team_name":"Default Team","roles":["PRODUCT_OWNER"],"enabled":true,"created_at":"..."}}`.

**Idempotency (persistent dev stand, user already exists):** re-POSTing the same username returns
**`409 Conflict`**, body:
```json
{"status":"error","error":{"code":"conflict","message":"Username 'po-e2e' is already taken"}}
```
The message contains the word **"taken"**, NOT "exist"/"занят"/"duplicate" as the brief's skeleton regex
guessed (`/exist|занят|duplicate/i`). **`createUser` in `users.js` must match on `taken` too** (or just treat
any `409` as reuse — the `conflict` error code alone is a reliable enough signal here since the only way
`POST /api/admin/users` 409s is a duplicate username).

---

## 3. Auth token field — `POST /api/auth/login`

Confirmed live (both `admin` and `po-e2e`):
```json
POST /api/auth/login  { "username": "admin", "password": "admin" }
{
  "status": "ok",
  "data": {
    "token": "ac7068f4-712f-492b-9bc8-31b08557865b",
    "user": {
      "id": "...", "username": "admin", "role": "ADMIN",
      "globalRole": "ADMIN", "teamRole": null, "teamId": null, "teamName": null,
      "roles": ["ADMIN"]
    }
  },
  "meta": { "timestamp": "..." }
}
```
**Exact field: `data.token`** (top-level string inside the `{status, data}` envelope — every `/api/*`
response is wrapped by `ApiResponseBodyAdvice`, see `AuthResponse.java`/`ApiResponseBodyAdvice.java`). So in
`loginState`, use `(await res.json())?.data?.token` — the skeleton's fallback chain
`?.data?.token ?? ?.token` is fine, `data.token` is the one that actually matches; no need to also try the
bare `.token` fallback, but it's harmless to keep for defensiveness.

For `po-e2e` after `team_role: PRODUCT_OWNER` + matching `team_id`: `data.user.role === "PRODUCT_OWNER"`,
`data.user.teamRole === "PRODUCT_OWNER"`, `data.user.teamId` equals the project's team id.

---

## 4. `GET /api/gates/inbox` — response shape, and confirmed role-scoping

Also wrapped in the `{status, data}` envelope (same `ApiResponseBodyAdvice`, applies to **all** `/api/*`
paths regardless of controller). `data` is a **plain array** of `GateSummaryResponse`:
```json
{
  "status": "ok",
  "data": [
    {
      "gate_id": "3997afe6-4a1e-4fc7-9dc3-3a929e4b28d4",
      "run_id": "6efe7014-3980-4197-8a7a-29eba9a919cb",
      "node_execution_id": "60de1283-c2d0-4d83-b85b-c8d0124eb1b4",
      "node_id": "human-input-review",
      "gate_kind": "human_input",
      "status": "awaiting_input",
      "assignee_role": "PRODUCT_OWNER",
      "payload": { "...": "gate-kind-specific payload, includes git_changes/human_input_artifacts/user_instructions for human_input" },
      "opened_at": "2026-07-05T07:43:25.887155Z",
      "closed_at": null,
      "resource_version": 0
    }
  ],
  "meta": { "timestamp": "..." }
}
```
So a Playwright test reading via `request.get('/api/gates/inbox')` must do
`(await res.json())?.data` to get the array — **not** `?.data?.data` and not treat the top-level response as
the array itself.

**Role-scoping confirmed live, end to end** (fresh project + fresh run created via direct API calls,
separate from any pre-existing persistent-stand gates):
1. Created project `e2e-rbac-spike-project` (team_id = Default Team, same as §1).
2. Launched `gate-workbench-smoke-test-1@0.1` run → reached `waiting_gate` /
   `human-input-review` (`assignee_role: "PRODUCT_OWNER"`) within ~1s, same as documented in
   `flow-gate-notes.md`.
3. `GET /api/gates/inbox` as **`po-e2e`** (team_role `PRODUCT_OWNER`, team_id = Default Team) → **array
   contains this run's gate** (verified `data.some(g => g.run_id === runId) === true`).
4. `GET /api/gates/inbox` as **`admin`** → **array does NOT contain this run's gate** — in fact admin's
   inbox was completely empty (`length === 0`) on this stand, since admin has no `team_role` and
   `RuntimeQueryService.findGateInbox` (backend, `application/execution/service/`) filters strictly by
   `user.hasRoleName(gate.assigneeRole)`; admin's effective roles are `[ADMIN]`, which never matches
   `PRODUCT_OWNER`/`TEAM_MEMBER` gate `assignee_role`s. This matches `flow-gate-notes.md` §Appendix point 2
   (previously observed with pre-existing gates) but now reconfirmed with a controlled/isolated run+gate
   pair and asserting on that specific `run_id`, not just "inbox is empty".
5. Backend mechanism: `AuthorizationService.listAccessibleOpenGates` — non-platform-operator users are
   scoped further by `gateRepository.findByStatusInAndProjectTeamIdOrderByOpenedAtAsc(statuses,
   requireTeamId(user))` (i.e. project's `team_id` must equal user's `team_id`), **then**
   `findGateInbox` additionally filters by `user.hasRoleName(gate.getAssigneeRole())`. Both the team match
   AND the role match are required for a gate to appear in a user's inbox.

---

## 5. `/#/gates-inbox` UI selectors (`GatesInbox.jsx`)

- App uses HashRouter: navigate to `${baseURL}/#/gates-inbox`.
- Each gate row: `<tr class="gates-inbox-row gates-inbox-row-<gate_kind>">` (e.g.
  `gates-inbox-row-human_input`), inside an antd `<Table rowKey="gate_id">`. Robust Playwright locator:
  `page.locator('tr.gates-inbox-row').filter({ hasText: <projectName or run_id substring> })` — the row's
  first cell (`Queue`) renders `project_name` (bold) + `node_id` (mono) + `flow_canonical_name` on two lines;
  the `Run` column (only visible at `lg`+ breakpoint, `responsive: ['lg']`) shows the raw `run_id`. Since the
  spec's viewport is desktop-sized this column is visible, so filtering by `runId` substring works too —
  either works; filtering by the project name created in `beforeAll` (unique per test run) is the most
  robust since it's always visible regardless of viewport/responsive breakpoints.
- Clicking a row (`onRow.onClick`) navigates to
  `/#/gate-input?runId=<runId>&gateId=<gateId>&gateKind=human_input` for `human_input` gates (or
  `/#/gate-approval?...` for `human_approval`) — **no separate "open" button**, the whole `<tr>` is
  clickable (`style: { cursor: 'pointer' }` set via `onRow`).
- `/#/gate-input` renders the **same `HumanGatePanel`/`GateActionRail`** component tree already documented in
  `flow-gate-notes.md` §4 (this was re-confirmed live for `po-e2e`, identical selectors work):
  - File list row for the required artifact: a `<button>` whose text includes `input/questionnaire.json`.
  - Change-summary textarea: `page.locator('textarea').first()`.
  - Risk-level radio "low": **must click the `<label class="ant-radio-wrapper">` (or use Playwright's
    `page.getByRole('radio', ...).check()` / `.locator('input[type=radio][value=low]').check()`, which
    Playwright's `.check()` handles correctly via a real user-event click) — a raw
    `element.click()`/programmatic `dispatchEvent` on the underlying `<input type=radio>` via `preview_eval`
    did NOT register with the antd `Radio.Group`'s React state in this spike (toast still said "Required:
    Risk level" after a bare `.click()` on the input); clicking the wrapping `<label>` element (which is
    what a real Playwright `.check()`/`.click()` call does under the hood since it dispatches proper
    pointer events) worked. In the Playwright spec, prefer `page.locator('input[type=radio][value=low]').check()`
    (Playwright's `.check()` is a full pointer-event simulation, not a bare DOM `.click()`/`dispatchEvent`,
    so it does not have this problem — same pattern already used successfully in `flow-gate.spec.js` line 39).
  - Submit button: `page.getByRole('button', { name: 'Submit input' })`.
  - On success: green toast **"Input submitted"**, panel/breadcrumb transitions to show
    `current_node_id: "human-approval-review"` and the URL/breadcrumb shifts towards
    `/#/run-console?runId=...` (observed in this spike: after a successful submit, the app navigated to the
    Run Console view showing the Gate tab now on `human-approval-review` / `Awaiting Decision`). Ground
    truth for the assertion should be `GET /api/runs/{runId}` → `current_node_id === 'human-approval-review'`
    (or simply `current_gate.gate_kind === 'human_approval'`), same pattern as `flow-gate.spec.js`.

---

## Appendix: full live spike transcript summary (for traceability)

1. Fresh admin login → token `ac7068f4-...`.
2. `POST /api/admin/users` for `po-e2e` (`roles: null`, `team_role: PRODUCT_OWNER`,
   `team_id: 00000000-0000-0000-0000-000000000001`) → `201 Created`.
3. Re-POST same user → `409` `"Username 'po-e2e' is already taken"` (idempotency confirmed).
4. `POST /api/auth/login` for `po-e2e` → token, `user.role === "PRODUCT_OWNER"`.
5. Created a throwaway project (`e2e-rbac-spike-project`, local bare repo via
   `make-fixture-repo.sh`) + launched `gate-workbench-smoke-test-1@0.1` run → reached
   `waiting_gate`/`human-input-review` in ~1s.
6. `GET /api/gates/inbox` as `po-e2e` → gate for this `run_id` present (5 total gates in a shared
   persistent-stand inbox, all `human_input`, ours among them).
7. `GET /api/gates/inbox` as `admin` → **0 gates**, confirmed does not contain this `run_id`.
8. Live UI pass (Preview browser, `po-e2e` token in `localStorage`): navigated to `/#/gates-inbox`, saw the
   5-row table (including our project's row), clicked it → landed on
   `/#/gate-input?runId=...&gateId=...&gateKind=human_input`, filled the "Change summary" textarea (raw DOM
   `dispatchEvent` worked here — React textarea's `onChange` fired fine), clicked the "low" Risk level
   **label** element (raw `.click()` on the `<input>` itself did NOT register — see §5), clicked
   "Submit input" → green "Input submitted" toast, run advanced to `human-approval-review`/`awaiting_decision`
   confirmed via `GET /api/runs/{runId}`.

Throwaway artifacts from this spike (`e2e-rbac-spike-project` project + its run) are left on the persistent
stand — harmless, same pattern as other `e2e-smoke-project` leftovers already present. The `po-e2e` user
created during this spike is intentionally the SAME user the final `rbac-gate.spec.js` uses (matches the task
brief's `PO = { username: 'po-e2e', ... }`), so the idempotent `createUser` reuse path is exercised for real
the first time the actual spec runs after this spike.
