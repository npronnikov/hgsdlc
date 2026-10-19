# Final whole-branch review: human approval role review

Reviewed base `c45227398698d21986c66aa9b2ce9f567a9be7f9` through head `0e8cf5982345ed5c780dbe48a70d59d7041e22dc` (33 commits, 293 files). Current HEAD was independently checked. Review is read-only except this ignored report; no helpers, source edits, index/branch changes, or suite reruns.

## Scope and bounded passes

Authority: current OpenSpec proposal/design/all three delta specs/tasks, the saved October 6 design HTML, and the explicit user decisions recorded in the handoff. The superseded specialization/person-assignment plan is not implementation authority. The 54 checked tasks were assessed as requirements, not accepted solely because their checkboxes or producer reviews are green.

1. **Requirements and invariants:** exact roles versus general team capabilities; actor/slot identity; one review cycle; initial/final policies; immediate immutable comments; new launch marker; preserved input behavior; takeover phases; rollout boundaries.
2. **Identity, YAML, persistence and REST:** new role mapping and management, common capability checks, raw YAML/schema rejection, editor round-trip, migration/FKs/versions, lock ports/adapters, DTO mapping and command validation.
3. **Commands and ownership:** comment claim/insert/receipt, review start and reviewer verdicts, aggregate completion, transaction rollback, immutable acknowledgment replay, current access checks, and gate → cycle → slot ordering.
4. **Execution and runtime integration:** common final executor, workflow lock before DB guards, durable reservations, frozen instructions/checkpoints, Git reconciliation, transition/receipt atomicity, dispatch ownership, recovery/cancel/cleanup, takeover, launch/schedules/benchmark/status consumers, and markerless-run rejection.
5. **Frontend:** selected gate state, server permission predicates, request/selection epochs, uncertain-response replay, explicit 409 recovery, modal masking, real BASE/HEAD selection context, frozen snippets, historical rendering, final policy history, and remaining input path. A specific final check of the input path found I1 below.
6. **Tests and evidence:** focused assertion-level review of the new transaction/concurrency/fault and runtime integration tests, policy/default/parser checks, selected-gate tests, and real Chromium/Monaco browser harness. Existing task reviews were supporting evidence only. Large generated output/raw logs were verified through retained artifacts rather than repeatedly read in bulk.
7. **Docs and final triage:** product/flow-contract docs, rollout runbook, exact scenario names and execution references, prior minors, screenshot inspection, and the unchanged metadata parser failure.

Changed production sections were reviewed in logical bounded sections. Additional reads were limited to truncated sections or named integration risks, including Git commit reuse, startup recovery, finalization display, and the input redirect regression. This is not a claim that every generated HTML/log byte or every old fixture assertion received a line-by-line semantic review.

## Strengths

- Exact gate-role policy is separated from the broader own-team capabilities of DEV/QA/SA. Reviewer ownership is persisted by UUID, global roles do not acquire reviewer override, and reads do not claim slots.
- The implementation takes the difficult command boundaries seriously: mutation and completed receipt share a transaction; finalization has a durable intent; the common executor is guarded by the run lock; final transition and receipt completion are atomic. The fault tests inspect real H2 state, receipts, audit events, local Git HEAD/index and dispatch events rather than only mocking a success return.
- Initial Rework settings remain frozen across review, final assignee settings remain explicit, and server-side composition includes comments from before, during and after review in stable order. Rework tests also cover the staged-index restore edge.
- Selected approval history survives a later current gate or missing workspace. Comment drafts freeze repository/path/side/SHA/range/snippet, stale asynchronous responses are guarded, and masked-modal 409 recovery is exercised through ordinary browser clicks.
- Breaking compatibility is explicit and enforced: no old approval `allowed_roles` fallback, new launch marker required even before the run first reaches a gate, and additive migration/history-preserving rollout guidance. Validation evidence is portable and labels environment limitations.

## Issues

### Critical

None confirmed.

### Important

**I1 — Historical approval loading also keeps obsolete human-input forms actionable.**

- **Location:** `frontend/src/domains/runtime/gate/hooks/useGateRun.ts:203` (historical fallback and `setGate` at 209); callback wiring at `frontend/src/domains/runtime/gate/hooks/useGate.ts:31`, downstream input flags at `:135`, `frontend/src/domains/runtime/gate/ui/GateActionRail.tsx:180`, and `frontend/src/domains/runtime/gate/ui/GatePanel.tsx:263`.
- **Trigger:** open a saved URL for a completed/cancelled/reworked input gate, or refresh an input gate after another user closes it or the run moves to a later gate.
- **Observed code path:** before this branch, a missing/different `current_gate` invoked `onResolved` and returned. The new hook drops that callback and selects any historical gate from `/runs/{id}/gates`, including `human_input`. Only closed approval gates receive the new history handling. For input, `canUseRework`/`canRework` remain true, Submit is rendered solely from `isInput`, and the workbench remains buffered/editable. A failed changes read also leaves the already selected input gate in state. `submitInput` has artifact/content validation but no closed/current-gate guard.
- **Impact:** users can edit and attempt to submit an obsolete input form, receiving a server rejection instead of the prior resolution/navigation behavior. This is a regression of the binding human_input-preservation constraint, not a request to add input history. Backend validation still protects the transition; no accepted duplicate input transition or data-loss exploit was demonstrated.
- **Fix:** retain the historical selection/read-only behavior for human approval, restore the prior non-current input resolution behavior **and the `onResolved` forwarding from `useGate`**, and prevent an obsolete input from being published as editable state. Add a focused regression covering closed/non-current input (including an existing page refresh and the composed hook's callback), while keeping the existing historical approval test green. The current `useGateRun.selected.test.tsx` covers approval only.
- **Requirement:** OpenSpec design lines 151–155 scope historical selection to the new approval and preserve the input path; task 11.4 and the global preservation constraint apply.

### Minor

**M1 — Recovery scans completed historical cycles on every recovery pass.**

- **Location:** `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/GateReviewCycleJpaRepository.java:14`; `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationService.java:50`.
- `findUnanimousOutcomes` is based on cycle status alone. Closed unanimous cycles retain that status, so recovery loads them and enters the run lock before rejecting their already-closed gate. Work grows with history even when nothing is pending.
- This is a bounded performance concern, not a demonstrated duplicate-transition bug or measured startup incident. Filter candidates by unfinished/open gate state in the persistence query (and consider batching if needed), preserving the final guarded recheck. Historical closed-gate replay tests should remain unchanged.

**M2 — Aggregation tests emit finalization warnings caused by their minimal fixture.**

- **Location:** `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewDecisionTestBase.java:47`; its consumers in `GateReviewAggregationTest`.
- The fixture has a placeholder project repository and no real approval Git/revisit setup. Unanimous aggregation invokes the real finalizer, which catches missing repository/target prerequisites and logs pending-finalization warnings. These warnings are present in the retained final XML.
- Dedicated `GateReviewFinalizationTest` and runtime integration tests do exercise successful real local Git/finalization, so this does not invalidate the aggregation assertions. Still, unrelated warnings make a genuine failure harder to distinguish. Isolate/assert the finalization boundary for aggregation-only cases, or supply the needed fixture explicitly; do not merely suppress all warnings.

**M3 — Two acceptance screenshots do not show a settled diff.**

- **Location:** `e2e/ui-tests/gate-role-review.spec.ts:103` and `:135`; retained `final-mock-api.png` and `losing-qa-mock-api.png` under `docs/superpowers/plans/role-review-evidence/`.
- Both images were inspected and show `Loading...` in the diff pane. Their phase/role/ownership controls are usable evidence, but they are not evidence of final/losing-QA diff readiness.
- Add a deterministic Monaco/model readiness wait before these captures and refresh the affected images/manifests if stable full-screen appearance is needed. The other real Monaco interaction evidence keeps this an evidence-quality minor, not a proven production loading failure.

**M4 — A pending unanimous outcome still says it is waiting for reviewers.**

- **Location:** `frontend/src/domains/runtime/gate/ui/GateReviewPanel.tsx:51`.
- The waiting text depends only on `REVIEW_IN_PROGRESS`. When all slots have completed and `cycle.status` is `COMPLETED_UNANIMOUS`, an external-I/O failure can leave the gate in that phase while the saved outcome awaits application. This state is explicitly demonstrated by `GateReviewFinalizationTest.lastVerdictReceiptReplayFinishesPendingOutcomeOnceAndKeepsOriginalAcknowledgment`; the panel displays “Waiting for all reviewers” although no further reviewer decision can be made.
- The saved state, ownership and recovery remain correct, so this is a nonblocking status explanation defect. Restrict the waiting text to an in-progress cycle and show that the agreed outcome is awaiting application for a completed unanimous cycle; cover that rendering. Do not invite another vote or silently start a new request.

## Mandatory prior-minor disposition

Each item below was retained or resolved explicitly; a green final suite is not used to erase earlier evidence.

| Prior item | Independent disposition and action |
| --- | --- |
| Task 1: first full frontend run failed on AntD notification cleanup `NotFoundError`; affected/full retry passed | **Retained historical flake; cause unresolved.** Final evidence passes, and there is no basis to attribute a remaining feature failure to it. Preserve the first failure and investigate if it recurs; do not call the root cause fixed. |
| Task 1: Router future flags and disconnected useForm warnings | **Retained baseline warning noise.** No demonstrated role-review behavioral failure. Resolve in the relevant dependency/test-harness maintenance scope rather than hiding logs. |
| Task 3: deprecated Liquibase test API (`RuntimeLifecycleMigrationTest`); expected constraint/Hibernate warnings; JVM/ByteBuddy/CDS | **Retained, nonblocking test/tooling debt.** Migration/persistence assertions and final XML pass; intentional constraint failures are not failed migrations. Update deprecated test API separately, preserve intentional-failure assertions. |
| Tasks 4–6: compiler deprecation/unchecked, CDS and normal shutdown messages | **Retained baseline/tooling output.** No new runtime defect inferred from these messages. No claim of warning-free builds. |
| Task 7 M1: aggregation fixture warnings | **Still present; M2 above.** Actual finalization is covered independently; fixture warning quality remains open. |
| Task 7 M2: historical unanimous-cycle recovery scan | **Still present; M1 above.** No measured latency claim; the growing redundant work is real. |
| Task 8 M1: wording that all completed receipt replay can never dispatch | **Resolved in final evidence/interpretation.** Exact last-verdict acknowledgment replay can complete the *first pending* outcome after an initial fault. The combined test asserts original acknowledgment, one commit/transition/event, and no additional execution on later replay/recovery. Applied-finalization receipt replay does not dispatch again. |
| Task 8 M2: CDS output | **Retained benign tooling output**, not a functional acceptance criterion. |
| Task 9 M1: adjacent duplicate `execution_context` key | **Resolved.** Current runtime regression fixture has no adjacent duplicate key; the corrected fixtures are represented in final execution evidence. |
| Task 9 M2: weak scheduled JSON substring assertions | **Resolved.** Actual integration parses payload and compares `["QA","SA"]`, checks the assignee role and explicitly rejects personal `assignee_user_id`; scheduled launch is parameterized in that test. |
| Task 9 M3: CDS/Router/AntD/findDOMNode/chunk warnings | **Retained baseline/build-quality debt.** They do not establish a role-review defect; chunk-size optimization and dependency warnings remain separate follow-up work. |
| Task 10 M1: final Rework policy history omitted/used initial fields | **Resolved.** Final UI reads actual final `mode` and `session_policy_effective` separately from initial stored policies; backend/runtime and UI tests exercise final values. No new production gap is assigned to the earlier failed test fixture. |
| Task 10 M2: baseline warnings/chunks | **Retained**, as above; no warning-free claim. |
| Task 11: baseline warnings/circular-reference output | **Retained**, no additional feature defect established. Its earlier Important masked-modal refresh and nanosecond ordering defects are fixed in current code; real masked-modal clicks and independent read-failure recovery are covered in the browser harness. |
| Task 12 M1: final/losing-QA Loading captures | **Still present; M3 above.** The screenshots prove controls, not settled diff rendering. |
| Task 12 M2: `NO_COLOR`/`FORCE_COLOR` and other retained noise | **Retained harness/tooling output.** The final browser log reports three passing cases with no page errors; color warnings do not demonstrate a UI failure. |
| Task 12 M3: historical recovery scan/single-JVM boundary | **Scan remains M1; concurrency boundary remains explicit below.** Fault/replay coverage does not convert the implementation into distributed delivery. |
| Task 12 default-assignee evidence mapping correction `a4efc151` | **Resolved.** The map now cites the actual parser test with both assignment fields absent, plus the exact TEAM_MEMBER-vs-DEV policy test. Both named methods exist in final XML. No production default-role bug is inferred. |
| Preexisting `visual-form/1.1/metadata.yaml:6` malformed description | **Confirmed unchanged and not repaired by this branch.** Compared byte-for-byte to the base; the repository YAML parser reproduces `MISSING_CHAR` errors at lines 6–7. Strict catalog metadata import can fail. Kept as an explicit out-of-scope existing defect for controller ruling below, not silently declared resolved by product-doc generation. |

## Requirement and validation assessment

All twelve task groups were considered: (1) identity/access, (2) YAML/editor, (3) persistence, (4) final execution/takeover, (5) comments/receipts/instructions, (6) start, (7) verdict/aggregation/recovery, (8) API/history/permissions, (9) runtime consumers, (10) review UI, (11) Monaco/comments/input preservation, and (12) integration/docs/rollout. The 54-task checklist is structurally complete, but **I1 prevents acceptance of the input-preservation portion**. The pending-status wording M4 is a minor shortfall in explaining the durable pending state. No additional Critical/Important deviation was confirmed in the other groups.

Independent read-only artifact checks during this review:

- All **47** SHA256 manifest entries matched actual retained bytes.
- Parsed **286** suites from the full-backend XML archive: **2424 tests, 0 failures, 0 errors, 6 skipped**. Named Java mapping references, including the supporting default-role check, resolve to retained executions; parameterized mappings resolve to suites/display names and were checked against selected actual parameterized test bodies.
- The map contains exactly the **104** current spec scenario titles (20 access, 55 lifecycle, 29 comments), with no missing or extra scenario. The 25 original HTML acceptance rows and their final validation mapping were considered. Mapping is traceability, not evidence of every environment permutation.
- Verified local validation-document target links exist. The final retained frontend result is **1705 passed / 4 skipped**; retained typecheck, production build, docs tests (**10**), browser (**3**), e2e typecheck and strict OpenSpec checks pass. The validation report records the earlier corrected typecheck/browser harness failures rather than hiding them.
- Inspected actual final/losing-QA images and the browser source: mocked HTTP state, real Chromium/Monaco; normal masked-modal clicks, failed state/comments recovery reads, retained draft, no automatic POST, and deliberate save after recovery.
- Current range `git diff --check c4522739..0e8cf598` passed. No broad tests were rerun against unchanged code for this review. Full-suite evidence is retained execution evidence, not a new invocation by this reviewer.

The existing green tests do not cover I1's non-current human_input selection. Add that focused regression before relying on the final full-suite result for the corrected branch.

## Recommendations

Fix I1 before merge. M1–M4 are nonblocking and need explicit controller disposition; if included in the permitted final wave, send the complete list to one worker and perform one scoped rereview. Preserve the historical approval behavior and backend receipt/execution boundaries while fixing input resolution. Do not rerun broad unchanged suites or redesign identity/recovery to address unrelated warning output.

## Declined to judge

These are the behaviors considered and set aside from this branch's merge-blocking implementation judgment. Each requires controller adjudication; none is an assertion that the behavior is safe or already verified.

1. **Distributed/multiple-JVM exactly-once execution and production PostgreSQL lock/CAS behavior.** The implementation uses a local run lock and the retained transaction/concurrency evidence uses H2. Distributed execution and live PostgreSQL validation are outside this change's stated acceptance boundary; cost if that assumption changes is concurrent external side effects or different database-lock behavior.
2. **Automatic delivery after process death between committed transition and dispatcher invocation.** There is no outbox. Existing restart recovery marks RUNNING as CRASHED and requires recovery; fault injection after commit is not a real process-kill delivery test. No guarantee of automatic continuation is approved here.
3. **Live SCM, external AI/session backends, corporate infrastructure, target deployment, and a browser connected to the live backend.** Evidence is local Git/H2 plus a separate mocked-API Chromium/Monaco run. Those checks do not prove external credentials, network/repository providers, live model session behavior or a deployed end-to-end environment.
4. **External edits to repository files/index/HEAD made outside application workflow locks, or manual DB corruption.** Application command races, frozen-checkpoint mismatch and staged-index restoration were reviewed; OS-level external writers and arbitrary persisted-data tampering are not synchronized or established as supported. Cost if relied on is an invalidated checkpoint/Git assumption requiring manual recovery.
5. **Mid-request administrative revocation of a previously loaded User principal.** Services recheck supplied actor policy/access inside guarded operations and future requests reload authentication. This review does not claim a fresh user-row read at every inner lock boundary; immediate revocation during an already running request was not an explicit acceptance guarantee.
6. **Full immutable reconstruction of uncommitted source from a comment's SHA, or treating a client-supplied snippet as an attested repository blob.** The agreed contract stores a frozen user selection, validates repository/SHA/path/range inputs, and honestly treats changed context as historical. Server validation of all selected text against an immutable full workspace would be a different feature; a snippet must not be interpreted as a trusted whole-file snapshot.
7. **Expanding the human_input role editor/UX to every new exact role, or introducing historical input editing.** Input contract preservation is required and I1 is therefore flagged. Additional input-role UI options/history design were not part of this approval feature; absence of that expansion is not treated as a missing approval feature.
8. **General Router/AntD/ByteBuddy/CDS/compiler/build-chunk warning remediation and root-cause elimination of the earlier AntD notification flake.** Retained evidence is acknowledged above; unchanged successful reruns do not diagnose the original flake. No concrete feature defect was established from the warning classes.
9. **Repair of the unchanged malformed human_input catalog metadata at `docs/aidlc/flows/visual-form/1.1/metadata.yaml:6`.** Actual parser failure is confirmed. It can break strict catalog import and should be tracked separately; changing that independent fixture was not necessary to implement approval role review, and successful product-doc generation does not absolve it.
10. **Cases skipped by the retained full suites and untested platform-native behavior.** The six backend skips and four frontend skips are not passes; platform/DB-specific and native-process/filesystem behavior beyond the recorded exercised cases remains unverified.
11. **Large-history recovery latency, comment volume limits, and browser bundle-size budgets.** The actual unfiltered scan is reported as M1. No scale/load measurements or new numerical performance budget were supplied, so I do not invent a demonstrated outage or performance acceptance result.
12. **Migration/rollback execution, old active-run inventory, manual flow republishing, publication, merge, deployment, OpenSpec sync/archive.** The runbook explains the intentional breaking contract and additive migration. These are separately authorized operational actions; review does not prove they have been performed or approve a production rollout without following the runbook.

## Assessment

**Spec Compliance: Not yet complete — one Important input-preservation regression (I1).** The core approval role-review lifecycle and durable execution design are implemented with substantial evidence; the shared frontend history change exceeds the approved approval-only scope.

**Ready to merge? With fixes.** Restore the previous non-current human_input behavior and add the focused regression while retaining approval history. The four Minor findings and explicitly retained prior issues do not independently block merge, but must receive recorded controller disposition; live/distributed guarantees remain outside the evidence.
