# Project gate commit authorship implementation plan

> **For agentic workers:** Implement the checked tasks in order. Use the repository's test-driven-development and verification-before-completion workflows while executing. Keep changes and commits scoped to each task.

**Goal:** Let each project choose whether approval commits use the existing Local Git identity for both Git roles or the approver's platform login for Git author while Local Git remains Git committer; also restrict newly created logins so `login@hgsdlc.com` is a usable address.

**Architecture:** Store the mode on `projects`, independently of publication templates. Resolve and freeze both Git roles for each approval operation: in `PLATFORM_USER`, author is the approver and committer is the technical Local Git user. Pass the four identity fields to the approval `git commit` through command-scoped environment variables. Preserve the identity with a reserved gate decision and reuse the identity of an already created approval commit during a partial multi-repository retry.

**Tech stack:** Java 21, Spring Boot, JPA/Liquibase, JUnit 5, React/TypeScript, Ant Design, Vitest.

**Approved scope:** Only commits made when a human approval gate is approved, including approval on takeover completion. The takeover entry snapshot, final publication commit, agent-created commits, and historical commits keep their current identity. A review cycle uses the saved login of the assignee who initiated the approval; benchmark/system approval uses Local Git for both roles. Existing users are not renamed or migrated. A Liquibase *schema* change is required for the new project setting. Both modes use the effective Local Git name/email for the committer. If no values were saved, existing defaults supply `hgsdlc <hgsdlc@sdlc.com>`; manual configuration is optional.

## File map

- `backend/src/main/resources/db/changelog/{109-project-gate-commit-identity-mode,110-rename-local-git-identity-keys}.sql` and `db.changelog-master.yaml`: persisted project mode, default, and preservation of saved technical Git identity under clearer keys.
- `backend/src/main/java/ru/hgd/sdlc/domain/project/GateCommitIdentityMode.java` and `Project.java`: typed mode.
- `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectCommitSettingsService.java` and `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java`: independent read/update contract.
- `backend/src/main/java/ru/hgd/sdlc/application/auth/UserAccountPolicy.java` and `application/auth/initialize/SeedUserInitializer.java`: new-login policy without revalidating existing accounts at startup.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/{SettingsService,SystemSettingStore,RuntimeSettingsAssembler}.java` and `frontend/src/domains/platform/settings/ui/GitSettingsSection.tsx`: shared technical Git setting keys and explanatory UI copy.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateCommitIdentityResolver.java`, `GateFinalizationIntent.java`, `GateApproveCommitService.java`, and `application/execution/service/{GateDecisionService,HumanTakeoverService}.java`: identity selection, reservation, and command-scoped Git environment.
- `frontend/src/domains/project/settings/{api/projectSettingsApi.ts,hooks/useProjectSettings.ts,ui/ProjectSettingsPage.tsx}` and `frontend/src/domains/project/projects/api/projectsApi.ts`: project setting UI and API.
- `frontend/src/domains/project/users/ui/UserFormSection.tsx` and `frontend/src/shared/i18n/locales/{ru,en}.json`: new-login feedback and labels.

---

## Task 1 — Persist the project mode (medium)

**Files:**
- Create `backend/src/main/resources/db/changelog/109-project-gate-commit-identity-mode.sql`.
- Modify `backend/src/main/resources/db/changelog/db.changelog-master.yaml`.
- Create `backend/src/main/java/ru/hgd/sdlc/domain/project/GateCommitIdentityMode.java`.
- Modify `backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java`.
- Test `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java` in Task 2.

- [ ] Add and register the Liquibase change. It changes every existing project to the current behavior without touching users:

  ```sql
  --liquibase formatted sql
  --changeset hgd:109-project-gate-commit-identity-mode
  ALTER TABLE projects ADD COLUMN gate_commit_identity_mode VARCHAR(32) NOT NULL DEFAULT 'TECHNICAL';
  ```

- [ ] Add `enum GateCommitIdentityMode { TECHNICAL, PLATFORM_USER }` and a non-null `@Enumerated(EnumType.STRING)` field to `Project`. Default it to `TECHNICAL` for newly built entities; include a null guard in `ensureDefaults()` for older builders/tests.
- [ ] Run `cd backend && ./gradlew compileJava`. Expect exit code 0 and successful startup schema validation in the focused controller test after Task 2.
- [ ] Commit this bounded change as `feat(project): store gate commit identity mode`.

**Dependency:** none. **Acceptance:** old and new projects read as `TECHNICAL`; deleting publication templates cannot delete the mode because the mode is on `projects`.

## Task 2 — Add a separate project settings API (medium)

**Files:**
- Create `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectCommitSettingsService.java`.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java`.
- Modify `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java`.

- [ ] First add controller tests for `GET /api/projects/{id}/commit-settings` and `PATCH /api/projects/{id}/commit-settings`: default `technical`, save `platform_user`, stale `resource_version` conflict, invalid/missing mode rejection, the same edit permission as publication templates, and template reset retaining `platform_user`. Run `cd backend && ./gradlew test --tests 'ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest'`; expect the new tests to fail before the endpoint exists.
- [ ] Implement a transactional service using `ProjectRepository.findById/saveAndFlush`. Return a dedicated result containing mode and the project's `resourceVersion`. Check the supplied version before update and set `updatedAt`. Keep the existing generic project update contract unchanged.
- [ ] Add controller request/response records and authorize with `requireProjectView` for GET and `requireProjectPublicationTemplateEdit` for PATCH. The wire contract is:

  ```json
  { "gate_commit_identity_mode": "platform_user", "resource_version": 7 }
  ```

  Reject unknown values explicitly; map accepted wire values `technical` and `platform_user` to the enum.
- [ ] Re-run the focused controller test and `cd backend && ./gradlew compileJava`; expect pass and no schema-validation failure.
- [ ] Commit as `feat(project): expose gate commit identity setting`.

**Dependency:** Task 1. **Acceptance:** the mode is project-specific, defaults to technical, survives template reset, and can be changed only with the existing template-edit permission.

## Task 3 — Rename shared Local Git setting keys and clarify their purpose (medium)

**Files:**
- Create `backend/src/main/resources/db/changelog/110-rename-local-git-identity-keys.sql` and register it in `db.changelog-master.yaml` after 109. `origin/master` already uses changelog 108 for project launch profiles.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`, `SystemSettingStore.java`, and `RuntimeSettingsAssembler.java`.
- Modify `frontend/src/domains/platform/settings/ui/GitSettingsSection.tsx` and `frontend/src/shared/i18n/locales/{ru,en}.json`.
- Test `backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java`, `DisabledScmProviderUsageTest.java`, and the existing settings controller tests.

- [ ] Rename persisted keys `catalog.local_git.username` and `catalog.local_git.email` to `git.local_identity.name` and `git.local_identity.email`. Rename the Java constants accordingly; update all reads and writes, including `SystemSettingStore` and `RuntimeSettingsAssembler`. These keys describe a shared technical Git identity, not a catalog-only setting.
- [ ] Add a guarded Liquibase data change that copies each existing value and its audit fields to the corresponding new key if that key is absent, then removes the old key. If both keys are already present, retain the new value. Include a focused migration check with previously saved values so an upgrade does not silently revert to defaults. This data change concerns two setting rows only; existing user accounts remain unmigrated.
- [ ] Keep the REST fields `local_git_username` and `local_git_email` stable for existing clients. In the Local Git UI change **Username** to **Git name** / **Имя в Git** and replace the description. EN: “Name and email of the technical Git user. For gate approval commits, this user is always the committer and is also the author when technical authorship is selected or approval is automatic. These settings are also used by other local Git operations. If unset, the defaults are `hgsdlc <hgsdlc@sdlc.com>`.” RU: “Имя и email технического Git-пользователя. В коммитах после одобрения гейта он всегда указан как committer, а при техническом или автоматическом одобрении — также как author. Эти данные используются и для других локальных Git-операций. Если значения не заданы, используется `hgsdlc <hgsdlc@sdlc.com>`.” This Git name is not a platform login; do not claim every local commit has this author.
- [ ] Update tests to assert reading and saving the new keys, preserved old values after migration, unchanged REST contract, RU/EN UI labels, and the existing effective defaults when no setting row exists. Run the focused settings tests and `cd frontend && npm run typecheck`.
- [ ] Commit as `refactor(settings): rename technical git identity keys`.

**Dependency:** Task 1 for changelog order. **Acceptance:** existing saved technical name/email remain effective after upgrade, new writes use only the generic keys, and the UI explains their author/committer roles.

## Task 4 — Restrict newly created logins (medium)

**Files:**
- Modify `backend/src/main/java/ru/hgd/sdlc/application/auth/UserAccountPolicy.java`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/auth/initialize/SeedUserInitializer.java`.
- Modify `frontend/src/domains/project/users/ui/UserFormSection.tsx` and `frontend/src/shared/i18n/locales/{ru,en}.json`.
- Test `backend/src/test/java/ru/hgd/sdlc/application/auth/UserAccountPolicyTest.java`, `backend/src/test/java/ru/hgd/sdlc/auth/UserManagementControllerTest.java`, and `frontend/src/domains/project/users/ui/UserFormSection.test.tsx`.

- [ ] Add failing policy/API/UI tests: accept `alice`, `alice.smith`, and `alice_smith`, normalize case, reject spaces anywhere, Cyrillic, `-`, `@`, leading/trailing/consecutive `.` or `_`, and 65-character input. Preserve the reserved `benchmark-system` rejection. Run the three focused test files; expect the new cases to fail.
- [ ] Replace the creation rule with a 1–64 character ASCII login matching `^[A-Za-z0-9]+(?:[._][A-Za-z0-9]+)*$` before lowercasing. Change `MAX_USERNAME_LENGTH = 128` and the corresponding “must not exceed 128 characters” error to 64. Reject whitespace rather than silently trimming it. Check the raw login before normalization so Unicode case folding cannot turn a non-ASCII character into an allowed one. Expose a non-mutating `isValidCommitLogin(String)` (or equivalent) for checking existing usernames when creating approval commits. Do not call the creation validator from login/authentication or from existing-user update.
- [ ] `InitialAdminBootstrapService` already delegates new-account creation to `UserAccountPolicy`. In `SeedUserInitializer`, keep the old lookup normalization for existing seeded users; call the new validator only inside the branch that creates a *new* seed user. This prevents an existing invalid seed username from making startup fail.
- [ ] Add the same rule to the create-user form with localized help/error text. Server validation remains authoritative; editing an existing user has no username field.
- [ ] Run the focused backend/UI tests, then `cd frontend && npm run typecheck`; expect pass.
- [ ] Commit as `fix(auth): restrict new usernames for git identities`.

**Dependency:** none. **Acceptance:** newly stored logins are safe for `login@hgsdlc.com`, including an underscore in both the login and generated email (for example `alice_qa@hgsdlc.com`); existing accounts remain readable and can still log in without data migration.

## Task 5 — Resolve and freeze approval identity (high)

**Files:**
- Create `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateCommitIdentityResolver.java` (include an immutable identity record with author name/email, committer name/email, and selected mode).
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateFinalizationIntent.java`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`.
- Test `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateReviewFinalizationTest.java`, `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`, and `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`.

- [ ] Add failing tests for both direct approval routes (with an idempotency key and without one), review-cycle approval, benchmark/system approval, takeover approval, legacy invalid login, missing human login, and a reserved decision replay after the project setting or Local Git values change. In platform mode, assert that the rendered `Approved-By` line and Git author name the same person; in technical mode, assert that `Approved-By` names the human while Git author is technical. Automatic approval still renders `Approved-By: benchmark-system`.
- [ ] Implement one resolver with the following contract (pseudocode):

  ```java
  GitIdentity resolve(UUID projectId, String approvalUsernameOrNull) {
      var mode = projectCommitSettingsService.get(projectId).mode();
      var technical = effectiveLocalGitIdentity();
      if (mode == TECHNICAL || approvalUsernameOrNull == null)
          return new GitIdentity(technical, technical, TECHNICAL);
      if (!userAccountPolicy.isValidCommitLogin(approvalUsernameOrNull)) {
          throw new ValidationException("Approval user login cannot form a Git email");
      }
      var author = new GitPerson(approvalUsernameOrNull,
              approvalUsernameOrNull + "@hgsdlc.com");
      return new GitIdentity(author, technical, PLATFORM_USER);
  }
  ```

  `GitPerson` and `GitIdentity` here describe the required fields; choose code names that fit the project. `effectiveLocalGitIdentity()` reads the normalized runtime settings, which already substitute `hgsdlc <hgsdlc@sdlc.com>` for missing or blank values; it may retain a defensive nonblank guard for malformed/mocked settings. Validate both resulting roles before any repository approval commit is created; an invalid legacy platform login fails without silently switching to technical author. No new “must explicitly configure Local Git” validation is planned.
- [ ] Use `initiatedByUsername` as the human login. Populate it from the authenticated `user.getUsername()` in the no-key `directExecution` route, and keep it populated in `reserveDirect`. A new HUMAN approval with no login fails before Git effects; `actorId` is attribution from `IdentityPort`, not a verified login, and must not become the Git author even when `actorType == HUMAN`. A review cycle uses its saved `initiatedByUsername`, not `gate-review-system`; benchmark/system approval passes no human login. For takeover completion use `user.getUsername()` only when the completion mode approves the gate. Legacy persisted intents without a frozen identity follow the separate technical-identity compatibility rule below.
- [ ] Pass that same resolved human login — not `actor.actorId()` — as the approver argument of the approval commit in `GateDecisionService.executeApprove`. That argument feeds `approver.username` in `GateApproveCommitService.approvalTemplateModel`, which the packaged template renders as `Approved-By: ${approver.username}`; today it receives `actorId`, so a review cycle writes `Approved-By: gate-review-system` while the Git author would become the initiator, and one commit would contradict itself. This argument follows the human login in **both** modes: in technical mode the author stays the technical user, but `Approved-By` must still name the person who approved. Fall back to `actorId` only when there is no human login, so automatic decisions keep `Approved-By: benchmark-system`. Keep it a separate parameter from the resolved Git identity; the takeover path already passes `user.getUsername()` and is unchanged.
- [ ] Add an optional immutable approval identity to `GateFinalizationIntent` and populate it when `freezeIntent` reserves an approval, before external Git effects. Pass that identity explicitly from `executeReserved` through `executeApprove` to `GateApproveCommitService`; the no-key direct path resolves it immediately before `executeApprove`. For an intent persisted before rollout with no identity, use the old technical mode instead of applying a newly selected platform mode. Rework intents do not need an identity. Test Jackson JSON round-trip for a new intent and a legacy payload without the field, `executeReserved`'s full-record equality guard, `GateReviewOutcomeTxService.validateExecution`'s execution guard, and `reserveDirect` when it finds an existing pending intent.
- [ ] In takeover completion resolve the identity before fetch/reset or approval Git mutations. Pass the resolved identity through the approval call; do not change the identity of a takeover entry snapshot.
- [ ] Re-run the focused tests and `cd backend && ./gradlew compileJava`; expect pass.
- [ ] Commit as `feat(runtime): resolve gate approval git identity`.

**Dependencies:** Tasks 1–4. **Acceptance:** in platform mode the person tied to the approval decision is Git author and is named by `Approved-By`; in technical mode Git author and committer remain technical while `Approved-By` names the person. Neither the background recovery process nor a review-system actor becomes the named approver; legacy invalid logins fail before approval commits start.

## Task 6 — Apply identity to the single Git commit command (high)

**Files:**
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java`.
- Test `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitServiceTest.java` and `GateApproveCommitServiceGitIntegrationTest.java`.
- Update call assertions in `GateReviewFinalizationTest.java`, `HumanTakeoverServiceTest.java`, `RuntimeControllerTest.java`, and `GateReviewControllerTest.java` if the approval method gains an identity argument.

- [ ] Add failing real-Git tests asserting `%an`, `%ae`, `%cn`, `%ce`: `alice <alice@hgsdlc.com>` as author and the effective Local Git name/email as committer in platform mode; Local Git values for both fields in technical and system modes; no identity change for subsequent unrelated commits. Read the commit body in the same assertions and require `Approved-By` to match `%an` in platform mode and to name the same human in technical mode. Run the real-Git fixture with explicit technical values and with the shipped `hgsdlc <hgsdlc@sdlc.com>` values; Task 3's settings test establishes that absent rows resolve to those defaults. If a defensive empty-value guard remains in the resolver, test it only with a mocked settings source; real settings normalize empty input to defaults, so an end-to-end missing-identity failure is not a valid acceptance case.
- [ ] Change `commitApproveRepositories` and the single-repository `commitApprove` helper used by `GateApproveCommitServiceTest` to accept the resolved identity. In technical mode retain the current `ensureGitIdentity` repository configuration behavior; override the commit process with the frozen identity so a retry is stable if Local Git settings changed. In platform mode skip `ensureGitIdentity` so the approver's author identity is never written to repository config. Send these environment values **only to `git commit`** using the existing `RunGitCommandRunner` environment overload:

  ```java
  Map.of("GIT_AUTHOR_NAME", identity.author().name(),
         "GIT_AUTHOR_EMAIL", identity.author().email(),
         "GIT_COMMITTER_NAME", identity.committer().name(),
         "GIT_COMMITTER_EMAIL", identity.committer().email())
  ```

- [ ] Add a private `runGit` variant for environment overrides and pass `settingsService.getAiTimeoutSeconds()` to the available `(runId, command, cwd, environment, timeoutSeconds, stdout, stderr)` overload; preserve the current output paths and error handling.
- [ ] Split `commitApproveRepositories` into an inspection phase and a commit phase. Inspect each repository's status once, then check the approval operation marker on clean HEADs without calling `git status` again; retain status and reusable SHA for the commit phase. Read `%an`, `%ae`, `%cn`, `%ce` only from matching reusable HEADs. If a repository already contains the approval commit, use that exact four-field identity for remaining repositories on a partial retry, even if settings changed; reject conflicting identities between reusable repositories. Keep operation names unique across inspection and commit commands so logs do not overwrite one another. This replaces the current duplicate `approve_status` / `approve_reuse_status` check in this path and avoids extra status/show calls on dirty repositories. Preserve the existing `reusableApprovalHeadOnBase` contract and its independent status check.
- [ ] Re-run the unit and real-Git integration tests. Verify a partial multi-repository failure, then change the project setting and retry: the first SHA is reused, the second repository gets the first commit's identity, and neither repository gets a duplicate approval commit.
- [ ] Commit as `feat(runtime): apply per-approval git identity`.

**Dependency:** Task 5. **Acceptance:** platform approval uses the effective Local Git identity for the committer, including the shipped default when unset, never persists the platform author in repository config, and retains both roles across retry. Technical mode preserves the current Git author/committer metadata. Other run paths, including branch sync and checkpoints, continue to use the effective Local Git identity.

## Task 7 — Expose the two sections in project settings (medium)

**Files:**
- Modify `frontend/src/domains/project/projects/api/projectsApi.ts`.
- Modify `frontend/src/domains/project/settings/api/projectSettingsApi.ts`.
- Modify `frontend/src/domains/project/settings/hooks/useProjectSettings.ts`.
- Modify `frontend/src/domains/project/settings/ui/ProjectSettingsPage.tsx`.
- Modify `frontend/src/shared/i18n/locales/{ru,en}.json`.
- Test `frontend/src/domains/project/settings/ui/ProjectSettingsPage.test.tsx`.

- [ ] Add failing UI tests for the new navigation title, two inner sections, default technical selection, saved platform selection after reload, separate save action, template reset leaving the selected mode unchanged, failed save retaining the user's selection, project switch preventing stale responses from changing the new project, and saving Repositories immediately after Authorship without a stale-version 409.
- [ ] Add typed `getProjectCommitSettings` and `updateProjectCommitSettings` API functions. Extend `loadProjectSettings` to fetch the new GET alongside existing project/templates/providers. Keep a separate baseline and pending state for the authorship setting so template reset cannot affect it. After a successful PATCH, update the loaded `project.resource_version` from its response (or refetch the project) before a subsequent project/repository save; handle out-of-order responses without rolling the version back.
- [ ] Rename only the i18n label of the existing navigation section to **Настройки коммитов** / **Commit settings**; preserve its internal `activeSection` key literal `'Commit message templates'`. Within it, show **Шаблоны** / **Templates** and **Авторство** / **Authorship** as two inner views. Retain all five current template fields, including the PR title/body fields, in Templates. Make the header Save and template-reset actions act only on the visible inner view; never send template data to the commit-settings PATCH.
- [ ] Add the two radio options and help text: “Технический пользователь — автор и committer из настроек Local Git” and “Пользователь платформы — автором будет одобривший гейт: `логин <логин@hgsdlc.com>`; committer остаётся техническим пользователем из Local Git”. Explain in the UI that automatic approval uses Local Git for both roles; if name/email were not saved, the shipped technical defaults are used. Do not tell users that they must configure Local Git manually.
- [ ] Run `cd frontend && npm test -- src/domains/project/settings/ui/ProjectSettingsPage.test.tsx` and `cd frontend && npm run typecheck`; expect pass.
- [ ] Commit as `ui(project): add commit authorship settings`.

**Dependencies:** Tasks 1–2. **Acceptance:** a project admin can view and save the mode without modifying templates; reset affects templates only; RU/EN labels are present.

## Task 8 — Verify complete behavior and document it (medium)

**Files:**
- Modify `docs/product/product-ru/capabilities/projects/project-configuration.md` and `docs/product/product-en/capabilities/projects/project-configuration.md` with the final user-facing behavior.
- Modify or extend the focused backend/frontend tests from Tasks 2–7 where end-to-end cases are missing.

- [ ] Add/confirm integration assertions for two different human approvers on separate gates, both direct approval routes, review-cycle initiator versus system actor, takeover approval, technical fallback for automatic approval, invalid legacy login before the first repository commit, and unchanged author, committer, and `Approved-By` on a same-operation retry. Assert body-versus-author agreement on the review-cycle gate specifically, since that is the only route where `actorId` and the human login differ. Assert that the final publication and takeover entry snapshot still use their previous identity rules.
- [ ] Update both product-guide languages. State that `platform_user` generates `login@hgsdlc.com` for Git author only, that the effective technical Local Git identity remains Git committer in either mode, and that missing settings use the shipped `hgsdlc <hgsdlc@sdlc.com>` defaults. State that the `Approved-By` line in the approval commit body names the approving person in either mode and names `benchmark-system` only for automatic approval. Explain that the new username restriction affects new accounts only, the stored keys are renamed, and settings API fields stay unchanged. Existing branch sync, checkpoint, and publication paths also use the effective Local Git identity.
- [ ] Run `cd backend && ./gradlew test`, `cd frontend && npm test`, `cd frontend && npm run typecheck`, and `cd frontend && npm run build`; expect all commands to pass. If product docs have a configured build/test, run `npm --prefix docs/product test` and `npm --prefix docs/product run build` after updating both source languages.
- [ ] Inspect the final diff for unrelated changes, schema registration, missing translations, and test fixtures that still assume the old approval method signature. Commit the documentation and final focused checks as `docs(project): describe gate commit identity setting` (if tests require functional fixes, commit those with the relevant feature task first).

**Dependencies:** Tasks 1–7. **Acceptance:** every approved scenario is demonstrated by a focused test or real-Git inspection, and the full repository checks pass.

## Risks and mitigations

| Risk | Likelihood | Impact | Mitigation |
| --- | --- | --- | --- |
| The review-cycle executor is a system actor although a human initiated approval | High | Wrong Git author | Resolve `initiatedByUsername` for review cycles; test separately from benchmark/system approval. |
| A project setting changes between reservation and recovery, or between two repository commits | Medium | Different authors for one approval | Freeze identity in finalization intent and derive it from an already reused approval commit during multi-repository retry. |
| A pre-existing login does not fit `login@hgsdlc.com` | Medium | Gate approval fails | Validate before approval Git mutations and show a clear error; leave existing user data and login access unchanged. |
| New login validation rejects existing configured seed users at startup | Medium | Startup failure | Validate only when creating a new seed user; do not revalidate existing rows during seed refresh. |
| Template reset deletes the selected authorship mode | Low | Unexpected settings change | Store mode on `projects`; test reset independently. |
| The commit body names a different approver than the Git author | High | Self-contradicting commit; review cycle misattributed in the message | Feed `approver.username` from the resolved human login in both modes, keep `actorId` only for automatic decisions, and assert body-versus-author agreement per route. |
| Platform identity leaks into later commits | Medium | Misattribution | Pass the platform name/email only as `GIT_AUTHOR_*` for the approval `git commit`; pass technical values as `GIT_COMMITTER_*`; verify subsequent repository config and unrelated commit metadata. |
| A saved authorship change increments the shared project version | High | Subsequent repository save receives 409 | Update the loaded project version from the commit-settings PATCH response and test consecutive saves. |
| A new frozen-identity field changes intent equality | Medium | Recovery rejects a pending approval | Test Jackson round-trip, legacy payloads without the field, and equality guards on reserved/recovered decisions. |
| Renaming `catalog.local_git.*` loses saved technical identity | Medium | Commits silently use default identity or fail | Copy old setting rows to generic keys in the DB change, preserve new values on collision, and verify reads after upgrade. |

## Critical points

1. The `projects` schema change must be registered with Liquibase before `Project` maps the non-null field.
2. The review-cycle origin is `initiatedByUsername`; `actorId` is `gate-review-system` and cannot be used as the person.
3. `PLATFORM_USER` still uses the effective Local Git name/email for Git committer. The settings stack supplies `hgsdlc <hgsdlc@sdlc.com>` when no values were saved, so manual configuration is optional.
4. A valid platform login must be checked before the first approval commit across all repositories; no legacy username migration is in scope.

## Final acceptance checklist

- [ ] Existing/new projects default to technical identity; project choices remain independent and survive template reset.
- [ ] Platform approval creates `login <login@hgsdlc.com>` as Git author and the effective Local Git identity as Git committer; the platform identity is scoped to that commit command.
- [ ] Without saved Local Git values, the committer (and technical-mode author) is the existing `hgsdlc <hgsdlc@sdlc.com>` default; saving explicit values replaces that effective identity.
- [ ] Direct approval, review-cycle approval, and takeover completion use the intended human login; automatic approval uses Local Git.
- [ ] In platform mode, the `Approved-By` line and Git author name the same person on every human route, including a review cycle; in technical mode, `Approved-By` names the human and Git author remains technical. Automatic approval keeps `Approved-By: benchmark-system`.
- [ ] A repeated request reuses its prior SHA and metadata; a later distinct approval uses the mode selected for that later decision.
- [ ] Multi-repository partial retry keeps one identity across repositories and creates no duplicate approval commit.
- [ ] New logins use 1–64 ASCII letters/digits with `.` or `_` between alphanumeric groups, with no spaces or other special characters; new values are stored lowercase, existing accounts are unchanged, and incompatible legacy logins yield an explicit error before approval Git mutations.
- [ ] Existing Local Git name/email survive the setting-key rename; new keys are generic, existing REST clients keep working, and the UI explains when the technical user is author or committer.
- [ ] Takeover entry snapshots, final publication commits, agent commits, and historical Git commits are unaffected.
- [ ] Full backend tests, frontend tests, typecheck, production build, and changed product-doc checks pass.
