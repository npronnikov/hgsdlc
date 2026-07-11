# Run Launch Repository Branch Overrides Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Move run launch branch selection from one required primary branch field to optional per-repository overrides with project repository defaults as the baseline.

**Architecture:** Backend run creation resolves an effective branch per selected repository from `repository_branch_overrides[alias] || projectRepository.defaultBranch`, stores the effective snapshot in `run_repositories.target_branch`, and stores explicit override intent in a new one-to-many `run_repository_branch_overrides` table. `runs.target_branch` remains the primary repository effective branch for compatibility. Frontend removes the main editable primary branch field, shows effective branch preview for selected repositories, and only sends branch overrides when users fill advanced override inputs.

**Tech Stack:** Spring Boot Java 21, JPA entities, JUnit 5, React + Vite, Ant Design, Vitest/Testing Library.

---

## Files

- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunRepositoryBranchOverrideEntity.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/RunRepositoryBranchOverrideRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryBranchOverrideJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/execution/RunRepositoryBranchOverrideRepositoryImpl.java`
- Create: `backend/src/main/resources/db/changelog/076-run-repository-branch-overrides.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java` or focused service tests near existing create-run coverage
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/utils/repositoryLaunch.js`
- Test: `frontend/src/pages/RunLaunch.test.jsx`

### Task 1: Backend Contract and Branch Resolution

- [ ] **Step 1: Write failing backend tests**

Add tests that create a multirepo project, launch without `target_branch`, and assert `run_repositories.target_branch` uses each project repository default branch. Add tests for `repository_branch_overrides`, legacy `target_branch`, precedence of `repository_branch_overrides.main`, invalid override alias rejection, and persistence of explicit override rows in `run_repository_branch_overrides`.

- [ ] **Step 2: Run backend tests and verify failure**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"
```

Expected: tests fail because `repository_branch_overrides` is not accepted, `target_branch` is still required, and no override persistence model exists.

- [ ] **Step 3: Add request/command field**

Add `@JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides` to runtime create request records and pass it into `CreateRunCommand`.

- [ ] **Step 4: Add override persistence model**

Create `RunRepositoryBranchOverrideEntity`, repository port, JPA repository, adapter implementation, and Liquibase changelog. The table stores only explicit user overrides:

```sql
CREATE TABLE run_repository_branch_overrides (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    project_repository_id UUID,
    alias VARCHAR(64) NOT NULL,
    branch VARCHAR(255) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_run_repository_branch_overrides_run_alias UNIQUE (run_id, alias)
);
```

- [ ] **Step 5: Implement effective branch resolution**

In `RunLifecycleService`, normalize overrides by alias, validate aliases against selected repositories, treat legacy `target_branch` as primary fallback, and set:

```java
String effectiveBranch = overrideByAlias.getOrDefault(projectRepo.getAlias(), projectRepo.getDefaultBranch());
```

Use the primary repository effective branch for `runStateTxService.createRun(... targetBranch ...)`. Persist effective branches to `run_repositories.target_branch` for every selected repository. Persist only explicit overrides to `run_repository_branch_overrides`; do not create override rows for aliases that use project defaults.

- [ ] **Step 6: Run backend tests and verify pass**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"
```

Expected: PASS.

### Task 2: Frontend Run Launch UI and Payload

- [ ] **Step 1: Write failing frontend tests**

Update `frontend/src/pages/RunLaunch.test.jsx` to assert the editable `Primary target branch` field is absent, repository branches are visible in preview, launch payload omits `target_branch`, and branch override inputs produce `repository_branch_overrides`.

- [ ] **Step 2: Run frontend tests and verify failure**

Run:

```bash
cd frontend && npm test -- RunLaunch.test.jsx
```

If the project uses Vitest directly, run:

```bash
cd frontend && npx vitest run src/pages/RunLaunch.test.jsx
```

Expected: tests fail against current UI/payload.

- [ ] **Step 3: Remove primary branch form dependency**

Remove `target_branch` form initialization, watcher, required rule, main form item, and `canLaunch` dependency from `RunLaunch.jsx`.

- [ ] **Step 4: Add repository branch override controls**

Render selected repositories with default branch and optional override input. Store overrides in form state under `repository_branch_overrides`.

- [ ] **Step 5: Update launch payload**

Stop sending `target_branch` from `/run-launch`. Send `repository_branch_overrides` only when at least one selected repository override is non-blank.

- [ ] **Step 6: Run frontend tests and build**

Run:

```bash
cd frontend && npx vitest run src/pages/RunLaunch.test.jsx
cd frontend && npm run build
```

Expected: PASS and build succeeds.

### Task 3: Verification

- [ ] **Step 1: Run focused backend and frontend checks**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"
cd frontend && npx vitest run src/pages/RunLaunch.test.jsx
cd frontend && npm run build
```

Expected: all commands pass.

- [ ] **Step 2: Inspect diff**

Run:

```bash
git diff -- backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java frontend/src/pages/RunLaunch.jsx frontend/src/utils/repositoryLaunch.js frontend/src/pages/RunLaunch.test.jsx
```

Expected: diff is limited to branch override behavior and tests.
