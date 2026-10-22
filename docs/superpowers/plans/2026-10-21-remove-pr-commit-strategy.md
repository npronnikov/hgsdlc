# Remove PR Commit Strategy Implementation Plan

> **For agentic workers:** Execute the tasks in order. Each task has a concrete verification gate. Do not change Git author identity as part of this plan.

**Goal:** Remove `pr_commit_strategy` from the live product contract and publish PR branches without the application's forced squash and without its empty marker commit. The Git host will decide how a PR is merged.

**Architecture:** A PR run keeps its existing work branch and commits. Publication stages remaining work, commits it only if there is anything to commit, pushes the work branch, and opens the PR. The publish SHA becomes the work branch head. The strategy field disappears from run creation, schedules, stored entities, responses, webhooks, and UI. Historical migrations and audit records remain immutable; old launch snapshots remain readable.

**Tech Stack:** Java 21, Spring Boot, JPA, Liquibase, JUnit 5, React, TypeScript, Vitest.

---

## Scope and decisions

- There is one PR publication behavior: preserve the work branch history. The app no longer offers or accepts a merge strategy.
- Drop the final `git commit --allow-empty`. Publication stages work, checks `git status --porcelain`, and commits only when something is staged; the publish SHA is then `git rev-parse HEAD`, which is the work branch head whether or not a new commit was made. `GateApproveCommitService` already uses this clean-tree-reuse pattern (`git status --porcelain` → reuse `rev-parse --verify HEAD` instead of committing), so this is an existing convention, not a new one.
- Removing the marker also removes the need for the old idempotency trick. `reset --soft` + `--allow-empty` made a retry collapse to a single commit; a conditional commit is idempotent on its own, because a retry over a clean tree creates nothing and resolves the same HEAD. Without both, a retry would instead stack duplicate empty commits — so the two removals must land together, in this one task.
- This applies to every publish mode, not only PR: `createFinalCommit` is shared, so `local`, `branch`, and `direct_push` also stop producing a marker commit when there is nothing to commit.
- Consequence to accept deliberately: the project's `publish_commit_message` template is now applied only when uncommitted work exists. The PR title and body templates are unaffected. A run whose work was already committed by gates publishes with no publication commit of its own.
- Consequence to guard: a PR run whose work branch head equals the target branch head with a clean tree would open a PR with zero commits, which SCM hosts reject. Publication must fail that case itself with a dedicated `NO_CHANGES_TO_PUBLISH` code instead of surfacing a provider-specific PR-creation error.
- This plan does **not** set the gate approver as Git author. Gate commits and the final commit still use the configured technical Git identity until that separate change is implemented.
- Existing `runs.launch_params_json` can contain `prCommitStrategy`. Ignore that legacy property when reading snapshots. Existing audit JSON and old Liquibase changesets are historical data and must not be rewritten.
- The updated frontend no longer sends `pr_commit_strategy` to the internal run or schedule APIs. No compatibility behavior is required for an old frontend during this full release.
- The external `POST /api/external/v1/runs/launch` API rejects every unknown top-level request field with HTTP 400, including `pr_commit_strategy` with an explicit `null`. All such errors use `validation_error` and the same field-specific message template, `Unsupported request field: <name>`. Malformed JSON keeps the generic bad-request message; other request validation keeps its existing diagnostics.
- The release replaces every backend instance together. The new Liquibase changeset may drop the two columns in that release; no mixed-version rollout path is required.
- A PR run created before the release but published afterward uses the new no-squash behavior. This is intentional.

## File map

| Area | Files and responsibility |
| --- | --- |
| PR publishing | `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java` — stop collapsing the work branch, stop creating an empty marker commit, and add the `NO_CHANGES_TO_PUBLISH` guard. |
| Domain and storage | `backend/src/main/java/ru/hgd/sdlc/domain/execution/{PrCommitStrategy,RunEntity,RunScheduleEntity}.java`; new Liquibase changeset and `db.changelog-master.yaml` — remove the enum and stored columns. |
| Run creation and replay | `CreateRunCommand`, `CreateRunValidator`, `RunLifecycleService`, `RunStateTxService`, `RunLaunchSnapshot`, `RunLaunchParams`, `RunLaunchParamsService` — remove the strategy while preserving old snapshot reads. |
| Schedules | `CreateRunScheduleCommand`, `RunScheduleService`, `RunScheduleController`, `RunScheduleRestMapper` — remove the field from creation, storage, response, and scheduled launch. |
| API and events | `RuntimeController`, `RuntimeRestMapper`, `ExternalRuntimeController`, `HookDispatchService` — remove request, response, and outbound webhook fields. Incoming `/api/webhooks/in/{name}` has no strategy field and needs no change. |
| Frontend | `frontend/src/domains/runtime/{run-launch,schedule,run-detail}` and `frontend/src/shared/i18n/locales/{ru,en}.json` — remove strategy controls, defaults, payloads, types, and display. |
| Guidance | `docs/user-guide/reference/api-and-webhooks.md`, `backend/src/main/resources/assistant/skills/{run-publish-codes,run-actions-and-symptoms}.md`, `docs/spec/execution/run_schedule/design.md`, `notifications/{README.md,server.py,test_server.py}` — describe preserved PR history and remove obsolete parameter, column, payload, and error guidance. (`assistant/skills/schedule.md` has no strategy reference and needs no edit.) |

## Tasks

### Task 1 — Lock down the desired PR history (medium)

**Files:** `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`; new `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceGitHistoryIntegrationTest.java`. Both tests are required, not optional: `RunPublishServiceTest` mocks `ProcessExecutionPort`, so no Git process ever runs in it and command capture alone cannot prove history preservation.

- [ ] In `RunPublishServiceTest`, add a PR publication test that captures the Git commands and asserts that no `reset --soft` is issued and that `final_add`, `final_commit`, and `final_rev_parse` still are. This pins the command sequence.
- [ ] Add the Git integration test with a real process adapter. Model it on the existing `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitServiceGitIntegrationTest.java`, which already wires the real `DefaultProcessExecutionAdapter` against a `@TempDir` Git repository and shells out through `ProcessBuilder` for setup and assertions. Build target commit A plus work branch commits B and C, publish, and assert on `git log --format=%H target..work` that B and C are both still reachable from the work branch head.
- [ ] Cover four cases in the Git integration test, since the marker commit disappears along with the squash:
  - **Dirty worktree:** B and C survive and one new publication commit sits on top of C. `git rev-list --count target..work` is 3.
  - **Clean worktree:** no new commit is created, the count stays 2, and the returned publish SHA equals C. Assert on the SHA, not only on the command list — a skipped commit must still produce a usable SHA.
  - **Retry over a clean worktree:** publishing twice creates no second commit and returns the same SHA both times. This is the assertion that pins the new idempotency, which previously came from `reset --soft` plus `--allow-empty`.
  - **Nothing to publish:** work branch head equals the target head with a clean tree. Publication fails with `NO_CHANGES_TO_PUBLISH` and opens no PR.
- [ ] Run `cd backend && ./gradlew test --tests 'ru.hgd.sdlc.runtime.application.RunPublishServiceTest' --tests 'ru.hgd.sdlc.runtime.application.RunPublishServiceGitHistoryIntegrationTest'`. The new ancestry assertion must fail under the current implementation; if it passes before Task 2, the test is not exercising the real publish path.

**Acceptance:** The ancestry assertion runs against a real Git repository and makes the difference between preserved history and the current squash observable. The clean-worktree and retry cases fail under the current implementation because it always commits.

### Task 2 — Change the publish path (medium)

**File:** `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`.

- [ ] Remove the `boolean squash = run.getPublishMode() == RunPublishMode.PR` branch and `UNSUPPORTED_PR_COMMIT_STRATEGY` guard from `createFinalCommits`, and drop the `squash` argument from `createFinalCommit`.
- [ ] Add a `gitStatusCommand(run, root)` helper that mirrors the existing `gitAddAllCommand(run, root)` exactly, including the `:(top,exclude).hgsdlc/**` pathspec applied when `root` equals the run workspace root. The two pathspecs must match: if status counted files that add excludes, a clean tree would be reported dirty and the commit would fail with nothing staged.
- [ ] Rework `createFinalCommit` so it stages, then commits only when there is something staged:

```java
private String createFinalCommit(
        RunEntity run,
        RunRepositoryWorkspace repository,
        ProjectPublicationTemplatesResult templates
) {
    // final_add: unchanged, gitAddAllCommand(run, root).
    // final_status: git status --porcelain via the new gitStatusCommand(run, root).
    //   TextUtil.trimToNull(stdout) == null  -> clean, skip the commit entirely.
    // final_commit: only when dirty, and WITHOUT --allow-empty.
    //   Keep --file writePublishCommitMessage(...); only render the message when committing.
    // final_rev_parse: unchanged, runs in both branches and supplies the publish SHA.
    //   Keep the FINAL_COMMIT_SHA_MISSING guard on an unresolvable HEAD.
}
```

Use `runGitOrThrow(run, root, "final_status", ...)` for the status call so a failing `git status` still maps to `PUBLISH_STEP_FAILED` like the other steps.
- [ ] Add the empty-PR guard. For `RunPublishMode.PR` only, when no commit was created and the resolved head equals the per-repository target branch head (`git rev-parse <repository.targetBranch()>`), throw `new PublishException("commit", "NO_CHANGES_TO_PUBLISH", "Work branch has no commits to publish")`. Use the per-repo target branch, not the run-level one — `repositoryBranchOverrides` can differ per repository in a multirepo run. Leave `local`, `branch`, and `direct_push` alone: for them an unchanged branch is a harmless no-op, not a failure.
- [ ] Leave the already-SUCCEEDED short circuit in `createFinalCommits` as it is. It still returns the stored `publish_commit_sha` before any Git call, and the conditional commit now makes the slower path idempotent too.
- [ ] Fix the two existing publication-template tests in `RunPublishServiceTest`: `finalCommitUsesProjectTemplateWithStepSummary` and `finalCommitUsesMessageFileForMultilinePublishTemplate` locate the commit command with `command.contains("commit") && command.contains("--allow-empty")` followed by `.orElseThrow()` (~lines 742 and 807), so they throw as soon as the flag is gone. Drop the `--allow-empty` term and keep matching on `"commit"`.
- [ ] Know how the mock interacts with the new status check before writing mocked tests. The shared `ok()` helper (~line 1332) returns stdout `"ok"`, so a blanket `thenReturn(ok())` or a fall-through `return ok()` makes `final_status` report a dirty tree and existing mocked tests keep committing unchanged. A mocked test that needs the **clean** path must stub the status command explicitly with empty stdout; otherwise it silently exercises the dirty path. This is why the clean, retry, and nothing-to-publish cases from Task 1 belong in the real-Git test, where the worktree state is genuine.
- [ ] Run the tests from Task 1 and confirm all four cases pass. Check that `branch`, `direct_push`, and `local` publication tests still pass — they lose their marker commit as well, so any test asserting a commit count needs updating.

**Acceptance:** The PR head retains every preexisting work branch commit, publication creates no empty commit, publishing twice over a clean tree yields the same SHA with no extra commit, and a work branch with nothing to publish fails as `NO_CHANGES_TO_PUBLISH`.

### Task 3 — Remove strategy from backend models and ingress (medium)

**Files:**

- `backend/src/main/java/ru/hgd/sdlc/domain/execution/PrCommitStrategy.java` — delete.
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/{RunEntity,RunScheduleEntity}.java` — remove the field and JPA mapping.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/{CreateRunCommand,CreateRunScheduleCommand}.java` — remove record components and overload arguments.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/{CreateRunValidator,RunLaunchSnapshot}.java` — remove strategy validation and snapshot component; read old JSON with the application's usual Jackson settings.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/result/RunLaunchParams.java` — remove component and constructor argument.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/{RunLifecycleService,RunLaunchParamsService,RunScheduleService}.java` — stop resolving, storing, replaying, and forwarding the field.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java` — remove new audit payload entry.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/{RuntimeController,RuntimeRestMapper,RunScheduleController,RunScheduleRestMapper}.java` — remove field from request/response records and mappings.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java` — remove external launch request field and command argument.
- `backend/src/main/java/ru/hgd/sdlc/application/webhook/service/HookDispatchService.java` — remove outbound payload field.
- `backend/src/main/java/ru/hgd/sdlc/application/benchmark/{eval/BenchJudgeService,suite/BenchDispatchJob}.java` — update `CreateRunCommand` construction after its signature changes.

- [ ] First update the test classes below. The first four break at compile time the moment the record component, the enum, or the entity field disappears, so they are not optional cleanup — the module will not build without them.

| Test class | Why it breaks |
| --- | --- |
| `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java` | 17 `new CreateRunCommand(...)` call sites across the file. |
| `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java` | several `new CreateRunCommand(...)` call sites. |
| `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java` | imports `PrCommitStrategy`, stubs `createRunValidator.resolvePrCommitStrategy(...)` (~lines 61-62), and passes `"squash"` into `CreateRunScheduleCommand` (~line 123). Drop the stub together with the method. |
| `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleRuntimeIntegrationTest.java` | `.prCommitStrategy(null)` in the `RunScheduleEntity` builder (~line 190). |
| `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java` | `launchParamsReturnsPrCommitStrategy` (~lines 656-685) sends and asserts the field; delete the test or repurpose it to assert the field is absent. |
| `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java` | `createPrRunViaApi` sends `"pr_commit_strategy", "squash"` in the `POST /api/runs` body (~line 1805). |
| `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLaunchParamsServiceTest.java` | launch params assertions and snapshot fixtures. |
| `backend/src/test/java/ru/hgd/sdlc/runtime/WebhookControllerTest.java` | already asserts `payload.prCommitStrategy` does not exist (~line 325). Keep it as the outbound-webhook regression. |

- [ ] Assert that the new launch, project launch, external launch, schedule create/update/fire, launch params, and outbound webhook JSON omits `pr_commit_strategy` and `prCommitStrategy`.
- [ ] Add a launch-params test for an old `launch_params_json` containing `prCommitStrategy`. Make the assertion prove the snapshot path was taken: `RunLaunchParamsService.buildLaunchParams` catches any `RuntimeException` from parsing and falls back to `reconstruct(run, runId)`, so a test that only checks "the other fields are populated" passes even when snapshot parsing is broken. Store a snapshot value that differs from the entity — for example a distinctive `featureRequest` — and assert the snapshot value wins. Use the injected Spring `ObjectMapper`, whose usual setting ignores unknown properties, without a special annotation or strict reader for this snapshot.
- [ ] Regenerate the baseline snapshots. `RuntimeBaselineSnapshotTest` compares REST responses byte for byte against `backend/src/test/resources/runtime/baseline/`, and four files carry the field: `runs-get-waiting.json` (~line 199), `runs-get-completed.json` (~line 152), `runs-list-waiting.json` (~line 72), and `runs-audit.json` (~line 15, the `run_created` payload that this task stops writing). Run `cd backend && ./gradlew test -Druntime.snapshot.update=true --tests 'ru.hgd.sdlc.runtime.RuntimeBaselineSnapshotTest'` and review the diff — it must contain only the removed key. These are regenerated test fixtures, not production history; the rule about never rewriting audit records applies to stored `audit_log` rows and applied changesets, not to this baseline.
- [ ] In `backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java`, assert the actual REST response for `"pr_commit_strategy":"squash"`, `"pr_commit_strategy":null`, and an unrelated unknown top-level field. All must return HTTP 400, `validation_error`, the same field-specific message template, and create no run. Assert that malformed JSON still gets the generic 400 message.
- [ ] Remove the field through the listed types and call sites. Keep publish mode validation; only strategy validation disappears. Use a scoped Jackson `@JsonAnySetter` on `ExternalRuntimeController.ExternalLaunchRequest` to reject every unknown top-level field. `GateReviewController.DecisionRequest` provides an existing `@JsonAnySetter` pattern:

```java
@JsonAnySetter
public void rejectUnknownField(String name, Object value) {
    throw new UnsupportedRequestFieldException(name);
}
```

Make `UnsupportedRequestFieldException` a controller-local subtype of `ValidationException` with the `Unsupported request field: <name>` message. Verify the actual Spring MVC response: Jackson wraps the setter's exception in `HttpMessageNotReadableException`. Add a handler scoped to this controller that unwraps this specific cause type and returns its message as `validation_error`; keep a generic message for malformed JSON and unrelated deserialization failures. Do not echo arbitrary Jackson exception text. Remove the field from internal run and schedule request DTOs without a legacy-field guard; the new frontend sends the updated contract.
- [ ] Run `cd backend && ./gradlew compileJava compileTestJava` first — a clean test compile is the gate that proves every call site in the table above was found. Then run `./gradlew test --tests 'ru.hgd.sdlc.runtime.RuntimeControllerTest' --tests 'ru.hgd.sdlc.runtime.ExternalRuntimeControllerTest' --tests 'ru.hgd.sdlc.runtime.application.RunLaunchParamsServiceTest' --tests 'ru.hgd.sdlc.runtime.application.RunScheduleServiceTest' --tests 'ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest' --tests 'ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest' --tests 'ru.hgd.sdlc.runtime.RunScheduleRuntimeIntegrationTest' --tests 'ru.hgd.sdlc.runtime.WebhookControllerTest' --tests 'ru.hgd.sdlc.runtime.RuntimeBaselineSnapshotTest' --tests 'ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest'`.

**Acceptance:** Backend main and test sources compile with no `PrCommitStrategy` type; new run, schedule, and webhook payloads omit the field; the external launch API returns a field-specific HTTP 400 for every unknown top-level field, including the removed field; old launch snapshots are readable through the snapshot path; the regenerated baselines differ only by the removed key.

### Task 4 — Remove strategy from frontend and documentation (medium)

**Files:** `frontend/src/domains/runtime/run-launch/{api/runLaunchApi.ts,hooks/useRunLaunchActions.ts,hooks/useRunLaunchForm.ts,hooks/useRunLaunchPrefill.ts,model/types.ts,ui/ParamsSection.tsx}`, `frontend/src/domains/runtime/schedule/{api/schedulesApi.ts,hooks/useScheduleForm.ts,model/types.ts,ui/ScheduleFormSection.tsx}`, `frontend/src/domains/runtime/run-detail/{model/types.ts,ui/PublishPipeline.tsx}`, `frontend/src/shared/i18n/locales/{ru,en}.json`, and the guidance files in the file map.

- [ ] Remove the strategy selector, form value, fallback `'squash'`, request serialization, launch prefill, schedule editing, run detail display, and unused translations.
- [ ] Update `schedulesApi.test.ts`, `useRunLaunchPrefill.test.tsx`, `useRunLaunchPrefill.composed.test.tsx`, and any form tests to verify that `publish_mode: 'pr'` sends no strategy field and that saved schedules can still be edited and triggered.
- [ ] Update the external API reference and assistant guidance. Explain that PR publishing preserves work branch commits and that the Git host's merge method determines final history. Specifically: remove the `pr_commit_strategy` parameter from `api-and-webhooks.md` and document the strict top-level request fields, common `validation_error` response, and breaking change; drop the `UNSUPPORTED_PR_COMMIT_STRATEGY` row and its two cross-references from `run-publish-codes.md`, replace them with a `NO_CHANGES_TO_PUBLISH` row (also a logical block needing a re-launch, so it belongs in the same two cross-reference lines), and in the `PUBLISH_STEP_FAILED` op list in that file replace `final_soft_reset` with `final_status`; drop the `pr_commit_strategy!=squash` clause from the 400-validation row in `run-actions-and-symptoms.md` (~line 97).
- [ ] Update the remaining live documentation surfaces so the Task 6 search comes back clean: the `pr_commit_strategy` column row in `docs/spec/execution/run_schedule/design.md` (~line 41), and the outbound-payload documentation and fixtures in `notifications/README.md` (~line 158), `notifications/server.py` (~line 243, the `prCommitStrategy` field comment), and `notifications/test_server.py` (~lines 157, 469, 498, sample payloads). The adapter already tolerates a missing field, so this is documentation and fixture accuracy, not a behavior change.
- [ ] Run `cd frontend && npm run typecheck && npm test && npm run build`.

**Acceptance:** The UI has no strategy control or display, and neither launch nor schedule requests contain the removed field.

### Task 5 — Retire database columns and verify migration (medium)

**Files:** new `backend/src/main/resources/db/changelog/107-remove-pr-commit-strategy.sql` (confirm `107` is unused when implementing), `backend/src/main/resources/db/changelog/db.changelog-master.yaml`, migration tests if the repository has a suitable database migration test.

- [ ] Add a new Liquibase changeset; do not edit `033-runtime-finalize.sql` or `060-run-schedules.sql` because they are applied history:

```sql
--liquibase formatted sql

--changeset hgd:107-remove-pr-commit-strategy-runs
ALTER TABLE runs DROP COLUMN IF EXISTS pr_commit_strategy;

--changeset hgd:107-remove-pr-commit-strategy-schedules
ALTER TABLE run_schedules DROP COLUMN IF EXISTS pr_commit_strategy;
```

Three style rules, all taken from the repository rather than invented: the headers are `--liquibase formatted sql` and `--changeset hgd:NNN-description` with no space after the dashes, per CLAUDE.md and `106-project-publication-templates.sql`; each `DROP COLUMN` gets its own changeset, per `082-drop-run-publish-detail-mirror.sql`, so a partial failure does not strand a half-applied changeset; and `IF EXISTS` follows `037`, `072`, and `082`, which keeps the changeset replayable instead of failing hard on a database where a column is already absent. H2 in PostgreSQL mode accepts `DROP COLUMN IF EXISTS` — those three changesets already run against it in the test profile.
- [ ] Confirm the schedule table name from `060-run-schedules.sql` before writing the final SQL. Register the new changeset after the current last include.
- [ ] Apply the migration against the embedded test database and a copy of data containing existing `SQUASH` values. Confirm runs and schedules still load and old `launch_params_json` is readable.
- [ ] Include this migration in the single full-backend release. Stop the previous backend before starting the release that drops the columns.

**Acceptance:** Fresh and upgraded databases start successfully; historical runs and schedules remain readable.

### Task 6 — Final verification (low)

- [ ] Run `cd backend && ./gradlew test` and `cd frontend && npm run typecheck && npm test && npm run build`.
- [ ] Search every live surface, including the resource-bundled assistant skills, the spec docs, and the notification adapter:

```bash
rg -n 'PrCommitStrategy|prCommitStrategy|pr_commit_strategy|final_soft_reset' \
  backend/src/main/java backend/src/main/resources frontend/src \
  docs/spec docs/user-guide notifications \
  -g '!**/db/changelog/**'
```

Expect a brief breaking-change note in `docs/user-guide/reference/api-and-webhooks.md`; the external controller now rejects all unknown top-level fields without naming the removed field. Anything under `backend/src/main/resources/assistant/skills/`, `docs/spec/`, or `notifications/` is a leftover from Task 4. The `db/changelog` exclusion is deliberate — `033-runtime-finalize.sql` is applied history and keeps the old name. Audit rows, archived docs, and historical test fixtures may also still contain it.
- [ ] In a test repository, launch a PR run with at least two commits, publish, inspect `git log target..work`, and open the PR. Verify the commits and their existing author metadata appear individually. Merge without squash only if the test repository permits it and the test explicitly covers merge behavior.
- [ ] Check that a run created before deployment can still show launch parameters and complete or retry publication. Confirm that a pending old `squash` run publishes with preserved commits after upgrade.

**Acceptance:** All suites pass, the live contract has no strategy field, and the published PR branch retains multiple commits.

## Risks and limits

| Risk | Mitigation |
| --- | --- |
| External clients send removed or unknown top-level fields | Return a field-specific HTTP 400 from `POST /api/external/v1/runs/launch` and document the strict request contract. |
| Old snapshot JSON contains `prCommitStrategy` | Read it with the usual lenient mapper and test that historical snapshot values are retained. |
| Existing pending PR runs change behavior on upgrade | This is the chosen behavior; verify retry and recovery against a pre-upgrade run. |
| Old backend instances read dropped columns during rollout | Stop the old backend before applying the release migration. |
| PR contains intermediate checkpoint or agent commits | Inspect a real run history before rollout; preservation intentionally keeps all work branch commits. |
| A run with nothing to commit would open a PR with zero commits | Publication fails first with `NO_CHANGES_TO_PUBLISH` (Task 2 guard), documented in `run-publish-codes.md` as a logical block requiring a re-launch. |
| The `publish_commit_message` template no longer always reaches history | Accepted: it applies only when uncommitted work exists. PR title and body templates are unchanged. Call this out in the release note so template authors are not surprised. |
| Retry stacks duplicate empty commits | Cannot happen once the marker commit is gone: a retry over a clean tree commits nothing and resolves the same HEAD. This is why the `--allow-empty` removal ships in the same task as the `reset --soft` removal rather than later. |
| Git author still appears as technical user | Gate commit identity and final commit identity are separate work; removing squash preserves metadata but does not change it. |

## Completion criteria

- [ ] No live Java or TypeScript type, request, response, schedule, webhook payload, or UI control exposes `pr_commit_strategy`.
- [ ] External launch requests containing any unknown top-level field, including `pr_commit_strategy` with `null`, return HTTP 400 with `validation_error` and `Unsupported request field: <name>`.
- [ ] PR publication never performs `final_soft_reset`, never creates an empty marker commit, and retains preexisting branch commits; the publish SHA is the work branch head.
- [ ] Publishing twice over a clean worktree produces no second commit and the same SHA; a work branch with nothing to publish fails as `NO_CHANGES_TO_PUBLISH`.
- [ ] The new Liquibase changeset follows the repository style: `--liquibase formatted sql`, `hgd:` author, one `DROP COLUMN IF EXISTS` per changeset.
- [ ] Existing launch snapshots and database rows remain readable after upgrade.
- [ ] Backend and frontend checks above pass, including an actual Git history check.
